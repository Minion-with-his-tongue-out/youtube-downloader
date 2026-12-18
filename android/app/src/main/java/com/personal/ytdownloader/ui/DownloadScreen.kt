package com.personal.ytdownloader.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personal.ytdownloader.ChannelTab
import com.personal.ytdownloader.DownloadManager
import com.personal.ytdownloader.Engine
import com.personal.ytdownloader.Format
import com.personal.ytdownloader.History
import com.personal.ytdownloader.Job
import com.personal.ytdownloader.JobStatus
import com.personal.ytdownloader.PlayerActivity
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
    val minimal = LocalMinimal.current
    val jobs by DownloadManager.jobs.collectAsStateWithLifecycle()
    val paused by DownloadManager.paused.collectAsStateWithLifecycle()
    val ready by DownloadManager.ready.collectAsStateWithLifecycle()
    val records by History.records.collectAsStateWithLifecycle()
    val avatars by History.avatars.collectAsStateWithLifecycle()
    val recent = remember(records) { History.creators(records).filter { it.url.isNotBlank() }.take(12) }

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
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 140.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            ScreenHeader("Download", if (minimal) null else "Paste or share a YouTube link") {
                RoundIcon(Icons.Rounded.ViewAgenda, if (minimal) "Turn off minimalist mode" else "Minimalist mode",
                    active = minimal) { set { it.copy(minimal = !it.minimal) } }
            }
        }
        item { AppUpdateBanner() }
        if (ready != "") item {
            GlassCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (ready == null) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.size(12.dp))
                    Text(ready ?: "Getting the downloader ready (first start takes a few seconds)...", fontSize = 14.sp)
                }
            }
        }
        item {
            GlassCard {
                LinkField(url, { url = it }) {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()?.let { url = Engine.extractUrl(it) ?: it }
                }
                Segmented(Scope.values().toList(), settings.scope, { it.label }) { s -> set { it.copy(scope = s) } }
                if (settings.scope == Scope.CHANNEL) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ChannelTab.values().forEach { t -> SmallChoice(t.label, settings.channelTab == t) { set { it.copy(channelTab = t) } } }
                    }
                }
            }
        }
        if (!minimal && recent.isNotEmpty()) item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Label("Your creators")
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(recent, key = { it.url }) { c ->
                        Column(Modifier.width(64.dp).clickable {
                            url = c.url
                            set { it.copy(scope = Scope.CHANNEL, channelTab = ChannelTab.VIDEOS) }
                        }, horizontalAlignment = Alignment.CenterHorizontally) {
                            Avatar(c.name, 56.dp, avatars[c.url])
                            Spacer(Modifier.height(4.dp))
                            Text(c.name, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
        }
        item {
            GlassCard {
                Label("Format")
                Segmented(Format.values().toList(), settings.format, { it.short }) { f -> set { it.copy(format = f) } }
                Label("Quality")
                Segmented(Quality.values().toList(), settings.quality, { q ->
                    when (settings.format) {
                        Format.MP3 -> mapOf(Quality.LOWEST to "96k", Quality.MEDIAN to "192k", Quality.HIGHEST to "320k")[q]!!
                        else -> mapOf(Quality.LOWEST to "360p", Quality.MEDIAN to "720p", Quality.HIGHEST to "Best")[q]!!
                    }
                }) { q -> set { it.copy(quality = q) } }
                ToggleRow("Subtitles", if (settings.format == Format.MP3) "Saved as .srt next to the MP3"
                    else if (settings.subsInside) "Inside the video (you can switch them on and off)" else "Saved as .srt files",
                    settings.subs) { v -> set { it.copy(subs = v) } }
                if (settings.subs) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(settings.subLangs, { v -> set { it.copy(subLangs = v) } }, Modifier.weight(1f),
                            label = { Text("Languages (e.g. en, vi)") }, singleLine = true, shape = RoundedCornerShape(16.dp))
                        Spacer(Modifier.size(8.dp))
                        PillButton("Pick", {
                            if (!url.startsWith("http")) { error = "Paste a link first to see its subtitles."; return@PillButton }
                            busy = "Looking up subtitles..."
                            scope.launch {
                                try { subTracks = withContext(Dispatchers.IO) { Engine.listSubtitles(url.trim()) } }
                                catch (e: Exception) { error = "Couldn't list subtitles: ${e.message?.take(200)}" }
                                finally { busy = null }
                            }
                        })
                    }
                    ToggleRow("Include auto-generated", null, settings.autoSubs) { v -> set { it.copy(autoSubs = v) } }
                }
            }
        }
        item {
            GradientButton(
                busy ?: if (settings.scope == Scope.SINGLE) "Download" else "Choose videos",
                { addToQueue() }, Modifier.fillMaxWidth(), enabled = busy == null, loading = busy != null,
                icon = if (settings.scope == Scope.SINGLE) Icons.Rounded.Download else Icons.Rounded.PlaylistAdd,
            )
        }
        if (jobs.isNotEmpty()) item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                Text("Queue", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
                if (jobs.any { !it.active }) TextButton(onClick = { DownloadManager.clearFinished() }) { Text("Clear finished") }
                if (jobs.any { it.active }) PillButton(if (paused) "Resume" else "Pause", { DownloadManager.setPaused(!paused) },
                    icon = if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause)
            }
        }
        items(jobs.reversed(), key = { it.id }) { job ->
            JobCard(job, paused, minimal, onEdit = { picker = PickerState(job.url, job.scan!!, job.skipIds, job.id) }, onPlay = {
                val recs = History.records.value.associateBy { it.uri }
                PlayerActivity.open(ctx, job.savedUris, job.savedUris.map { recs[it]?.title ?: job.title },
                    job.savedUris.map { if (recs[it]?.isAudio == true) "audio/mpeg" else "video/*" }, 0)
            })
        }
    }

    picker?.let { p ->
        val downloaded = remember(records) { records.map { it.videoId }.toSet() }
        PickerDialog(p.scan, p.skip, editing = p.jobId != null, onDismiss = { picker = null }, downloaded = downloaded) { skip ->
            if (p.jobId != null) DownloadManager.setSkip(p.jobId, skip)
            else {
                p.scan.avatar.takeIf { it.isNotBlank() }?.let { History.setAvatar(p.url.substringBefore("/videos").substringBefore("/shorts").substringBefore("/streams"), it) }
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

/** Big rounded link box with a paste button. */
@Composable
private fun LinkField(value: String, onChange: (String) -> Unit, onPaste: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(58.dp).clip(RoundedCornerShape(20.dp)).background(Glass.fillStrong)
            .border(1.dp, Glass.border, RoundedCornerShape(20.dp)).padding(start = 16.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Link, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text("YouTube link", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 15.sp)
            BasicTextField(value, onChange, singleLine = true, modifier = Modifier.fillMaxWidth(),
                textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        }
        if (value.isNotEmpty()) IconButton(onClick = { onChange("") }) { Icon(Icons.Rounded.Close, "Clear") }
        else Box(Modifier.clip(RoundedCornerShape(50)).background(accentFill()).clickable(onClick = onPaste)
            .padding(horizontal = 14.dp, vertical = 9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.ContentPaste, null, tint = Color.White, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Paste", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun SmallChoice(text: String, selected: Boolean, onClick: () -> Unit) {
    Text(text, fontSize = 13.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.clip(RoundedCornerShape(50))
            .background(if (selected) accentFill() else androidx.compose.ui.graphics.Brush.linearGradient(listOf(Glass.fillStrong, Glass.fillStrong)))
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp))
}

@Composable
private fun JobCard(job: Job, paused: Boolean, minimal: Boolean, onEdit: () -> Unit, onPlay: () -> Unit) {
    GlassCard(padding = PaddingValues(14.dp), shape = RoundedCornerShape(24.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            if (!minimal) {
                val vid = if (job.scan == null) Engine.videoId(job.url) else job.scan.entries.firstOrNull { it.id !in job.skipIds }?.id
                Thumb(vid?.let { "https://i.ytimg.com/vi/$it/mqdefault.jpg" }, Modifier.width(104.dp).aspectRatio(16f / 9f),
                    audio = job.format == Format.MP3) {
                    if (job.status == JobStatus.DONE && job.savedUris.isNotEmpty()) Box(
                        Modifier.matchParentSize().background(Color(0x55000000)).clickable(onClick = onPlay),
                        contentAlignment = Alignment.Center) { Icon(Icons.Rounded.PlayArrow, "Play", tint = Color.White) }
                }
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(job.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Chip(job.format.short + " · " + job.quality.label)
                    if (job.scan != null) {
                        Chip("${job.wanted} of ${job.scan.entries.size} ✎", Modifier.clickable(enabled = job.active) { onEdit() })
                    }
                }
            }
            IconButton(onClick = { if (job.active) DownloadManager.cancel(job.id) else DownloadManager.remove(job.id) }) {
                Icon(Icons.Rounded.Close, if (job.active) "Cancel" else "Remove", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        val statusColor = when (job.status) {
            JobStatus.DONE -> MaterialTheme.colorScheme.primary
            JobStatus.FAILED -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }
        val text = if (paused && job.active) "Paused" else job.statusText
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text, fontSize = 13.sp, color = statusColor, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (job.status == JobStatus.DONE && job.savedUris.isNotEmpty()) PillButton("Play", onPlay, icon = Icons.Rounded.PlayArrow)
        }
        if (job.status == JobStatus.RUNNING) {
            if (job.speed.isNotEmpty()) {
                LinearProgressIndicator(progress = { job.pct / 100f }, Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(50)),
                    trackColor = Glass.fillStrong, drawStopIndicator = {})
                Text("${job.pct.toInt()}%  ·  ${job.speed}" + if (job.eta.isNotEmpty()) "  ·  ${job.eta} left" else "",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (!paused) LinearProgressIndicator(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(50)),
                trackColor = Glass.fillStrong)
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
                GradientButton("Retry all", { DownloadManager.retryFailed(job.id) }, height = 42.dp)
                PillButton("Skip all", { DownloadManager.skipFailed(job.id) })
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
