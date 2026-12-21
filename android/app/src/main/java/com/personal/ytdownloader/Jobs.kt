package com.personal.ytdownloader

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicLong

enum class JobStatus { QUEUED, RUNNING, DONE, FAILED, CANCELLED }

data class FailedItem(val key: String, val url: String, val title: String, val reason: String)

data class Job(
    val id: Long,
    val url: String,
    val scope: Scope,
    val format: Format,
    val quality: Quality,
    val subs: Boolean,
    val subLangs: String,
    val autoSubs: Boolean,
    val subsInside: Boolean,
    val cooldown: Boolean,
    val wifiOnly: Boolean,
    val title: String,
    val scan: ScanResult? = null,
    val skipIds: Set<String> = emptySet(),
    val status: JobStatus = JobStatus.QUEUED,
    val statusText: String = "Waiting...",
    val pct: Float = 0f,
    val speed: String = "",
    val eta: String = "",
    val item: String = "",
    val saved: Int = 0,
    val failed: List<FailedItem> = emptyList(),
    val log: List<String> = emptyList(),
    /** content:// links of the finished videos/MP3s, for the Play button */
    val savedUris: List<String> = emptyList(),
) {
    val wanted get() = scan?.let { s -> s.entries.count { it.id !in skipIds } } ?: 1
    val active get() = status == JobStatus.QUEUED || status == JobStatus.RUNNING
}

private class Cancelled : Exception()

/**
 * The download queue. Runs one job at a time in the background, like the desktop Downloader
 * thread, and reports progress through [jobs] (the screens and the notification watch it).
 */
object DownloadManager {
    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ids = AtomicLong(System.currentTimeMillis())
    private val wake = Mutex()

    private val _jobs = MutableStateFlow<List<Job>>(emptyList())
    val jobs: StateFlow<List<Job>> = _jobs

    private val _paused = MutableStateFlow(false)
    val paused: StateFlow<Boolean> = _paused

    /** null = still preparing yt-dlp, "" = ready, otherwise the error text */
    private val _ready = MutableStateFlow<String?>(null)
    val ready: StateFlow<String?> = _ready

    private val _ytdlpVersion = MutableStateFlow<String?>(null)
    val ytdlpVersion: StateFlow<String?> = _ytdlpVersion

    private val _updateText = MutableStateFlow("")
    val updateText: StateFlow<String> = _updateText

    @Volatile private var currentJob: Long? = null
    @Volatile private var updating = false

    fun init(context: Context) {
        app = context.applicationContext
        scope.launch {
            try {
                // First start unpacks the bundled Python + yt-dlp + ffmpeg (a few seconds)
                YoutubeDL.getInstance().init(app)
                FFmpeg.getInstance().init(app)
                Engine.setupSpeedUps(app)
                _ytdlpVersion.value = YoutubeDL.getInstance().version(app)
                _ready.value = ""
                autoUpdate()
            } catch (e: Throwable) {
                _ready.value = "Could not prepare yt-dlp: ${e.message}"
            }
        }
        scope.launch { worker() }
    }

    private fun workDir(key: String) = File(app.cacheDir, "work/" + key.hashCode().toUInt().toString(16))

    // ---------------------------------------------------------------- queue actions

    fun add(url: String, s: Settings, title: String, scan: ScanResult? = null, skip: Set<String> = emptySet()): Long {
        val job = Job(
            id = ids.incrementAndGet(), url = url, scope = s.scope, format = s.format, quality = s.quality,
            subs = s.subs, subLangs = s.subLangs, autoSubs = s.autoSubs, subsInside = s.subsInside,
            cooldown = s.cooldown, wifiOnly = s.wifiOnly, title = title, scan = scan, skipIds = skip,
        )
        _jobs.update { it + job }
        startService()
        return job.id
    }

    fun setSkip(id: Long, skip: Set<String>) = edit(id) { it.copy(skipIds = skip) }

