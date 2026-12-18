package com.personal.ytdownloader.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personal.ytdownloader.ChannelTab
import com.personal.ytdownloader.DownloadManager
import com.personal.ytdownloader.Engine
import com.personal.ytdownloader.Format
import com.personal.ytdownloader.Job
import com.personal.ytdownloader.JobStatus
import com.personal.ytdownloader.Quality
import com.personal.ytdownloader.ScanResult
import com.personal.ytdownloader.Scope
import com.personal.ytdownloader.Settings
import com.personal.ytdownloader.SettingsStore
import com.personal.ytdownloader.SubTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The picker's open state: a new scan waiting to be queued, or an existing job being edited. */
private data class PickerState(val url: String, val scan: ScanResult, val skip: Set<String>, val jobId: Long? = null)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DownloadScreen(settings: Settings, shared: String?, onSharedUsed: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val jobs by DownloadManager.jobs.collectAsStateWithLifecycle()
    val paused by DownloadManager.paused.collectAsStateWithLifecycle()
    val ready by DownloadManager.ready.collectAsStateWithLifecycle()

    var url by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var picker by remember { mutableStateOf<PickerState?>(null) }
    var subTracks by remember { mutableStateOf<List<SubTrack>?>(null) }

    LaunchedEffect(shared) {
        if (shared != null) {
            url = shared
            // Guess the scope from the shared link
            val s = when {
                "list=" in shared && "watch" !in shared -> Scope.PLAYLIST
                "/@" in shared || "/channel/" in shared || "/c/" in shared -> Scope.CHANNEL
                else -> Scope.SINGLE
            }
            SettingsStore.update { it.copy(scope = s) }
            onSharedUsed()
        }
    }

    fun set(change: (Settings) -> Settings) = SettingsStore.update(change)

    fun addToQueue() {
        val link = url.trim()
        if (!link.startsWith("http")) { error = "Paste a YouTube link first."; return }
        if (settings.scope == Scope.SINGLE) {
            DownloadManager.add(link, settings, title = link)
            url = ""
            return
        }
        val target = if (settings.scope == Scope.CHANNEL) Engine.normaliseChannelUrl(link, settings.channelTab) else link
        busy = "Reading the list of videos..."
        scope.launch {
            try {
                val scan = withContext(Dispatchers.IO) { Engine.scanEntries(target) }
                if (scan.entries.isEmpty()) error = "No videos found at that link."
                else picker = PickerState(target, scan, emptySet())
            } catch (e: Exception) {
                error = "Couldn't read that link: ${e.message?.lines()?.lastOrNull { it.isNotBlank() }?.take(200)}"
            } finally { busy = null }
        }
    }

    LazyColumn(
        modifier.fillMaxWidth(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(accentBrush(LocalAccent.current)),
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Download, null, tint = androidx.compose.ui.graphics.Color.White)
                }
                Spacer(Modifier.size(10.dp))
                Text("YouTube Downloader", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            }
        }
        item { AppUpdateBanner() }
        if (ready != "") item {
            Section(null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (ready == null) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.size(10.dp))
                    Text(ready ?: "Preparing yt-dlp (first start takes a few seconds)...")
                }
            }
        }
        item {
            Section("Link") {
                OutlinedTextField(
                    value = url, onValueChange = { url = it }, modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Paste or share a YouTube link") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    trailingIcon = {
                        IconButton(onClick = {
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()?.let { url = Engine.extractUrl(it) ?: it }
                        }) { Icon(Icons.Rounded.ContentPaste, "Paste") }
                    },
                )
                Segmented(Scope.values().toList(), settings.scope, { it.label }) { s -> set { it.copy(scope = s) } }
                if (settings.scope == Scope.CHANNEL) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ChannelTab.values().forEach { t ->
                            FilterChip(selected = settings.channelTab == t, onClick = { set { it.copy(channelTab = t) } },
                                label = { Text(t.label) })
                        }
                    }
                }
            }
        }
        item {
            Section("Format") {
                Segmented(Format.values().toList(), settings.format, { it.short }) { f -> set { it.copy(format = f) } }
                Label("Quality")
                Segmented(Quality.values().toList(), settings.quality, { q ->
                    when (settings.format) {
                        Format.MP3 -> q.label + mapOf(Quality.LOWEST to " 96k", Quality.MEDIAN to " 192k", Quality.HIGHEST to " 320k")[q]
                        else -> q.label + mapOf(Quality.LOWEST to " 360p", Quality.MEDIAN to " 720p", Quality.HIGHEST to " max")[q]
                    }
                }) { q -> set { it.copy(quality = q) } }
            }
        }
        item {
            Section("Subtitles") {
                ToggleRow("Download subtitles", if (settings.format == Format.MP3) "Saved as .srt next to the MP3"
                    else if (settings.subsInside) "Embedded inside the video (soft subtitles)" else "Saved as .srt files",
                    settings.subs) { v -> set { it.copy(subs = v) } }
                if (settings.subs) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(settings.subLangs, { v -> set { it.copy(subLangs = v) } }, Modifier.weight(1f),
                            label = { Text("Languages (e.g. en, vi)") }, singleLine = true)
                        Spacer(Modifier.size(8.dp))
                        OutlinedButton(onClick = {
                            if (!url.startsWith("http")) { error = "Paste a link first to see its subtitles."; return@OutlinedButton }
                            busy = "Looking up subtitles..."
                            scope.launch {
                                try { subTracks = withContext(Dispatchers.IO) { Engine.listSubtitles(url.trim()) } }
                                catch (e: Exception) { error = "Couldn't list subtitles: ${e.message?.take(200)}" }
                                finally { busy = null }
                            }
                        }) { Text("Pick") }
                    }
                    ToggleRow("Include auto-generated", null, settings.autoSubs) { v -> set { it.copy(autoSubs = v) } }
                }
            }
        }
        item {
            Button(
                onClick = { addToQueue() }, enabled = busy == null, modifier = Modifier.fillMaxWidth().height(54.dp),
                shape = RoundedCornerShape(18.dp),
            ) {
                if (busy != null) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    Spacer(Modifier.size(10.dp))
                    Text(busy!!)
                } else Text(if (settings.scope == Scope.SINGLE) "Add to queue" else "Choose videos...", fontSize = 16.sp)
            }
        }
        if (jobs.isNotEmpty()) item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Queue", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (jobs.any { !it.active }) TextButton(onClick = { DownloadManager.clearFinished() }) { Text("Clear finished") }
                if (jobs.any { it.active }) {
                    FilledTonalIcon(if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                        if (paused) "Resume" else "Pause") { DownloadManager.setPaused(!paused) }
                }
            }
        }
        items(jobs.reversed(), key = { it.id }) { job ->
            JobCard(job, paused, onEdit = { picker = PickerState(job.url, job.scan!!, job.skipIds, job.id) })
        }
        item { Spacer(Modifier.height(24.dp)) }
    }

    picker?.let { p ->
        PickerDialog(p.scan, p.skip, editing = p.jobId != null, onDismiss = { picker = null }) { skip ->
            if (p.jobId != null) DownloadManager.setSkip(p.jobId, skip)
            else {
                DownloadManager.add(p.url, settings, title = p.scan.title.ifBlank { p.url }, scan = p.scan, skip = skip)
                url = ""
            }
            picker = null
        }
    }

    subTracks?.let { tracks ->
        SubtitlePicker(tracks, settings.subLangs, onDismiss = { subTracks = null }) { langs, auto ->
            set { it.copy(subLangs = langs, autoSubs = it.autoSubs || auto) }
            subTracks = null
        }
    }

    error?.let { msg ->
        AlertDialog(onDismissRequest = { error = null }, confirmButton = { TextButton({ error = null }) { Text("OK") } },
            text = { Text(msg) })
    }
}

