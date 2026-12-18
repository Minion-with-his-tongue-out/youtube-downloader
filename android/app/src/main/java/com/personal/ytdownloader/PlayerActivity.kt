package com.personal.ytdownloader

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.util.Rational
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.personal.ytdownloader.ui.ACCENTS

/**
 * Plays downloaded videos and MP3s inside the app. Remembers where you stopped each file,
 * goes full screen when turned sideways, and shrinks to picture-in-picture when you leave.
 */
class PlayerActivity : ComponentActivity() {
    private lateinit var player: ExoPlayer
    private var uris: List<String> = emptyList()
    private var mimes: List<String> = emptyList()
    private val title = mutableStateOf("")
    private val controlsShown = mutableStateOf(true)
    private val inPip = mutableStateOf(false)
    private var view: PlayerView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        uris = intent.getStringArrayListExtra(EXTRA_URIS).orEmpty()
        mimes = intent.getStringArrayListExtra(EXTRA_MIMES).orEmpty()
        val titles = intent.getStringArrayListExtra(EXTRA_TITLES).orEmpty()
        val start = intent.getIntExtra(EXTRA_INDEX, 0).coerceIn(0, (uris.size - 1).coerceAtLeast(0))

        player = ExoPlayer.Builder(this).build().apply {
            setMediaItems(uris.mapIndexed { i, u ->
                MediaItem.Builder().setUri(Uri.parse(u)).setMediaId(u)
                    .setMediaMetadata(MediaMetadata.Builder().setTitle(titles.getOrNull(i)).build()).build()
            }, start, positions().getLong(uris.getOrNull(start) ?: "", 0L))
            addListener(object : Player.Listener {
                override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                    title.value = item?.mediaMetadata?.title?.toString().orEmpty()
                    // Continue the next file where it was left too
                    val saved = positions().getLong(item?.mediaId ?: "", 0L)
                    if (saved > 0 && reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) seekTo(saved)
                }
            })
            prepare()
            playWhenReady = true
        }
        title.value = titles.getOrNull(start).orEmpty()

        val accent = ACCENTS.getValue("violet")
        setContent {
            val pip by inPip
            Box(Modifier.fillMaxSize().background(
                if (isAudio()) Brush.verticalGradient(listOf(accent[0].copy(alpha = 0.55f), Color(0xFF0D0A16), Color.Black))
                else Brush.verticalGradient(listOf(Color.Black, Color.Black)))) {
                AndroidView(factory = { ctx ->
                    PlayerView(ctx).apply {
                        view = this
                        player = this@PlayerActivity.player
                        setShowNextButton(uris.size > 1)
                        setShowPreviousButton(uris.size > 1)
                        setShowSubtitleButton(true)
                        setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                        setBackgroundColor(android.graphics.Color.TRANSPARENT)
                        artworkDisplayMode = PlayerView.ARTWORK_DISPLAY_MODE_FIT
                        setFullscreenButtonClickListener { full ->
                            requestedOrientation = if (full) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                            else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                        }
                    }
                }, update = { it.useController = !pip }, modifier = Modifier.fillMaxSize().navigationBarsPadding())
                // Show the title bar together with the player's own controls
                LaunchedEffect(Unit) {
                    while (true) { controlsShown.value = view?.isControllerFullyVisible == true; delay(250) }
                }

                AnimatedVisibility(controlsShown.value && !pip, enter = fadeIn(), exit = fadeOut()) {
                    Row(
                        Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0xAA000000), Color.Transparent)))
                            .statusBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = { finish() }) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = Color.White)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(title.value, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (uris.size > 1) Text("${player.currentMediaItemIndex + 1} of ${uris.size}",
                                color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
                        }
                        Spacer(Modifier.size(12.dp))
                    }
                }
            }
        }
        applyFullscreen(resources.configuration)
    }

    private fun isAudio() = mimes.getOrNull(player.currentMediaItemIndex)?.startsWith("audio") == true

    private fun positions() = getSharedPreferences("positions", Context.MODE_PRIVATE)

    private fun savePosition() {
        val id = player.currentMediaItem?.mediaId ?: return
        val pos = player.currentPosition
        val dur = player.duration
        positions().edit().apply {
            // Forget it when nearly finished, so it starts from the beginning next time
            if (pos > 5_000 && (dur <= 0 || pos < dur - 10_000)) putLong(id, pos) else remove(id)
        }.apply()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyFullscreen(newConfig)
    }

    /** Sideways = full screen without the status/navigation bars. */
    private fun applyFullscreen(c: Configuration) {
        val ctl = WindowCompat.getInsetsController(window, window.decorView)
        ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (c.orientation == Configuration.ORIENTATION_LANDSCAPE) ctl.hide(WindowInsetsCompat.Type.systemBars())
        else ctl.show(WindowInsetsCompat.Type.systemBars())
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Leaving while a video plays: keep it in a small floating window
        if (!isAudio() && player.isPlaying) {
            val size = player.videoSize
            val ratio = if (size.width > 0 && size.height > 0)
                Rational(size.width, size.height).let { r ->
                    // Android only accepts ratios between 1:2.39 and 2.39:1
                    if (r.toFloat() > 2.39f) Rational(239, 100) else if (r.toFloat() < 0.42f) Rational(100, 239) else r
                } else Rational(16, 9)
            runCatching { enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(ratio).build()) }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip.value = isInPictureInPictureMode
    }

    override fun onStop() {
        super.onStop()
        savePosition()
        // Videos pause when the screen is left (unless floating); MP3s keep playing
        if (!isInPictureInPictureMode && !isAudio()) player.pause()
    }

    override fun onDestroy() {
        savePosition()
        player.release()
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_URIS = "uris"
        private const val EXTRA_TITLES = "titles"
        private const val EXTRA_MIMES = "mimes"
        private const val EXTRA_INDEX = "index"

        /** Open the player on [index] of a list of files (next/previous move through the list). */
        fun open(context: Context, uris: List<String>, titles: List<String>, mimes: List<String>, index: Int) {
            if (uris.isEmpty()) return
            context.startActivity(
                Intent(context, PlayerActivity::class.java)
                    .putStringArrayListExtra(EXTRA_URIS, ArrayList(uris))
                    .putStringArrayListExtra(EXTRA_TITLES, ArrayList(titles))
                    .putStringArrayListExtra(EXTRA_MIMES, ArrayList(mimes))
                    .putExtra(EXTRA_INDEX, index)
            )
        }
    }
}