    fun cancel(id: Long) {
        val j = _jobs.value.firstOrNull { it.id == id } ?: return
        if (!j.active) return
        edit(id) { it.copy(status = JobStatus.CANCELLED, statusText = "Cancelled") }
        if (currentJob == id) YoutubeDL.getInstance().destroyProcessById(id.toString())
    }

    fun remove(id: Long) {
        cancel(id)
        _jobs.update { list -> list.filterNot { it.id == id } }
    }

    fun clearFinished() = _jobs.update { list -> list.filter { it.active || it.failed.isNotEmpty() } }

    fun setPaused(p: Boolean) {
        _paused.value = p
        // yt-dlp can't be frozen on Android: stop it now, and it continues from its .part file on resume
        if (p) currentJob?.let { YoutubeDL.getInstance().destroyProcessById(it.toString()) }
        else startService()
    }

    /** Try the failed videos of a job again, in a new job (resumes from the pieces already downloaded). */
    fun retryFailed(id: Long, only: FailedItem? = null) {
        val j = _jobs.value.firstOrNull { it.id == id } ?: return
        val items = only?.let { listOf(it) } ?: j.failed
        if (items.isEmpty()) return
        edit(id) { it.copy(failed = it.failed - items.toSet()) }
        val scan = ScanResult(
            title = j.scan?.title ?: "", channel = j.scan?.channel ?: "",
            entries = items.map { Entry(it.key, it.title, null, "", false, false, "") },
        )
        val newJob = j.copy(
            id = ids.incrementAndGet(), scan = if (j.scan != null) scan else null,
            url = if (j.scan != null) j.url else items.first().url,
            title = if (items.size == 1) items.first().title else "Retry: ${j.title}",
            skipIds = emptySet(), status = JobStatus.QUEUED, statusText = "Waiting...", pct = 0f,
            speed = "", eta = "", item = "", saved = 0, failed = emptyList(), log = emptyList(), savedUris = emptyList(),
        )
        _jobs.update { it + newJob }
        startService()
    }

    /** Give up on failed videos and delete the pieces they left behind. */
    fun skipFailed(id: Long, only: FailedItem? = null) {
        val j = _jobs.value.firstOrNull { it.id == id } ?: return
        val items = only?.let { listOf(it) } ?: j.failed
        items.forEach { workDir(it.key).deleteRecursively() }
        edit(id) { it.copy(failed = it.failed - items.toSet()) }
    }

    private fun edit(id: Long, change: (Job) -> Job) =
        _jobs.update { list -> list.map { if (it.id == id) change(it) else it } }

    private fun log(id: Long, msg: String) = edit(id) { it.copy(log = (it.log + msg).takeLast(60)) }

    private fun job(id: Long) = _jobs.value.firstOrNull { it.id == id }

