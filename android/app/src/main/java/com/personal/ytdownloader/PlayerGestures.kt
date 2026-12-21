package com.personal.ytdownloader

import android.annotation.SuppressLint
import android.app.Activity
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings as AndroidSettings
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import androidx.media3.common.Player
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlin.math.abs

/** What a gesture is doing, shown over the video. [side]: -1 left, 0 middle, 1 right. [level]: 0..1 for a bar. */
data class GestureHint(val text: String, val side: Int, val kind: Kind, val level: Float? = null) {
    enum class Kind { SEEK, SPEED, VOLUME, BRIGHTNESS, SCRUB, ZOOM, PLAY, PAUSE }
}

/**
 * YouTube-style touch controls on the video:
 * double-tap left/right = back/forward 10 s (keep tapping to add more), double-tap middle = play/pause,
 * hold = 2x speed while held, swipe up/down on the left = brightness, on the right = volume,
 * swipe sideways = scrub, pinch = fill the screen / fit. A single tap shows or hides the controls.
 */
class PlayerGestures(
    private val activity: Activity,
    private val view: PlayerView,
    private val player: () -> Player?,
    private val onHint: (GestureHint?) -> Unit,
) : View.OnTouchListener {
    private enum class Mode { NONE, VOLUME, BRIGHTNESS, SCRUB }

    private val audio = activity.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val hide = Runnable { onHint(null) }
    private val endSeekRun = Runnable { seekSide = 0; seekTotal = 0 }

    private var seekSide = 0
    private var seekTotal = 0
    private var lastSeekTap = 0L
    private var speeding = false
    private var oldSpeed = 1f
    private var mode = Mode.NONE
    private var startVolume = 0f
    private var startBrightness = 0f
    private var scrubFrom = 0L
    private var scrubTo = 0L
    private var scaling = false

    private fun side(x: Float): Int = when {
        x < view.width * 0.35f -> -1
        x > view.width * 0.65f -> 1
        else -> 0
    }

    private fun show(h: GestureHint, ms: Long = 700) {
        handler.removeCallbacks(hide)
        // Get the buttons out of the way while a gesture shows what it's doing
        if (h.kind != GestureHint.Kind.PLAY && h.kind != GestureHint.Kind.PAUSE) view.hideController()
        onHint(h)
        if (ms > 0) handler.postDelayed(hide, ms)
    }

    private fun seekTap(s: Int) {
        val p = player() ?: return
        if (s != seekSide) { seekSide = s; seekTotal = 0 }
        seekTotal += 10
        lastSeekTap = System.currentTimeMillis()
        val target = (p.currentPosition + s * 10_000L).coerceIn(0L, if (p.duration > 0) p.duration else Long.MAX_VALUE)
        p.seekTo(target)
        show(GestureHint("${seekTotal} seconds", s, GestureHint.Kind.SEEK), 800)
        handler.removeCallbacks(endSeekRun)
        handler.postDelayed(endSeekRun, 800)
    }

    private val detector = GestureDetector(activity, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            // Already skipping: every further tap on the same side skips 10 s more
            if (seekSide != 0 && System.currentTimeMillis() - lastSeekTap < 800 && side(e.x) == seekSide) { seekTap(seekSide); return true }
            return false
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (System.currentTimeMillis() - lastSeekTap < 800) return true
            if (view.isControllerFullyVisible) view.hideController() else view.showController()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            val s = side(e.x)
            if (s != 0) seekTap(s)
            else player()?.let { p ->
                if (p.isPlaying) { p.pause(); show(GestureHint("Paused", 0, GestureHint.Kind.PAUSE)) }
                else { p.play(); show(GestureHint("Playing", 0, GestureHint.Kind.PLAY)) }
            }
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (scaling || mode != Mode.NONE) return
            val p = player() ?: return
            if (!p.isPlaying) return
            speeding = true
            oldSpeed = p.playbackParameters.speed
            p.setPlaybackSpeed(2f)
            show(GestureHint("2x speed", 0, GestureHint.Kind.SPEED), 0)
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (e1 == null || scaling || speeding || e2.pointerCount > 1) return false
            val totalX = e2.x - e1.x
            val totalY = e2.y - e1.y
            if (mode == Mode.NONE) {
                // Leave the screen edges to Android's own back/home swipes
                if (e1.y < view.height * 0.06f || e1.y > view.height * 0.94f) return false
                if (abs(totalY) > abs(totalX)) {
                    if (e1.x < view.width / 2f) {
                        mode = Mode.BRIGHTNESS
                        val cur = activity.window.attributes.screenBrightness
                        startBrightness = if (cur >= 0) cur else runCatching {
                            AndroidSettings.System.getInt(activity.contentResolver, AndroidSettings.System.SCREEN_BRIGHTNESS) / 255f
                        }.getOrDefault(0.5f)
                    } else {
                        mode = Mode.VOLUME
                        startVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()
                    }
                } else {
                    val p = player() ?: return false
                    mode = Mode.SCRUB
                    scrubFrom = p.currentPosition
                    scrubTo = scrubFrom
                }
            }
            val range = view.height * 0.6f
            when (mode) {
                Mode.VOLUME -> {
                    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    val v = (startVolume - totalY / range * max).coerceIn(0f, max.toFloat())
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, v.toInt(), 0)
                    show(GestureHint("Volume ${(v / max * 100).toInt()}%", 1, GestureHint.Kind.VOLUME, v / max), 0)
                }
                Mode.BRIGHTNESS -> {
                    val b = (startBrightness - totalY / range).coerceIn(0.01f, 1f)
                    activity.window.attributes = activity.window.attributes.apply { screenBrightness = b }
                    show(GestureHint("Brightness ${(b * 100).toInt()}%", -1, GestureHint.Kind.BRIGHTNESS, b), 0)
                }
                Mode.SCRUB -> {
                    val p = player() ?: return false
                    val dur = p.duration.takeIf { it > 0 } ?: return false
                    // A full swipe across the screen moves up to 90 seconds (less for short videos)
                    val span = minOf(90_000L, dur)
                    scrubTo = (scrubFrom + (totalX / view.width * span).toLong()).coerceIn(0L, dur)
                    val diff = (scrubTo - scrubFrom) / 1000
                    show(GestureHint("${if (diff >= 0) "+" else "-"}${clock(abs(diff))}   ${clock(scrubTo / 1000)} / ${clock(dur / 1000)}",
                        0, GestureHint.Kind.SCRUB, scrubTo.toFloat() / dur), 0)
                }
                Mode.NONE -> {}
            }
            return true
        }
    })

    private val scaler = ScaleGestureDetector(activity, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        private var total = 1f
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean { scaling = true; total = 1f; return true }
        override fun onScale(d: ScaleGestureDetector): Boolean { total *= d.scaleFactor; return true }
        override fun onScaleEnd(d: ScaleGestureDetector) {
            if (total > 1.08f) {
                view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                show(GestureHint("Filling the screen", 0, GestureHint.Kind.ZOOM))
            } else if (total < 0.92f) {
                view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                show(GestureHint("Whole picture", 0, GestureHint.Kind.ZOOM))
            }
        }
    })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(v: View, event: MotionEvent): Boolean {
        scaler.onTouchEvent(event)
        if (event.pointerCount == 1 && !scaling) detector.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (speeding) {
                speeding = false
                player()?.setPlaybackSpeed(oldSpeed)
                show(GestureHint("Normal speed", 0, GestureHint.Kind.SPEED), 500)
            }
            when (mode) {
                Mode.SCRUB -> { player()?.seekTo(scrubTo); handler.postDelayed(hide, 500) }
                Mode.VOLUME, Mode.BRIGHTNESS -> handler.postDelayed(hide, 600)
                Mode.NONE -> {}
            }
            mode = Mode.NONE
            scaling = false
        }
        return true
    }

    private fun clock(s: Long) = if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
