package com.personal.ytdownloader.ui

import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.animation.core.animateFloatAsState
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personal.ytdownloader.BuildConfig
import com.personal.ytdownloader.DownloadManager
import com.personal.ytdownloader.Engine
import com.personal.ytdownloader.Settings
import com.personal.ytdownloader.SettingsStore
import com.personal.ytdownloader.ThemeMode

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(settings: Settings, modifier: Modifier = Modifier) {
    val version by DownloadManager.ytdlpVersion.collectAsStateWithLifecycle()
    val updateText by DownloadManager.updateText.collectAsStateWithLifecycle()
    fun set(change: (Settings) -> Settings) = SettingsStore.update(change)

    androidx.compose.foundation.layout.Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 140.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        ScreenHeader("Settings")

        Section("Appearance") {
            ToggleRow("Minimalist mode", "A calmer, simpler look: no thumbnails, glows or charts.", settings.minimal) { v -> set { it.copy(minimal = v) } }
            Segmented(ThemeMode.values().toList(), settings.theme, { it.label }) { t -> set { it.copy(theme = t) } }
            Label("Accent colour")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ACCENTS.forEach { (name, colors) ->
                    Swatch(selected = settings.accent == name, onClick = { set { it.copy(accent = name) } }) {
                        Box(Modifier.size(40.dp).background(accentBrush(colors), CircleShape))
                    }
                }
                if (Build.VERSION.SDK_INT >= 31) {
                    Swatch(selected = settings.accent == DYNAMIC, onClick = { set { it.copy(accent = DYNAMIC) } }) {
                        Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape),
                            contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Wallpaper, "Wallpaper colours") }
                    }
                }
            }
            if (settings.accent == DYNAMIC) Text("Using your wallpaper's colours (One UI colour palette).", fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        Section("Playing") {
            ToggleRow("Keep playing in the background", "Videos keep playing (sound only) when you leave the app or lock the screen, with play, pause and skip in the notification bar. Music always does.",
                settings.backgroundPlay) { v -> set { it.copy(backgroundPlay = v) } }
            Text("Player gestures: double-tap left or right to skip 10 seconds (keep tapping for more), double-tap the middle to pause, hold for 2x speed, swipe up or down on the left for brightness and on the right for volume, swipe sideways to scrub, pinch to fill the screen.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Section("Downloads") {
            ToggleRow("Subtitles inside the video", "One file with selectable subtitles. Off = separate .srt files.",
                settings.subsInside) { v -> set { it.copy(subsInside = v) } }
            ToggleRow("Cooldown between videos", "Waits 5 to 15 seconds between playlist videos so YouTube doesn't block you. Single videos start right away.",
                settings.cooldown) { v -> set { it.copy(cooldown = v) } }
            ToggleRow("Wi-Fi only", "Waits for Wi-Fi instead of using mobile data.", settings.wifiOnly) { v -> set { it.copy(wifiOnly = v) } }
            Text("Files are saved in Internal storage > Download > ${Engine.FOLDER}. Playlists and channels get their own folder.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        Section("Updates") {
            Text("yt-dlp version: ${version ?: "..."}")
            Text("App version: ${BuildConfig.VERSION_NAME}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            AppUpdateControls(showCheck = true)
            ToggleRow("Update yt-dlp automatically", "Checks once a day when the app opens. YouTube changes often, so keep this on.",
                settings.autoUpdate) { v -> set { it.copy(autoUpdate = v) } }
            ToggleRow("Use nightly builds", "Newest fixes first. Turn on if downloads suddenly stop working.",
                settings.nightly) { v -> set { it.copy(nightly = v) } }
            PillButton("Check yt-dlp now", { DownloadManager.updateYtDlpAsync(settings.nightly) })
            if (updateText.isNotEmpty()) Text(updateText, fontSize = 13.sp)
        }
        Section("Your data") {
            var ask by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
            Text("Download history and app use are kept only on this phone, for Insights and Creators.",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            PillButton("Clear history", { ask = true })
            if (ask) androidx.compose.material3.AlertDialog(
                onDismissRequest = { ask = false },
                title = { Text("Clear history?") },
                text = { Text("Insights and Creators start again from zero. Your downloaded files stay.") },
                confirmButton = { androidx.compose.material3.TextButton({ com.personal.ytdownloader.History.clear(); ask = false }) { Text("Clear") } },
                dismissButton = { androidx.compose.material3.TextButton({ ask = false }) { Text("Cancel") } },
            )
        }
    }
}

@Composable
private fun Swatch(selected: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
    val on by animateFloatAsState(if (selected) 1f else 0f, slideSpec(), label = "swatch")
    val ring = MaterialTheme.colorScheme.onSurface
    Box(
        Modifier.size(48.dp).border(3.dp, ring.copy(alpha = on.coerceIn(0f, 1f)), CircleShape)
            .clip(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.scale(1f - 0.08f * on)) { content() }
        Icon(Icons.Rounded.Check, null, tint = Color.White, modifier = Modifier.scale(on.coerceAtLeast(0f)).alpha(on.coerceIn(0f, 1f)))
    }
}