    private fun startService() {
        ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java))
    }

    // ---------------------------------------------------------------- updates

    private suspend fun autoUpdate() {
        val s = SettingsStore.state.value
        if (!s.autoUpdate || System.currentTimeMillis() - s.lastUpdateCheck < 24 * 3600_000L) return
        while (currentJob != null) delay(30_000) // never swap yt-dlp under a running download
        updateYtDlp(s.nightly, quiet = true)
    }

    fun updateYtDlpAsync(nightly: Boolean) = scope.launch { updateYtDlp(nightly, quiet = false) }

    private fun updateYtDlp(nightly: Boolean, quiet: Boolean) {
        if (updating) return
        if (currentJob != null) {
            _updateText.value = "Wait until the current download finishes, then try again."
            return
        }
        updating = true
        _updateText.value = "Checking for a newer yt-dlp..."
        try {
            val channel = if (nightly) YoutubeDL.UpdateChannel.NIGHTLY else YoutubeDL.UpdateChannel.STABLE
            val status = YoutubeDL.getInstance().updateYoutubeDL(app, channel)
            _ytdlpVersion.value = YoutubeDL.getInstance().version(app)
            _updateText.value = when (status) {
                YoutubeDL.UpdateStatus.DONE -> "Updated yt-dlp to ${_ytdlpVersion.value}."
                else -> "yt-dlp is up to date (${_ytdlpVersion.value})."
            }
            SettingsStore.update { it.copy(lastUpdateCheck = System.currentTimeMillis()) }
        } catch (e: Throwable) {
            _updateText.value = if (quiet) "" else "Update failed: ${e.message?.take(200)}"
        } finally {
            updating = false
        }
    }

    // ---------------------------------------------------------------- worker

    private suspend fun worker() {
        while (true) {
            val next = _jobs.value.firstOrNull { it.status == JobStatus.QUEUED }
            if (next == null || _paused.value || _ready.value != "" || updating) {
                delay(300)
                continue
            }
            currentJob = next.id
            edit(next.id) { it.copy(status = JobStatus.RUNNING, statusText = "Reading video info...") }
            try {
                process(next.id)
            } catch (_: Cancelled) {
                edit(next.id) { it.copy(status = JobStatus.CANCELLED, statusText = "Cancelled", speed = "", eta = "") }
            } catch (e: Throwable) {
                log(next.id, "Error: ${e.message}")
                edit(next.id) { it.copy(status = JobStatus.FAILED, statusText = "Error: ${e.message?.take(160)}") }
            } finally {
                currentJob = null
            }
        }
    }

    private suspend fun process(id: Long) {
        val start = job(id) ?: return
        if (start.scan == null) {
            downloadOne(id, start.url, key = start.url, title = start.title, subFolder = null, prefix = "")
        } else {
            val folder = listOf(start.scan.channel, start.scan.title).filter { it.isNotBlank() }
                .joinToString("/") { Engine.safeName(it) }.ifEmpty { "Playlist" }
            for (e in start.scan.entries) {
                val j = job(id) ?: return
                if (j.status == JobStatus.CANCELLED) throw Cancelled()
                if (e.id in j.skipIds) continue    // un/ticking in the picker while it runs still counts
                val done = j.scan!!.entries.takeWhile { it.id != e.id }.count { it.id !in j.skipIds } + 1
                val prefix = "Item $done/${j.wanted}: "
                edit(id) { it.copy(item = "$done/${it.wanted}") }
                if (j.cooldown && done > 1) cooldown(id, prefix)
                downloadOne(id, e.url, key = e.id, title = e.title, subFolder = folder, prefix = prefix)
            }
        }
        val j = job(id) ?: return
        if (j.status == JobStatus.CANCELLED) throw Cancelled()
        val text = when {
            j.failed.isEmpty() -> if (j.saved == 1) "Saved to Download/${Engine.FOLDER}" else "Saved ${j.saved} files"
            else -> "${j.saved} saved, ${j.failed.size} failed"
        }
        edit(id) {
            it.copy(status = if (j.failed.isEmpty()) JobStatus.DONE else JobStatus.FAILED, statusText = text,
                pct = 100f, speed = "", eta = "")
        }
    }

    /**
     * Download one video. If the connection drops, wait until it is back and carry on from where it
     * stopped (yt-dlp resumes from its .part files). If it still fails, keep its pieces and list it
     * under the job's failed videos so the user can retry or skip it.
     */
    private suspend fun downloadOne(id: Long, url: String, key: String, title: String, subFolder: String?, prefix: String) {
        val dir = workDir(key).apply { mkdirs() }
        var attempt = 1
        var shownTitle = title
        var lastErr = ""
        while (true) {
            val j = job(id) ?: throw Cancelled()
            if (j.status == JobStatus.CANCELLED) {
                dir.deleteRecursively(); throw Cancelled()
            }
            waitUntil(id, prefix) { !_paused.value }
            if (j.wifiOnly || !Engine.online(app)) {
                waitUntil(id, prefix + if (j.wifiOnly) "Waiting for Wi-Fi..." else "No internet connection. Waiting for it to come back...") {
                    Engine.online(app, j.wifiOnly)
                }
            }
            edit(id) { it.copy(statusText = prefix + if (attempt == 1) "Reading video info..." else "Resuming download (try $attempt)...", pct = 0f) }
            val req = Engine.buildRequest(url, j, dir)
            try {
                var lastUi = 0L
                YoutubeDL.getInstance().execute(req, id.toString()) { progress, eta, line ->
                    when {
                        line.startsWith("[download] Destination:") -> {
                            if (shownTitle.isBlank() || shownTitle.startsWith("http")) {
                                shownTitle = File(line.substringAfter("Destination:").trim()).name
                                    .replace(Regex("""(\.f\d+)?\.[A-Za-z0-9]+$"""), "")
                                edit(id) { it.copy(title = if (it.scan == null) shownTitle else it.title) }
                            }
                        }
                        line.startsWith("[Merger]") -> edit(id) { it.copy(statusText = prefix + "Merging video and audio...", speed = "", eta = "") }
                        line.startsWith("[ExtractAudio]") -> edit(id) { it.copy(statusText = prefix + "Converting to MP3...", speed = "", eta = "") }
                        line.startsWith("[EmbedSubtitle]") -> edit(id) { it.copy(statusText = prefix + "Adding subtitles...", speed = "", eta = "") }
                        line.startsWith("[download]") && progress > 0 -> {
                            val now = System.currentTimeMillis()
                            if (now - lastUi > 250) {
                                lastUi = now
                                val speed = Regex("""at\s+(\S+/s)""").find(line)?.groupValues?.get(1) ?: ""
                                edit(id) {
                                    it.copy(statusText = prefix + "Downloading ${shownTitle.take(60)}", pct = progress,
                                        speed = speed, eta = if (eta > 0) Engine.humanDuration(eta.toDouble()) else "")
                                }
                            }
                        }
                    }
                }
                // Finished: move the result(s) into Download/YouTube Downloader
                edit(id) { it.copy(statusText = prefix + "Saving to Download folder...", pct = 100f, speed = "", eta = "") }
                val all = dir.listFiles().orEmpty().filter { it.isFile && !it.name.contains(".part") }
                val files = all.filter { it.extension.lowercase() in Engine.MEDIA_EXT }
                if (files.isEmpty()) throw YoutubeDLException("yt-dlp finished but produced no file")
                val meta = runCatching {
                    JSONObject(File(dir, Engine.META_FILE).readLines().last { it.isNotBlank() })
                }.getOrNull()
                val uris = mutableListOf<String>()
                files.forEach { f ->
                    val size = f.length()
                    val uri = Engine.saveToDownloads(app, f, subFolder)
                    log(id, "Saved: ${f.name}")
                    if (uri != null) {
                        uris += uri.toString()
                        History.add(DownloadRecord(
                            videoId = meta?.optString("id").orEmpty().ifBlank { key.takeIf { k -> !k.startsWith("http") } ?: "" },
                            title = meta?.optString("title").orEmpty().ifBlank { f.nameWithoutExtension },
                            channel = meta?.optString("channel").orEmpty().ifBlank { meta?.optString("uploader").orEmpty() },
                            channelUrl = meta?.optString("channel_url").orEmpty().ifBlank { meta?.optString("uploader_url").orEmpty() },
                            duration = meta?.takeIf { m -> !m.isNull("duration") }?.optDouble("duration"),
                            format = j.format.short, quality = j.quality.label, size = size,
                            uri = uri.toString(), at = System.currentTimeMillis(),
                            kind = DownloadRecord.kindOf(meta),
                        ))
                    }
                }
                // Separate .srt files (when "Subtitles inside the video" is off) go next to the video
                all.filter { it.extension.lowercase() in Engine.EXTRA_EXT }
                    .forEach { runCatching { Engine.saveToDownloads(app, it, subFolder) } }
                dir.deleteRecursively()
                edit(id) { it.copy(saved = it.saved + files.size, savedUris = it.savedUris + uris) }
                return
            } catch (e: YoutubeDL.CanceledException) {
                // Either the user cancelled the job, or paused everything
                if (job(id)?.status == JobStatus.CANCELLED) {
                    dir.deleteRecursively(); throw Cancelled()
                }
                continue // paused: loop waits, then resumes from the .part file (same attempt)
            } catch (e: Exception) {
                if (job(id)?.status == JobStatus.CANCELLED) {
                    dir.deleteRecursively(); throw Cancelled()
                }
                if (_paused.value) continue
                lastErr = e.message.orEmpty()
                android.util.Log.w("ytdl", "yt-dlp failed for $url:\n$lastErr")
                log(id, lastErr.lines().lastOrNull { it.isNotBlank() } ?: "Download error")
                // Judge only yt-dlp's ERROR lines (verbose/debug lines mention "connection" etc. all the time)
                val errLines = lastErr.lines().filter { it.startsWith("ERROR") }.joinToString(" ").lowercase()
                val botCheck = "not a bot" in errLines
                val net = !botCheck && "sign in" !in errLines &&
                    (Engine.NETWORK_HINTS.any { errLines.contains(it) } || !Engine.online(app))
                // YouTube's "confirm you're not a bot" check is often passed on a later try,
                // so wait a little and ask again a few times before giving up.
                if (botCheck && attempt < 4) {
                    attempt++
                    edit(id) { it.copy(statusText = prefix + "YouTube asked for a bot check. Trying again shortly (try $attempt)...") }
                    delay(15_000L * attempt)
                    continue
                }
                if (attempt >= 6 || !net) break
                attempt++
                if (Engine.online(app)) delay(minOf(30_000L, 5_000L * attempt))
            }
        }
        // Keep the pieces and ask the user (Retry / Skip on the job card); the queue carries on meanwhile
        var reason = lastErr.lines().lastOrNull { it.startsWith("ERROR") } ?: lastErr.lines().lastOrNull { it.isNotBlank() } ?: "Unknown error"
        reason = reason.replace(Regex("""^ERROR:\s*(\[[^\]]+\]\s*)?(\S+:\s)?"""), "").take(220)
        if (Engine.NETWORK_HINTS.any { reason.lowercase().contains(it) } && "sign in" !in reason.lowercase()) {
            reason = "The connection kept failing (tried $attempt times)."
        }
        if ("not a bot" in reason) {
            reason = "YouTube asked to confirm you're not a bot (tried $attempt times). Retry later, or switch between Wi-Fi and mobile data."
        }
        edit(id) { it.copy(failed = it.failed + FailedItem(key, url, shownTitle.ifBlank { url }, reason)) }
    }

    /** Pause 5 to 15 s between playlist videos so YouTube doesn't block the session (never before the first). */
    private suspend fun cooldown(id: Long, prefix: String) {
        val until = System.currentTimeMillis() + (5_000L..15_000L).random()
        while (true) {
            val left = (until - System.currentTimeMillis() + 999) / 1000
            if (left <= 0) return
            if (job(id)?.status == JobStatus.CANCELLED) throw Cancelled()
            if (!_paused.value) edit(id) { it.copy(statusText = prefix + "Cooldown: next video in $left s", pct = 0f, speed = "", eta = "") }
            delay(500)
        }
    }

    private suspend fun waitUntil(id: Long, text: String, ok: () -> Boolean) {
        var shown = false
        while (!ok()) {
            if (job(id)?.status == JobStatus.CANCELLED) throw Cancelled()
            if (!shown) {
                shown = true
                edit(id) { it.copy(statusText = if (_paused.value) "Paused" else text, speed = "", eta = "") }
            }
            delay(1000)
        }
    }

    fun hasActive() = _jobs.value.any { it.active }
}
