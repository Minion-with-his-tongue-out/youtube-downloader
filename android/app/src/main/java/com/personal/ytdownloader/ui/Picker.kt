package com.personal.ytdownloader.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.personal.ytdownloader.Engine
import com.personal.ytdownloader.ScanResult

/**
 * YouTube-style list of a playlist/channel's videos with tick boxes, like the desktop picker.
 * Videos in [downloaded] (already saved before) are marked, and "New only" ticks just the rest.
 */
@Composable
fun PickerDialog(
    scan: ScanResult, initialSkip: Set<String>, editing: Boolean, onDismiss: () -> Unit,
    downloaded: Set<String> = emptySet(), onConfirm: (Set<String>) -> Unit,
) {
    var skip by remember { mutableStateOf(initialSkip) }
    var query by remember { mutableStateOf("") }
    val minimal = LocalMinimal.current
    val shown = remember(query) {
        if (query.isBlank()) scan.entries else scan.entries.filter { it.title.contains(query, ignoreCase = true) }
    }
    val chosen = scan.entries.size - skip.size

    // The dialog's own window doesn't get the system bar sizes, so take them from the screen behind it
    val bars = WindowInsets.systemBars.asPaddingValues()
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = androidx.compose.ui.platform.LocalView.current
        androidx.compose.runtime.SideEffect {
            (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window?.setFlags(
                android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        }
        AppBackground {
            Column(Modifier.fillMaxSize().padding(bars)) {
                Row(Modifier.padding(start = 18.dp, end = 18.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (scan.channel.isNotBlank() || scan.avatar.isNotBlank()) {
                        Avatar(scan.channel.ifBlank { scan.title }, 46.dp, scan.avatar)
                        Spacer(Modifier.width(12.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(scan.title.ifBlank { "Videos" }, style = MaterialTheme.typography.titleLarge,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(scan.channel.takeIf { it.isNotBlank() && it != scan.title }, "${scan.entries.size} videos",
                            downloaded.count { d -> scan.entries.any { it.id == d } }.takeIf { it > 0 }?.let { "$it already saved" })
                            .joinToString(" · "), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                    RoundIcon(Icons.Rounded.Close, "Close", onClick = onDismiss)
                }
                Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SearchField(query, "Search these videos") { query = it }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        PillButton("All", { skip = skip - shown.map { it.id }.toSet() })
                        PillButton("None", { skip = skip + shown.map { it.id } })
                        if (downloaded.isNotEmpty()) PillButton("New only", {
                            skip = (skip - shown.map { it.id }.toSet()) + shown.filter { it.id in downloaded }.map { it.id }
                        })
                        Text("$chosen of ${scan.entries.size} chosen", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 12.dp)) {
                    items(shown, key = { it.id }) { e ->
                        val ticked = e.id !in skip
                        Row(
                            Modifier.fillMaxWidth().clickable { skip = if (ticked) skip + e.id else skip - e.id }
                                .padding(horizontal = 6.dp, vertical = if (minimal) 4.dp else 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = ticked, onCheckedChange = null,
                                colors = CheckboxDefaults.colors(checkedColor = MaterialTheme.colorScheme.primary))
                            Spacer(Modifier.width(10.dp))
                            if (!minimal) {
                                Thumb(e.thumb, Modifier.width(132.dp).aspectRatio(16f / 9f)) {
                                    Badge(when {
                                        e.live -> "LIVE"
                                        e.short -> "SHORT"
                                        else -> Engine.humanDuration(e.duration)
                                    })
                                    if (e.id in downloaded) Badge("SAVED", Alignment.TopStart)
                                }
                                Spacer(Modifier.width(12.dp))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(e.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                val sub = listOfNotNull(
                                    e.section.takeIf { it.isNotBlank() },
                                    if (minimal) Engine.humanDuration(e.duration).takeIf { it.isNotBlank() } else null,
                                    if (minimal && e.id in downloaded) "already saved" else null,
                                ).joinToString(" · ")
                                if (sub.isNotBlank()) Text(sub, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            }
                        }
                    }
                }
                Row(Modifier.padding(18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    PillButton("Cancel", onDismiss, Modifier.weight(1f))
                    GradientButton(if (editing) "Save choice" else "Download $chosen", { onConfirm(skip) }, Modifier.weight(2f),
                        enabled = chosen > 0, icon = if (editing) null else Icons.Rounded.Download, height = 50.dp)
                }
            }
        }
    }
}
