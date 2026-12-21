package com.personal.ytdownloader

import android.content.ContentValues
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A video found in a playlist/channel scan (shown in the picker). */
data class Entry(
    val id: String,
    val title: String,
    val duration: Double?,
    val channel: String,
    val live: Boolean,
    val short: Boolean,
    val section: String,
    /** Upload time in seconds (YouTube only gives "3 weeks ago" in lists, so it is approximate) */
    val uploaded: Long? = null,
    val views: Long? = null,
) {
    val thumb get() = "https://i.ytimg.com/vi/$id/mqdefault.jpg"
    val url get() = "https://www.youtube.com/watch?v=$id"
}

data class ScanResult(
    val title: String, val channel: String, val entries: List<Entry>, val avatar: String = "",
    /** False when more (older) videos can still be loaded with [Engine.scanPage] */
    val complete: Boolean = true,
)
data class SubTrack(val code: String, val label: String, val auto: Boolean)

/**
 * yt-dlp options and helpers. Mirrors engine.py from the desktop app, but as yt-dlp
 * command-line flags because youtubedl-android runs the bundled yt-dlp as a program.
 */
object Engine {
    /** Public folder the finished files are saved into: Internal storage > Download > YouTube Downloader */
    const val FOLDER = "YouTube Downloader"
    val RELATIVE_ROOT = "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER/"

    private val MP3_BITRATES = mapOf(Quality.LOWEST to "96K", Quality.MEDIAN to "192K", Quality.HIGHEST to "320K")
    private val VIDEO_FORMATS = mapOf(
        Quality.LOWEST to "bestvideo[vcodec^=avc1][height<=360]+bestaudio[acodec^=mp4a]/best[vcodec^=avc1][height<=360]/best",
        Quality.MEDIAN to "bestvideo[vcodec^=avc1][height<=720]+bestaudio[acodec^=mp4a]/best[vcodec^=avc1][height<=720]/best",
        Quality.HIGHEST to "bestvideo+bestaudio[acodec^=mp4a]/bestvideo+bestaudio/best",
    )
    /**
     * yt-dlp's default YouTube clients often get "Sign in to confirm you're not a bot" from Android
     * (1 of 6 passed in tests), while adding web_embedded and mweb as fallbacks passed 6 of 6.
     * yt-dlp tries them in order, so the default clients (best formats) are still used when they work.
     */
    const val YT_CLIENTS = "youtube:player_client=default,web_embedded,mweb"

    val MEDIA_EXT = setOf("mp4", "mkv", "mp3", "m4a", "webm", "opus")
    /** Separate subtitle files (when "Subtitles inside the video" is off) are saved next to the video */
    val EXTRA_EXT = setOf("srt", "vtt", "ass")
    const val META_FILE = "meta.jsonl"

    fun normaliseChannelUrl(url: String, tab: ChannelTab): String {
        var u = url.trim().trimEnd('/')
        for (s in listOf("/videos", "/shorts", "/streams", "/releases", "/live", "/featured", "/playlists")) {
            if (u.lowercase().endsWith(s)) u = u.dropLast(s.length)
        }
        return u + tab.suffix
    }

    /** The 11-character video id in a watch / youtu.be / shorts link (for its thumbnail), or null. */
    fun videoId(url: String): String? =
        Regex("""(?:v=|youtu\.be/|/shorts/|/live/|/embed/)([A-Za-z0-9_-]{11})""").find(url)?.groupValues?.get(1)

    /** Pull the first link out of text shared from the YouTube app ("Check this out https://youtu.be/..."). */
    fun extractUrl(text: String?): String? =
        text?.let { Regex("""https?://\S+""").find(it)?.value?.trimEnd('.', ',', ')') }