@Composable
private fun FilledTonalIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, onClick: () -> Unit) {
    androidx.compose.material3.FilledTonalButton(onClick = onClick) {
        Icon(icon, null, Modifier.size(18.dp)); Spacer(Modifier.size(6.dp)); Text(text)
    }
}

@Composable
private fun JobCard(job: Job, paused: Boolean, onEdit: () -> Unit) {
    Section(null) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(job.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Chip(job.format.short + " · " + job.quality.label)
                    if (job.scan != null) {
                        Chip("${job.wanted} of ${job.scan.entries.size} videos ✎",
                            Modifier.clickable(enabled = job.active) { onEdit() })
                    }
                }
            }
            IconButton(onClick = { if (job.active) DownloadManager.cancel(job.id) else DownloadManager.remove(job.id) }) {
                Icon(Icons.Rounded.Close, if (job.active) "Cancel" else "Remove")
            }
        }
        val statusColor = when (job.status) {
            JobStatus.DONE -> MaterialTheme.colorScheme.primary
            JobStatus.FAILED -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }
        val text = if (paused && job.active) "Paused" else job.statusText
        Text(text, fontSize = 13.sp, color = statusColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (job.status == JobStatus.RUNNING) {
            if (job.speed.isNotEmpty()) {
                LinearProgressIndicator(progress = { job.pct / 100f }, Modifier.fillMaxWidth().clip(RoundedCornerShape(50)))
                Text("${job.pct.toInt()}%  ·  ${job.speed}" + if (job.eta.isNotEmpty()) "  ·  ${job.eta} left" else "",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (!paused) LinearProgressIndicator(Modifier.fillMaxWidth().clip(RoundedCornerShape(50)))
        }
        if (job.failed.isNotEmpty()) {
            Text("${job.failed.size} failed (the pieces are kept so a retry continues where it stopped):",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
            job.failed.take(5).forEach { f ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(f.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
                        Text(f.reason, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = { DownloadManager.retryFailed(job.id, f) }) { Icon(Icons.Rounded.Refresh, "Retry") }
                    IconButton(onClick = { DownloadManager.skipFailed(job.id, f) }) { Icon(Icons.Rounded.Close, "Skip") }
                }
            }
            if (job.failed.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { DownloadManager.retryFailed(job.id) }) { Text("Retry all") }
                OutlinedButton(onClick = { DownloadManager.skipFailed(job.id) }) { Text("Skip all") }
            }
        }
    }
}

@Composable
private fun SubtitlePicker(tracks: List<SubTrack>, current: String, onDismiss: () -> Unit, onPick: (String, Boolean) -> Unit) {
    val chosen = remember { mutableStateOf(current.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Subtitles on this video") },
        text = {
            if (tracks.isEmpty()) Text("This video has no subtitles.")
            else LazyColumn(Modifier.height(380.dp)) {
                items(tracks) { t ->
                    Row(Modifier.fillMaxWidth().clickable {
                        chosen.value = if (t.code in chosen.value) chosen.value - t.code else chosen.value + t.code
                    }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = t.code in chosen.value, onCheckedChange = null)
                        Spacer(Modifier.size(8.dp))
                        Text(t.label, fontSize = 14.sp, modifier = Modifier.padding(vertical = 10.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val auto = tracks.any { it.auto && it.code in chosen.value && tracks.none { o -> !o.auto && o.code == it.code } }
                onPick(chosen.value.joinToString(", "), auto)
            }) { Text("Use these") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
