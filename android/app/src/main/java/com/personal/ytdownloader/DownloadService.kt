package com.personal.ytdownloader

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch

/**
 * Keeps the app alive while the queue runs, so downloads continue with the screen off
 * or another app open, and shows the progress notification with Pause / Resume.
 */
class DownloadService : Service() {
    companion object {
        const val CHANNEL = "downloads"
        private const val NOTE_ID = 1
        private const val DONE_ID = 2
        const val ACTION_PAUSE = "pause"
        const val ACTION_RESUME = "resume"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wakeLock: PowerManager.WakeLock? = null
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> DownloadManager.setPaused(true)
            ACTION_RESUME -> DownloadManager.setPaused(false)
        }
        startForeground(NOTE_ID, build(DownloadManager.jobs.value, DownloadManager.paused.value),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (!started) {
            started = true
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ytdl:queue").apply { acquire(6 * 3600_000L) }
            @OptIn(kotlinx.coroutines.FlowPreview::class)
            scope.launch {
                DownloadManager.jobs.combine(DownloadManager.paused) { j, p -> j to p }
                    .sample(700)
                    .collect { (jobs, paused) ->
                        if (jobs.none { it.active }) {
                            finished(jobs)
                            stopSelf()
                        } else if (androidx.core.content.ContextCompat.checkSelfPermission(
                                this@DownloadService, android.Manifest.permission.POST_NOTIFICATIONS) == 0) {
                            NotificationManagerCompat.from(this@DownloadService).notify(NOTE_ID, build(jobs, paused))
                        }
                    }
            }
        }
        return START_NOT_STICKY
    }

    private fun openApp() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE
    )

    private fun action(name: String) = PendingIntent.getService(
        this, name.hashCode(), Intent(this, DownloadService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE
    )

    private fun build(jobs: List<Job>, paused: Boolean): Notification {
        val cur = jobs.firstOrNull { it.status == JobStatus.RUNNING } ?: jobs.firstOrNull { it.active }
        val waiting = jobs.count { it.status == JobStatus.QUEUED }
        val title = when {
            paused -> "Paused"
            cur == null -> "Preparing..."
            else -> cur.title.ifBlank { "Downloading" }
        }
        val line = buildString {
            if (cur != null && !paused) {
                if (cur.item.isNotEmpty()) append("${cur.item} · ")
                append(if (cur.speed.isNotEmpty()) "${cur.pct.toInt()}% · ${cur.speed}" else cur.statusText)
                if (cur.eta.isNotEmpty()) append(" · ${cur.eta} left")
            }
            if (waiting > 0) append(if (isEmpty()) "$waiting waiting" else "  (+$waiting waiting)")
        }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(title)
            .setContentText(line)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(openApp())
            .setProgress(100, cur?.pct?.toInt() ?: 0, cur == null || cur.speed.isEmpty() && !paused)
            .addAction(0, if (paused) "Resume" else "Pause", action(if (paused) ACTION_RESUME else ACTION_PAUSE))
            .build()
    }

    private fun finished(jobs: List<Job>) {
        if (jobs.isEmpty()) return
        val saved = jobs.sumOf { it.saved }
        val failed = jobs.sumOf { it.failed.size }
        if (androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) != 0) return
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(if (failed == 0) "Downloads finished" else "Downloads finished with problems")
            .setContentText("$saved saved to Download/${Engine.FOLDER}" + if (failed > 0) ", $failed failed (tap to retry)" else "")
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(this).notify(DONE_ID, n)
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }
}