    /** Build the yt-dlp request that downloads ONE video into [outDir]. */
    fun buildRequest(url: String, job: Job, outDir: File): YoutubeDLRequest {
        val r = YoutubeDLRequest(url)
        r.addOption("--no-playlist")
        r.addOption("-o", File(outDir, "%(title).150B.%(ext)s").absolutePath)
        r.addOption("--newline")
        if (BuildConfig.DEBUG) r.addOption("-v")
        r.addOption("--extractor-args", YT_CLIENTS)
        r.addOption("--no-mtime")
        r.addOption("--retries", "10")
        r.addOption("--fragment-retries", "10")
        // A part that fails must fail the download (so it resumes later) instead of leaving a gap in the video
        r.addOption("--abort-on-unavailable-fragments")
        // Cooldown is a pause BETWEEN playlist videos (DownloadManager.process), never before a single video
        addSpeedOptions(r)
        // Who made the video, for Insights and Creators (written after the file is finished)
        r.addCommands(listOf("--print-to-file",
            "after_move:%(.{id,title,channel,channel_url,uploader,uploader_url,duration,live_status,media_type,width,height,original_url})j",
            File(outDir, META_FILE).absolutePath))

        val mp3 = job.format == Format.MP3
        if (mp3) {
            r.addOption("-f", "bestaudio/best")
            r.addOption("-x")
            r.addOption("--audio-format", "mp3")
            r.addOption("--audio-quality", MP3_BITRATES.getValue(job.quality))
            r.addOption("--embed-thumbnail")
            r.addOption("--embed-metadata")
        } else {
            val container = if (job.format == Format.MKV) "mkv" else "mp4"
            r.addOption("-f", VIDEO_FORMATS.getValue(job.quality))
            r.addOption("--merge-output-format", container)
            r.addOption("--remux-video", container)
        }

        if (job.subs) {
            val langs = job.subLangs.replace(';', ',').split(',').map { it.trim() }.filter { it.isNotEmpty() }
            r.addOption("--write-subs")
            if (job.autoSubs) r.addOption("--write-auto-subs")
            r.addOption("--sub-langs", langs.ifEmpty { listOf("en") }.joinToString(","))
            r.addOption("--sub-format", "srt/vtt/best")
            r.addOption("--convert-subs", "srt")
            if (job.subsInside && !mp3) {
                // Soft subtitles inside the one file (selectable, not burnt in); the .srt files are removed.
                r.addOption("--embed-subs")
                if (job.format == Format.MP4) {
                    // Same fix as the desktop app: millisecond subtitle timing, packed next to the video,
                    // which VLC plays in sync.
                    r.addOption("--postprocessor-args", "EmbedSubtitle:-time_base:s 1:1000 -max_interleave_delta 0 -movflags +faststart")
                }
            }
        }
        return r
    }

    // ------------------------------------------------------------------ speed-ups

    private var pluginDir: File? = null
    private var ytCacheDir: File? = null

    /**
     * Unpack the speed-up plugin (yt_dlp_plugins/extractor/fast_jsc.py, shared with the PC app)
     * and the 'requests' library it uses from the APK's assets into the app's files folder.
     * It makes yt-dlp keep YouTube's prepared player script between videos and reuse
     * connections: "Reading video info" went from ~22 s to ~7 s in tests.
     */
    fun setupSpeedUps(context: Context) {
        val root = File(context.filesDir, "plugins")
        val stamp = File(root, ".version")
        val version = BuildConfig.VERSION_CODE.toString()
        if (!stamp.exists() || stamp.readText() != version) {
            root.deleteRecursively()
            copyAssets(context, "plugins", root)
            stamp.writeText(version)
        }
        pluginDir = root
        ytCacheDir = File(context.cacheDir, "ytdlp").apply { mkdirs() }
        // yt-dlp doesn't tidy this cache: drop prepared players YouTube no longer uses (~5 MB each)
        val old = System.currentTimeMillis() - 14L * 24 * 3600_000
        File(ytCacheDir, "challenge-solver").listFiles()?.filter { it.lastModified() < old }?.forEach { it.delete() }
    }

    private fun copyAssets(context: Context, path: String, dest: File) {
        val children = context.assets.list(path).orEmpty()
        if (children.isEmpty()) {
            dest.parentFile?.mkdirs()
            context.assets.open(path).use { input -> dest.outputStream().use { input.copyTo(it) } }
        } else {
            dest.mkdirs()
            children.forEach { copyAssets(context, "$path/$it", File(dest, it)) }
        }
    }

    private fun addSpeedOptions(r: YoutubeDLRequest) {
        ytCacheDir?.let { r.addOption("--cache-dir", it.absolutePath) }
        pluginDir?.let { r.addOption("--plugin-dirs", it.absolutePath) }
    }

    // ------------------------------------------------------------------ scanning

    private fun dumpJson(url: String, vararg extra: String): JSONObject {
        val r = YoutubeDLRequest(url)
        r.addOption("-J")
        r.addOption("--skip-download")
        r.addOption("--no-warnings")
        r.addOption("--extractor-args", YT_CLIENTS)
        addSpeedOptions(r)
        extra.toList().chunked(2).forEach { if (it.size == 2) r.addOption(it[0], it[1]) else r.addOption(it[0]) }
        val out = YoutubeDL.getInstance().execute(r).out
        return JSONObject(out.substring(out.indexOf('{')))
    }

    /**
     * Quickly list the videos of a playlist or channel without downloading them (flat scan,
     * one light request per page of videos), like engine.scan_entries on the desktop.
     */
    fun scanEntries(url: String, limit: Int = 5000): ScanResult = scan(url, "--playlist-end", limit.toString())

    /**
     * One page of a channel or playlist, newest first: videos [start] to [start]+[count]-1 (counting from 1).
     * yt-dlp only reads as far into the channel as that page needs, so the first page opens quickly.
     */
    fun scanPage(url: String, start: Int, count: Int): ScanResult =
        scan(url, "--playlist-items", "$start:${start + count - 1}").let { it.copy(complete = it.entries.size < count) }

