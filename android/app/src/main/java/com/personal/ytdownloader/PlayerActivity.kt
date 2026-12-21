package com.personal.ytdownloader

import android.app.PictureInPictureParams
import android.content.ComponentName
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.BrightnessMedium
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import com.google.common.util.concurrent.ListenableFuture
import com.personal.ytdownloader.ui.ACCENTS
import kotlinx.coroutines.delay

/**
 * The player screen. The playing itself happens in [PlaybackService] (so it can carry on in the
 * background with controls in the notification bar); this screen shows the video, the controls
 * and YouTube-style gestures ([PlayerGestures]). Full screen when turned sideways, and a small
 * floating window when you leave during a video.
 */
class PlayerActivity : ComponentActivity() {
    private var future: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var view: PlayerView? = null
    private var pendingIntent: Intent? = null
    private val title = mutableStateOf("")
    private val position = mutableStateOf("")
    private val audio = mutableStateOf(false)
    private val controlsShown = mutableStateOf(true)
    private val inPip = mutableStateOf(false)
    private val hint = mutableStateOf<GestureHint?>(null)

    private val listener = object : Player.Listener {
        override fun onMediaMetadataChanged(m: MediaMetadata) = refresh()
        override fun onMediaItemTransition(item: MediaItem?, reason: Int) = refresh()
        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED && controller?.hasNextMediaItem() == false) view?.showController()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // A new list to play (not just coming back to this screen, e.g. from the notification)
        if (savedInstanceState == null && intent.hasExtra(EXTRA_URIS)) pendingIntent = intent

        val accent = ACCENTS.getValue("violet")
        setContent {
            val pip by inPip
            Box(Modifier.fillMaxSize().background(
                if (audio.value) Brush.verticalGradient(listOf(accent[0].copy(alpha = 0.55f), Color(0xFF0D0A16), Color.Black))
                else Brush.verticalGradient(listOf(Color.Black, Color.Black)))) {
                AndroidView(factory = { ctx ->
                    PlayerView(ctx).apply {
                        view = this
                        player = controller
                        setShowSubtitleButton(true)
                        setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                        setBackgroundColor(android.graphics.Color.TRANSPARENT)
                        artworkDisplayMode = PlayerView.ARTWORK_DISPLAY_MODE_FIT
                        setFullscreenButtonClickListener { full ->
                            requestedOrientation = if (full) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                            else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                        }
                        setOnTouchListener(PlayerGestures(this@PlayerActivity, this, { controller }) { hint.value = it })
                    }
                }, update = { it.useController = !pip }, modifier = Modifier.fillMaxSize().navigationBarsPadding())

                // Show the title bar together with the player's own controls
                LaunchedEffect(Unit) {
                    while (true) { controlsShown.value = view?.isControllerFullyVisible == true; delay(250) }
                }

                if (!pip) hint.value?.let { HintOverlay(it) }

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
                            if (position.value.isNotEmpty()) Text(position.value, color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
                        }
                        Spacer(Modifier.size(12.dp))
                    }
                }
            }
        }
        applyFullscreen(resources.configuration)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.hasExtra(EXTRA_URIS)) {
            pendingIntent = intent
            controller?.let { play(it) }
        }
    }

    override fun onStart() {
        super.onStart()
        val f = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
        future = f
        f.addListener({
            val c = runCatching { f.get() }.getOrNull() ?: return@addListener
            controller = c
            c.addListener(listener)
            view?.player = c
            if (pendingIntent != null) play(c)
            else if (c.mediaItemCount == 0) finish()  // nothing playing and nothing to play
            refresh()
        }, ContextCompat.getMainExecutor(this))
    }

    /** Hand the list from [open] to the player and start. */
    private fun play(c: MediaController) {
        val i = pendingIntent ?: return
        pendingIntent = null
        val uris = i.getStringArrayListExtra(EXTRA_URIS).orEmpty()
        val titles = i.getStringArrayListExtra(EXTRA_TITLES).orEmpty()
        val mimes = i.getStringArrayListExtra(EXTRA_MIMES).orEmpty()
        val thumbs = i.getStringArrayListExtra(EXTRA_THUMBS).orEmpty()
        val artists = i.getStringArrayListExtra(EXTRA_ARTISTS).orEmpty()
        val start = i.getIntExtra(EXTRA_INDEX, 0).coerceIn(0, (uris.size - 1).coerceAtLeast(0))
        val items = uris.mapIndexed { n, u ->
            val isAudio = mimes.getOrNull(n)?.startsWith("audio") == true
            MediaItem.Builder().setUri(Uri.parse(u)).setMediaId(u)
                .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(Uri.parse(u)).build())
                .setMediaMetadata(MediaMetadata.Builder()
                    .setTitle(titles.getOrNull(n))
                    .setArtist(artists.getOrNull(n)?.takeIf { it.isNotBlank() })
                    .setArtworkUri(thumbs.getOrNull(n)?.takeIf { it.isNotBlank() && !isAudio }?.let { Uri.parse(it) })
                    .setMediaType(if (isAudio) MediaMetadata.MEDIA_TYPE_MUSIC else MediaMetadata.MEDIA_TYPE_VIDEO)
                    .build())
                .build()
        }
        if (items.isEmpty()) { finish(); return }
        c.setMediaItems(items, start, WatchState.position(this, uris[start]))
        c.prepare()
        c.play()
    }

    private fun refresh() {
        val c = controller ?: return
        title.value = c.mediaMetadata.title?.toString().orEmpty()
        audio.value = c.mediaMetadata.mediaType == MediaMetadata.MEDIA_TYPE_MUSIC
        position.value = if (c.mediaItemCount > 1) "${c.currentMediaItemIndex + 1} of ${c.mediaItemCount}" else ""
        view?.setShowNextButton(c.mediaItemCount > 1)
        view?.setShowPreviousButton(c.mediaItemCount > 1)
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
        val c = controller ?: return
        // Leaving while a video plays: keep it in a small floating window
        if (!audio.value && c.isPlaying) {
            val size = c.videoSize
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
        // The floating window was closed with its X (not opened back up): stop like YouTube does
        if (!isInPictureInPictureMode && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) controller?.pause()
    }

    override fun onStop() {
        val c = controller
        if (c != null) {
            val background = SettingsStore.state.value.backgroundPlay
            when {
                // Back button / closed: a video stops, music carries on in the notification bar
                isFinishing && !audio.value -> { c.pause(); c.clearMediaItems() }
                isFinishing -> {}
                isInPictureInPictureMode -> {}
                !audio.value && !background -> c.pause()
            }
            c.removeListener(listener)
        }
        view?.player = null
        future?.let { MediaController.releaseFuture(it) }
        future = null
        controller = null
        super.onStop()
    }

    companion object {
        private const val EXTRA_URIS = "uris"
        private const val EXTRA_TITLES = "titles"
        private const val EXTRA_MIMES = "mimes"
        private const val EXTRA_THUMBS = "thumbs"
        private const val EXTRA_ARTISTS = "artists"
        private const val EXTRA_INDEX = "index"

        /** Open the player on [index] of a list of files (next/previous move through the list). */
        fun open(context: Context, uris: List<String>, titles: List<String>, mimes: List<String>, index: Int,
                 thumbs: List<String> = emptyList(), artists: List<String> = emptyList()) {
            if (uris.isEmpty()) return
            context.startActivity(
                Intent(context, PlayerActivity::class.java)
                    .putStringArrayListExtra(EXTRA_URIS, ArrayList(uris))
                    .putStringArrayListExtra(EXTRA_TITLES, ArrayList(titles))
                    .putStringArrayListExtra(EXTRA_MIMES, ArrayList(mimes))
                    .putStringArrayListExtra(EXTRA_THUMBS, ArrayList(thumbs))
                    .putStringArrayListExtra(EXTRA_ARTISTS, ArrayList(artists))
                    .putExtra(EXTRA_INDEX, index)
            )
        }
    }
}

