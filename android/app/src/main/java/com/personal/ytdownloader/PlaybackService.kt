package com.personal.ytdownloader

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Where you stopped each file, and which ones were watched to the end
 * (used by the player to continue, and by the Library's filters).
 */
object WatchState {
    private fun prefs(c: Context) = c.getSharedPreferences("positions", Context.MODE_PRIVATE)

    fun position(c: Context, uri: String) = prefs(c).getLong(uri, 0L)
    fun finished(c: Context): Set<String> = prefs(c).getStringSet("__finished", emptySet()).orEmpty()

    fun save(c: Context, uri: String, pos: Long, duration: Long) {
        val p = prefs(c)
        val done = finished(c).toMutableSet()
        p.edit().apply {
            // Forget the spot when nearly finished, so it starts from the beginning next time
            if (duration > 0 && pos >= duration - 10_000) { remove(uri); done += uri }
            else if (pos > 5_000) { putLong(uri, pos); done -= uri }
            putStringSet("__finished", done)
        }.apply()
    }

    fun markFinished(c: Context, uri: String) {
        prefs(c).edit().remove(uri).putStringSet("__finished", finished(c) + uri).apply()
    }
}

/**
 * Plays in the background with play/pause/skip in the notification bar and on the lock screen
 * (Media3 builds that notification from this session). The player screen controls it too.
 */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private val handler = Handler(Looper.getMainLooper())
    private var lastId: String? = null

    private val saver = object : Runnable {
        override fun run() {
            save()
            handler.postDelayed(this, 5_000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            // Pauses for calls and other apps' sound, and when headphones are unplugged
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                // Moving on by itself means the previous file played to the end
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) lastId?.let { WatchState.markFinished(this@PlaybackService, it) }
                lastId = item?.mediaId
                val saved = item?.mediaId?.let { WatchState.position(this@PlaybackService, it) } ?: 0L
                if (saved > 0 && reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT &&
                    reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) player.seekTo(saved)
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) player.currentMediaItem?.mediaId?.let { WatchState.markFinished(this@PlaybackService, it) }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                handler.removeCallbacks(saver)
                if (isPlaying) handler.postDelayed(saver, 5_000) else save()
            }
        })
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaSession.Builder(this, player)
            .setSessionActivity(open)
            .setCallback(object : MediaSession.Callback {
                // The player screen sends files by address; turn them back into playable items here
                override fun onAddMediaItems(
                    mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>,
                ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(mediaItems.map { m ->
                    m.buildUpon().setUri(m.requestMetadata.mediaUri ?: m.localConfiguration?.uri).build()
                }.toMutableList())
            })
            .build()
    }

    private fun save() {
        val p = session?.player ?: return
        val id = p.currentMediaItem?.mediaId ?: return
        if (p.playbackState == Player.STATE_IDLE) return
        WatchState.save(this, id, p.currentPosition, p.duration)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiping the app away stops it unless something is playing
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) {
            save()
            stopSelf()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(saver)
        save()
        session?.run { player.release(); release() }
        session = null
        super.onDestroy()
    }
}
