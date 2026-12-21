package com.personal.ytdownloader

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class AppRelease(val code: Int, val name: String, val notes: String, val apkUrl: String, val size: Long)

/**
 * Updates the app itself from the GitHub repository's Releases (built there by GitHub Actions).
 * One tap downloads the new APK; Android then asks "Update this app?" once.
 */
object Updater {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private const val PREFS = "updater"

    private val _available = MutableStateFlow<AppRelease?>(null)
    val available: StateFlow<AppRelease?> = _available

    /** Short status line for the Settings screen ("" = nothing to show). */
    private val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    val enabled get() = BuildConfig.GITHUB_REPO.isNotBlank()

    /** Checked once a day when the app opens (quietly), and from the Settings button. */
    fun checkOnStart(context: Context) {
        if (!enabled) return
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - p.getLong("last", 0) < 12 * 3600_000L) {
            // Still show a known pending update without asking GitHub again
            p.getString("pending", null)?.let { parse(JSONObject(it)) }?.takeIf { it.code > BuildConfig.VERSION_CODE }
                ?.let { _available.value = it }
            return
        }
        check(context, quiet = true)
    }

    fun check(context: Context, quiet: Boolean = false) {
        if (!enabled || _busy.value) return
        scope.launch {
            _busy.value = true
            if (!quiet) _status.value = "Checking for a new version..."
            try {
                // GitHub's API allows only 60 checks an hour per network (mobile networks share one address),
                // so when it says no, read the latest release from the normal website instead.
                val json = fromApi() ?: fromWebsite()
                    ?: throw Exception("GitHub didn't answer. Check your internet connection and try again later.")
                val rel = parse(json)
                val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                p.edit().putLong("last", System.currentTimeMillis()).putString("pending", json.toString()).apply()
                if (rel != null && rel.code > BuildConfig.VERSION_CODE) {
                    _available.value = rel
                    _status.value = "Version ${rel.name} is available."
                } else {
                    _available.value = null
                    _status.value = if (quiet) "" else "You have the newest version (${BuildConfig.VERSION_NAME})."
                }
            } catch (e: Exception) {
                _status.value = if (quiet) "" else "Couldn't check for updates: ${e.message?.take(120)}"
            } finally {
                _busy.value = false
            }
        }
    }

    private const val AGENT = "YT-Downloader-Android"

    private fun fromApi(): JSONObject? = try {
        val conn = URL("https://api.github.com/repos/${BuildConfig.GITHUB_REPO}/releases/latest")
            .openConnection() as HttpURLConnection
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.setRequestProperty("User-Agent", AGENT)
        conn.connectTimeout = 15_000
        conn.readTimeout = 15_000
        if (conn.responseCode == 200) JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
        else { conn.disconnect(); null }
    } catch (_: Exception) { null }

    /** github.com/<repo>/releases/latest redirects to .../tag/build-N; the APK names follow from N. */
    private fun fromWebsite(): JSONObject? = try {
        val repo = BuildConfig.GITHUB_REPO
        val conn = URL("https://github.com/$repo/releases/latest").openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.setRequestProperty("User-Agent", AGENT)
        conn.connectTimeout = 15_000
        conn.readTimeout = 15_000
        val tag = conn.getHeaderField("Location")?.substringAfterLast("/tag/", "")?.substringBefore("?")
        conn.disconnect()
        val code = tag?.removePrefix("build-")?.toIntOrNull()
        if (code == null) null else {
            val name = "2.${code - 10}"
            val assets = org.json.JSONArray()
            for (abi in listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")) {
                val file = "YT-Downloader-$name-$abi.apk"
                assets.put(JSONObject().put("name", file)
                    .put("browser_download_url", "https://github.com/$repo/releases/download/$tag/$file"))
            }
            JSONObject().put("tag_name", tag).put("name", "YT Downloader $name").put("assets", assets)
        }
    } catch (_: Exception) { null }

    /** Release tags look like "build-42"; the APK for this phone's processor is picked from the assets. */
    private fun parse(json: JSONObject): AppRelease? {
        val code = json.optString("tag_name").removePrefix("build-").toIntOrNull() ?: return null
        val assets = json.optJSONArray("assets") ?: return null
        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a"
        val list = (0 until assets.length()).mapNotNull { assets.optJSONObject(it) }
            .filter { it.optString("name").endsWith(".apk") }
        val asset = list.firstOrNull { abi in it.optString("name") } ?: list.firstOrNull() ?: return null
        return AppRelease(
            code = code,
            name = json.optString("name").removePrefix("YT Downloader ").ifBlank { "1.$code" },
            notes = json.optString("body"),
            apkUrl = asset.optString("browser_download_url"),
            size = asset.optLong("size"),
        )
    }

    /** Can this app install APKs? Android asks the user once ("Allow from this source"). */
    fun canInstall(context: Context) = context.packageManager.canRequestPackageInstalls()

    fun openInstallPermission(context: Context) {
        context.startActivity(
            Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    fun install(context: Context) {
        val rel = _available.value ?: return
        if (_busy.value) return
        val app = context.applicationContext
        scope.launch {
            _busy.value = true
            try {
                val file = File(app.cacheDir, "update.apk")
                val conn = URL(rel.apkUrl).openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("User-Agent", AGENT)
                conn.connectTimeout = 15_000
                conn.readTimeout = 30_000
                val total = conn.contentLengthLong.takeIf { it > 0 } ?: rel.size
                conn.inputStream.use { input ->
                    file.outputStream().use { out ->
                        val buf = ByteArray(1 shl 16)
                        var done = 0L
                        var lastPct = -1
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            val pct = if (total > 0) (done * 100 / total).toInt() else 0
                            if (pct != lastPct) {
                                lastPct = pct
                                _status.value = "Downloading version ${rel.name}... $pct%"
                            }
                        }
                    }
                }
                _status.value = "Installing..."
                val installer = app.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                    .apply { setAppPackageName(app.packageName) }
                val id = installer.createSession(params)
                installer.openSession(id).use { session ->
                    session.openWrite("update.apk", 0, file.length()).use { out ->
                        file.inputStream().use { it.copyTo(out) }
                        session.fsync(out)
                    }
                    val pi = PendingIntent.getBroadcast(
                        app, id, Intent(app, InstallReceiver::class.java).setPackage(app.packageName),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                    )
                    session.commit(pi.intentSender)
                }
            } catch (e: Exception) {
                _status.value = "Update failed: ${e.message?.take(160)}"
            } finally {
                _busy.value = false
            }
        }
    }

    internal fun setStatus(text: String) { _status.value = text }

    /**
     * Plan B: open the downloaded update in Android's own installer screen, the same as tapping the
     * APK in My Files. Some phones refuse an app updating itself quietly (for example after it was
     * installed by hand from a browser or My Files), but always allow this.
     */
    fun installViaSystem(context: Context): Boolean {
        val file = File(context.cacheDir, "update.apk")
        if (!file.exists()) return false
        return runCatching {
            val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".updates", file)
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
            _status.value = "Tap Update on Android's screen to finish."
        }.isSuccess
    }
}

/** Receives the installer's answer; shows Android's "Update this app?" screen when it asks for it. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = if (Build.VERSION.SDK_INT >= 33)
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { context.startActivity(it) }
                Updater.setStatus("Tap Update on Android's screen to finish.")
            }
            PackageInstaller.STATUS_SUCCESS -> Updater.setStatus("Updated.")
            // The phone refused the quiet way (e.g. "Self update is blocked by unknown source package"): use Android's installer
            else -> if (intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty().contains("user", true))
                Updater.setStatus("Update cancelled.")  // you pressed Cancel on Android's screen
            else if (!Updater.installViaSystem(context)) Updater.setStatus(
                "Update didn't install: " + (intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "unknown reason")
            )
        }
    }
}