/** The bubble a gesture shows: a soft half-circle on the side for skipping, a pill with a bar for volume etc. */
@androidx.compose.runtime.Composable
private fun HintOverlay(h: GestureHint) {
    Box(Modifier.fillMaxSize()) {
        if (h.kind == GestureHint.Kind.SEEK) {
            Box(
                Modifier.align(if (h.side < 0) Alignment.CenterStart else Alignment.CenterEnd)
                    .fillMaxHeight().fillMaxWidth(0.4f)
                    .clip(androidx.compose.foundation.shape.GenericShape { size, _ ->
                        // A big curved edge, like YouTube's double-tap bubble
                        val w = size.width; val hgt = size.height
                        addOval(if (h.side < 0) androidx.compose.ui.geometry.Rect(-w, -hgt * 0.25f, w, hgt * 1.25f)
                            else androidx.compose.ui.geometry.Rect(0f, -hgt * 0.25f, w * 2, hgt * 1.25f))
                    })
                    .background(Color.White.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(if (h.side < 0) Icons.Rounded.FastRewind else Icons.Rounded.FastForward, null, tint = Color.White,
                        modifier = Modifier.size(34.dp))
                    Text(h.text, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                }
            }
            return@Box
        }
        val icon = when (h.kind) {
            GestureHint.Kind.SPEED -> Icons.Rounded.FastForward
            GestureHint.Kind.VOLUME -> Icons.AutoMirrored.Rounded.VolumeUp
            GestureHint.Kind.BRIGHTNESS -> Icons.Rounded.BrightnessMedium
            GestureHint.Kind.ZOOM -> Icons.Rounded.ZoomOutMap
            GestureHint.Kind.PAUSE -> Icons.Rounded.Pause
            GestureHint.Kind.PLAY -> Icons.Rounded.PlayArrow
            else -> null
        }
        Column(
            Modifier.align(if (h.kind == GestureHint.Kind.SPEED) Alignment.TopCenter else Alignment.Center)
                .padding(top = if (h.kind == GestureHint.Kind.SPEED) 90.dp else 0.dp)
                .clip(RoundedCornerShape(22.dp)).background(Color(0xB3000000)).padding(horizontal = 18.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (icon != null) { Icon(icon, null, tint = Color.White, modifier = Modifier.size(22.dp)); Spacer(Modifier.width(8.dp)) }
                Text(h.text, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            }
            h.level?.let { lv ->
                LinearProgressIndicator(progress = { lv }, Modifier.width(160.dp).height(5.dp).clip(RoundedCornerShape(50)),
                    color = Color.White, trackColor = Color.White.copy(alpha = 0.25f), drawStopIndicator = {})
            }
        }
    }
}