    private fun scan(url: String, vararg range: String): ScanResult {
        val out = mutableListOf<Entry>()
        val seen = HashSet<String>()

        fun add(entries: JSONArray?, section: String) {
            if (entries == null) return
            for (i in 0 until entries.length()) {
                val e = entries.optJSONObject(i) ?: continue
                val type = e.optString("_type")
                // A channel's "Everything" page lists its Videos/Shorts/Live tabs as sub-playlists
                if (e.has("entries") || ((type == "playlist" || type == "url") && e.optString("ie_key") == "YoutubeTab")) {
                    val sub = if (e.has("entries")) e else runCatching {
                        dumpJson(e.getString("url"), "--flat-playlist", *range)
                    }.getOrNull() ?: continue
                    add(sub.optJSONArray("entries"), sub.optString("title").ifEmpty { section })
                    continue
                }
                val id = e.optString("id")
                if (id.isEmpty() || !seen.add(id)) continue
                val live = e.optString("live_status")
                out += Entry(
                    id = id,
                    title = e.optString("title").ifEmpty { id },
                    duration = if (e.isNull("duration")) null else e.optDouble("duration"),
                    channel = e.optString("channel").ifEmpty { e.optString("uploader") },
                    live = live == "is_live" || live == "is_upcoming",
                    short = e.optString("url").contains("/shorts/"),
                    section = section,
                    uploaded = when {
                        !e.isNull("timestamp") && e.has("timestamp") -> e.optLong("timestamp")
                        e.optString("upload_date").length == 8 -> runCatching {
                            java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).parse(e.optString("upload_date"))!!.time / 1000
                        }.getOrNull()
                        else -> null
                    },
                    views = if (e.has("view_count") && !e.isNull("view_count")) e.optLong("view_count") else null,
                )
            }
        }

        val info = dumpJson(url, "--flat-playlist", *range)
        if (info.has("entries")) add(info.optJSONArray("entries"), "")
        else add(JSONArray().put(info), "")
        return ScanResult(
            title = info.optString("title"),
            channel = info.optString("channel").ifEmpty { info.optString("uploader") },
            entries = out,
            avatar = info.optJSONArray("thumbnails")?.let { th ->
                (0 until th.length()).mapNotNull { th.optJSONObject(it) }
                    .firstOrNull { it.optString("id") == "avatar_uncropped" }?.optString("url")
            }.orEmpty(),
        )
    }

    /** Subtitles YouTube offers for a video (for a list, its first video is used as a sample). */
    fun listSubtitles(url: String): List<SubTrack> {
        var info = dumpJson(url, "--playlist-items", "1")
        info.optJSONArray("entries")?.let { arr -> info = arr.optJSONObject(0) ?: return emptyList() }
        val out = mutableListOf<SubTrack>()
        fun collect(obj: JSONObject?, auto: Boolean) {
            obj ?: return
            obj.keys().asSequence().sorted().forEach { code ->
                if (code == "live_chat") return@forEach
                val tracks = obj.optJSONArray(code)
                val name = (0 until (tracks?.length() ?: 0)).firstNotNullOfOrNull {
                    tracks!!.optJSONObject(it)?.optString("name")?.takeIf { n -> n.isNotEmpty() }
                } ?: code
                out += SubTrack(code, "$name [$code]" + if (auto) " (auto-generated)" else "", auto)
            }
        }
        collect(info.optJSONObject("subtitles"), false)
        collect(info.optJSONObject("automatic_captions"), true)
        return out
    }

    // ------------------------------------------------------------------ network

    fun online(context: Context, wifiOnly: Boolean = false): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return false
        return !wifiOnly || caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    // ------------------------------------------------------------------ saving

    /**
     * Copy a finished file from the app's private work folder into the public
     * Download/YouTube Downloader/<subfolder> folder (visible in My Files, Gallery, VLC...).
     */
    fun saveToDownloads(context: Context, file: File, subFolder: String?): Uri? {
        val ext = file.extension.lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: if (ext == "mkv") "video/x-matroska" else "application/octet-stream"
        val rel = RELATIVE_ROOT + (subFolder?.let { safeName(it) + "/" } ?: "")
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, rel)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        try {
            resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out, 1 shl 20) } }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            file.delete()
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    fun safeName(s: String) = s.replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_").trim().take(120).ifEmpty { "Playlist" }

    fun humanSize(n: Long): String {
        var v = n.toDouble()
        for (unit in listOf("B", "KB", "MB", "GB")) {
            if (v < 1024 || unit == "GB") return if (unit == "B") "${v.toLong()} B" else "%.1f %s".format(v, unit)
            v /= 1024
        }
        return ""
    }

    fun humanDuration(sec: Double?): String {
        if (sec == null) return ""
        val s = sec.toLong()
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    val NETWORK_HINTS = listOf(
        "getaddrinfo", "name resolution", "timed out", "timeout", "connection", "network", "unreachable",
        "incompleteread", "remote end closed", "reset by peer", "ssl", "eof occurred", "unable to download",
        "giving up after", "http error 5",
    )
}
