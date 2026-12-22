package com.personal.ytdownloader.ui

import kotlinx.coroutines.delay
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.togetherWith
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateColor
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.AnimatedContent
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SubtitlesOff
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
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
import androidx.compose.runtime.SideEffect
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

/** The download is set up one question at a time, in this order. */
private enum class Step(val title: String) {
    LINK("Paste the link"), KIND("What is it?"), FORMAT("Video or music?"),
    QUALITY("Quality"), SUBS("Subtitles"), REVIEW("Ready to download"),
}

/** What the link already tells us, so we only ask what it doesn't. */
private enum class LinkKind { VIDEO, PLAYLIST, VIDEO_IN_PLAYLIST, CHANNEL, CHANNEL_TAB, UNKNOWN }

private val CHANNEL_RE = Regex("""/(@[^/?#]+|channel/[^/?#]+|c/[^/?#]+|user/[^/?#]+)(/[a-z]+)?/?([?#]|$)""")

private fun linkKind(link: String): LinkKind {
    val l = link.trim()
    val video = "watch?" in l && "v=" in l || "youtu.be/" in l || "/shorts/" in l || "/live/" in l || "/embed/" in l
    val list = "list=" in l
    val ch = CHANNEL_RE.find(l)
    return when {
        video && list -> LinkKind.VIDEO_IN_PLAYLIST
        video -> LinkKind.VIDEO
        list -> LinkKind.PLAYLIST
        ch != null -> if (channelTabOf(l) != null) LinkKind.CHANNEL_TAB else LinkKind.CHANNEL
        else -> LinkKind.UNKNOWN
    }
}

/** A channel link that already points at one tab, like .../@name/shorts */
private fun channelTabOf(link: String): ChannelTab? {
    val tab = CHANNEL_RE.find(link.trim())?.groupValues?.get(2)?.removePrefix("/") ?: return null
    return ChannelTab.values().firstOrNull { it.suffix == "/$tab" }
}

private fun guessScope(link: String) = when (linkKind(link)) {
    LinkKind.PLAYLIST -> Scope.PLAYLIST
    LinkKind.CHANNEL, LinkKind.CHANNEL_TAB -> Scope.CHANNEL
    else -> Scope.SINGLE
}

/** The "What is it?" step is only asked when the link leaves something open. */
private fun stepsFor(format: Format, link: String) = Step.values().filter {
    (it != Step.SUBS || format != Format.MP3) &&
        (it != Step.KIND || linkKind(link) in setOf(LinkKind.VIDEO_IN_PLAYLIST, LinkKind.CHANNEL, LinkKind.UNKNOWN))
}

private fun kindTitle(link: String) = when (linkKind(link)) {
    LinkKind.VIDEO_IN_PLAYLIST -> "This video or the playlist?"
    LinkKind.CHANNEL -> "Which part of the channel?"
    else -> "What is it?"
}

private fun qualityName(f: Format, q: Quality) = when (f) {
    Format.MP3 -> mapOf(Quality.LOWEST to "96 kbps", Quality.MEDIAN to "192 kbps", Quality.HIGHEST to "320 kbps")[q]!!
    else -> mapOf(Quality.LOWEST to "360p", Quality.MEDIAN to "720p", Quality.HIGHEST to "Best")[q]!!
}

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
    var step by rememberSaveable { mutableStateOf(Step.LINK) }
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var picker by remember { mutableStateOf<PickerState?>(null) }
    var subTracks by remember { mutableStateOf<List<SubTrack>?>(null) }
    var wantSubs by rememberSaveable { mutableStateOf(false) }  // "Add subtitles" chosen, languages being set

    fun set(change: (Settings) -> Settings) = SettingsStore.update(change)
    val steps = stepsFor(settings.format, url)
    /** Move on from [from] after a blink, so you see your choice light up. A second tap while it folds does nothing. */
    fun next(from: Step) {
        scope.launch {
            delay(130)
            if (step != from) return@launch
            val now = stepsFor(SettingsStore.state.value.format, url)
            step = now.getOrElse(now.indexOf(from) + 1) { Step.REVIEW }
        }
    }
    fun validLink(s: String) = s.trim().startsWith("http")

    fun useLink(link: String) {
        url = link
        if (validLink(link)) {
            val tab = channelTabOf(link)
            set { it.copy(scope = guessScope(link), channelTab = tab ?: it.channelTab) }
            // Skip "What is it?" when the link already says
            val s = stepsFor(settings.format, link)
            step = s[1]
        }
    }

    LaunchedEffect(shared) {
        if (shared != null) { useLink(shared); onSharedUsed() }
    }

    fun startOver() { url = ""; step = Step.LINK; wantSubs = false }

    fun addToQueue() {
        val link = url.trim()
        if (!validLink(link)) { error = "Paste a YouTube link first."; step = Step.LINK; return }
        if (settings.scope == Scope.SINGLE) {
            DownloadManager.add(link, settings, title = link)
            startOver()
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

    /** What was chosen at a finished step, shown on its folded card. */
    fun summary(s: Step) = when (s) {
        Step.LINK -> when (linkKind(url)) {
            LinkKind.VIDEO -> "Video · "
            LinkKind.PLAYLIST -> "Playlist · "
            LinkKind.CHANNEL_TAB -> "Channel ${settings.channelTab.label} · "
            else -> ""
        } + url.trim().removePrefix("https://").removePrefix("www.")
        Step.KIND -> settings.scope.label + if (settings.scope == Scope.CHANNEL) " · ${settings.channelTab.label}" else ""
        Step.FORMAT -> if (settings.format == Format.MP3) "Music · MP3" else "Video · ${settings.format.short}"
        Step.QUALITY -> qualityName(settings.format, settings.quality)
        Step.SUBS -> if (settings.subs) "Yes · ${settings.subLangs.ifBlank { "en" }}" else "No subtitles"
        Step.REVIEW -> ""
    }

    // Keep the open step on screen as you move through them
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(step) {
        if (step == Step.LINK) return@LaunchedEffect
        val idx = 2 + (if (ready != "") 1 else 0) + steps.indexOf(step)
        listState.animateScrollToItem((idx - 1).coerceAtLeast(0))
    }

    // Queue cards glide when one is added or removed, but simply follow along while a step above them opens
    var settled by remember(step, wantSubs) { mutableStateOf(false) }
    LaunchedEffect(step, wantSubs) { delay(700); settled = true }

    LazyColumn(
        modifier.fillMaxWidth(),
        state = listState,
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 140.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            ScreenHeader("Download", if (minimal) null else "One step at a time") {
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

        steps.forEachIndexed { i, s ->
            val pos = steps.indexOf(step)
            val state = when { i < pos -> StepState.DONE; i == pos -> StepState.NOW; else -> StepState.LATER }
            item(key = "step-${s.name}") {
                StepCard(Modifier, i + 1, if (s == Step.KIND) kindTitle(url) else s.title, state, summary(s), onEdit = { step = s }) {
                    when (s) {
                        Step.LINK -> {
                            LinkField(url, { url = it }) {
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()?.let { useLink(Engine.extractUrl(it) ?: it) }
                            }
                            if (!minimal && recent.isNotEmpty()) {
                                Label("Or one of your creators")
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                    items(recent, key = { it.url }) { c ->
                                        Column(Modifier.width(64.dp).clickable {
                                            url = c.url
                                            set { it.copy(scope = Scope.CHANNEL, channelTab = ChannelTab.VIDEOS) }
                                            step = Step.KIND
                                        }, horizontalAlignment = Alignment.CenterHorizontally) {
                                            Avatar(c.name, 52.dp, avatars[c.url])
                                            Spacer(Modifier.height(4.dp))
                                            Text(c.name, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                                        }
                                    }
                                }
                            }
                            GradientButton("Next", { if (validLink(url)) useLink(url.trim()) else error = "Paste a YouTube link first." },
                                Modifier.fillMaxWidth(), enabled = url.isNotBlank(), height = 50.dp)
                        }
                        Step.KIND -> if (linkKind(url) == LinkKind.CHANNEL) {
                            // It's a channel: the only open question is which part of it
                            if (settings.scope != Scope.CHANNEL) SideEffect { set { it.copy(scope = Scope.CHANNEL) } }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                ChannelTab.values().forEach { t ->
                                    SmallChoice(t.label, settings.channelTab == t) { set { it.copy(scope = Scope.CHANNEL, channelTab = t) }; next(s) }
                                }
                            }
                        } else if (linkKind(url) == LinkKind.VIDEO_IN_PLAYLIST) {
                            Option("Just this video", "Only the one you opened", Icons.Rounded.Movie,
                                settings.scope == Scope.SINGLE) { set { it.copy(scope = Scope.SINGLE) }; next(s) }
                            Option("The whole playlist", "Pick videos from the list it's in", Icons.Rounded.PlaylistPlay,
                                settings.scope == Scope.PLAYLIST) { set { it.copy(scope = Scope.PLAYLIST) }; next(s) }
                        } else {
                            val guess = guessScope(url)
                            Option("Single video", "Just this one video", Icons.Rounded.Movie,
                                settings.scope == Scope.SINGLE, hint = guess == Scope.SINGLE) {
                                set { it.copy(scope = Scope.SINGLE) }; next(s)
                            }
                            Option("Playlist", "Pick videos from the whole list", Icons.Rounded.PlaylistPlay,
                                settings.scope == Scope.PLAYLIST, hint = guess == Scope.PLAYLIST) {
                                set { it.copy(scope = Scope.PLAYLIST) }; next(s)
                            }
                            Option("Channel", "Pick videos from the creator's page", Icons.Rounded.People,
                                settings.scope == Scope.CHANNEL, hint = guess == Scope.CHANNEL) {
                                set { it.copy(scope = Scope.CHANNEL) }
                            }
                            Expand(settings.scope == Scope.CHANNEL) {
                                Label("Which part of the channel?")
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ChannelTab.values().forEach { t ->
                                        SmallChoice(t.label, settings.channelTab == t) { set { it.copy(channelTab = t) }; next(s) }
                                    }
                                }
                            }
                        }
                        Step.FORMAT -> {
                            Option("Video · MP4", "Plays on every phone, TV and computer", Icons.Rounded.Movie,
                                settings.format == Format.MP4) { set { it.copy(format = Format.MP4) }; next(s) }
                            Option("Video · MKV", "Same quality; some players can't open it", Icons.Rounded.VideoFile,
                                settings.format == Format.MKV) { set { it.copy(format = Format.MKV) }; next(s) }
                            Option("Music · MP3", "Sound only, with the cover picture", Icons.Rounded.MusicNote,
                                settings.format == Format.MP3) { set { it.copy(format = Format.MP3) }; next(s) }
                        }
                        Step.QUALITY -> {
                            val mp3 = settings.format == Format.MP3
                            val notes = if (mp3) listOf("Smallest file, fine for speech", "Good for music", "Best sound, biggest file")
                                else listOf("Small file, saves space", "HD, a good balance", "Highest available, biggest file")
                            Quality.values().forEachIndexed { qi, q ->
                                Option(qualityName(settings.format, q), notes[qi], if (mp3) Icons.Rounded.GraphicEq else Icons.Rounded.HighQuality,
                                    settings.quality == q) { set { it.copy(quality = q) }; next(s) }
                            }
                        }
                        Step.SUBS -> {
                            Option("No subtitles", null, Icons.Rounded.SubtitlesOff, !settings.subs && !wantSubs) {
                                wantSubs = false; set { it.copy(subs = false) }; next(s)
                            }
                            Option("Add subtitles", if (settings.subsInside) "Inside the video, switch them on or off while watching"
                                else "Saved as .srt files next to the video", Icons.Rounded.Subtitles, settings.subs || wantSubs) { wantSubs = true }
                            Expand(wantSubs) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    OutlinedTextField(settings.subLangs, { v -> set { it.copy(subLangs = v) } }, Modifier.weight(1f),
                                        label = { Text("Languages (e.g. en, vi)") }, singleLine = true, shape = RoundedCornerShape(16.dp))
                                    Spacer(Modifier.size(8.dp))
                                    PillButton("Pick", {
                                        busy = "Looking up subtitles..."
                                        scope.launch {
                                            try { subTracks = withContext(Dispatchers.IO) { Engine.listSubtitles(url.trim()) } }
                                            catch (e: Exception) { error = "Couldn't list subtitles: ${e.message?.take(200)}" }
                                            finally { busy = null }
                                        }
                                    }, enabled = busy == null)
                                }
                                ToggleRow("Include auto-generated", "YouTube's automatic captions when there are no real ones",
                                    settings.autoSubs) { v -> set { it.copy(autoSubs = v) } }
                                GradientButton("Next", { set { it.copy(subs = true) }; wantSubs = false; next(s) },
                                    Modifier.fillMaxWidth(), height = 50.dp, loading = busy != null, enabled = busy == null)
                            }
                        }
                        Step.REVIEW -> {
                            Text(if (settings.scope == Scope.SINGLE) "Everything is set. Tap Download to start."
                                else "Next you'll choose which videos to download.", fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            GradientButton(
                                busy ?: if (settings.scope == Scope.SINGLE) "Download" else "Choose videos",
                                { addToQueue() }, Modifier.fillMaxWidth(), enabled = busy == null, loading = busy != null,
                                icon = if (settings.scope == Scope.SINGLE) Icons.Rounded.Download else Icons.Rounded.PlaylistAdd,
                            )
                            TextButton(onClick = { startOver() }, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Start over") }
                        }
                    }
                }
            }
        }

        if (jobs.isNotEmpty()) item(key = "queue") {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
                Text("Queue", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
                if (jobs.any { !it.active }) TextButton(onClick = { DownloadManager.clearFinished() }) { Text("Clear finished") }
                if (jobs.any { it.active }) PillButton(if (paused) "Resume" else "Pause", { DownloadManager.setPaused(!paused) },
                    icon = if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause)
            }
        }
        items(jobs.reversed(), key = { it.id }) { job ->
            JobCard(Modifier.animateItem(placementSpec = if (settled) slideSpec() else snap()), job, paused, minimal, onEdit = { picker = PickerState(job.url, job.scan!!, job.skipIds, job.id) }, onPlay = {
                val recs = History.records.value.associateBy { it.uri }
                PlayerActivity.open(ctx, job.savedUris, job.savedUris.map { recs[it]?.title ?: job.title },
                    job.savedUris.map { if (recs[it]?.isAudio == true) "audio/mpeg" else "video/*" }, 0)
            })
        }
    }

    picker?.let { p ->
        val downloaded = remember(records) { records.map { it.videoId }.toSet() }
        PickerDialog(p.scan, p.skip, editing = p.jobId != null, onDismiss = { picker = null }, downloaded = downloaded) { skip, _ ->
            if (p.jobId != null) DownloadManager.setSkip(p.jobId, skip)
            else {
                p.scan.avatar.takeIf { it.isNotBlank() }?.let { History.setAvatar(p.url.substringBefore("/videos").substringBefore("/shorts").substringBefore("/streams"), it) }
                DownloadManager.add(p.url, settings, title = p.scan.title.ifBlank { p.url }, scan = p.scan, skip = skip)
                startOver()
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

private enum class StepState { DONE, NOW, LATER }

/**
 * One numbered step. Finished steps fold into a line with their answer (tap to change),
 * the current one is open, and later ones are dimmed so you can see what's coming.
 */
@Composable
private fun StepCard(modifier: Modifier, n: Int, title: String, state: StepState, summary: String, onEdit: () -> Unit,
                     content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    val primary = MaterialTheme.colorScheme.primary
    @Composable
    fun Number(state: StepState) {
        Box(Modifier.size(30.dp).clip(CircleShape).then(
            when (state) {
                StepState.LATER -> Modifier.border(1.5.dp, Glass.border, CircleShape)
                else -> Modifier.background(accentFill())
            }), contentAlignment = Alignment.Center) {
            if (state == StepState.DONE) Icon(Icons.Rounded.Check, null, tint = Color.White, modifier = Modifier.size(18.dp))
            else Text("$n", color = if (state == StepState.NOW) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Bold, fontSize = 14.sp)
        }
    }
    // One box that changes size, colour and roundness, while what's in it cross-fades
    val move = updateTransition(state, label = "step")
    val fill by move.animateColor({ fadeSpec() }, label = "fill") {
        when (it) { StepState.NOW -> Glass.fillStrong; StepState.DONE -> Glass.fill; StepState.LATER -> Glass.fill.copy(alpha = 0f) }
    }
    val line by move.animateColor({ fadeSpec() }, label = "line") { if (it == StepState.LATER) Glass.border.copy(alpha = 0f) else Glass.border }
    val corner by move.animateDp({ sizeSpec() }, label = "corner") { if (it == StepState.NOW) 26.dp else 20.dp }
    val shape = RoundedCornerShape(corner)
    Box(modifier.fillMaxWidth().clip(shape).background(fill).border(1.dp, line, shape)
        .clickable(enabled = state == StepState.DONE, onClick = onEdit)) {
        move.AnimatedContent(transitionSpec = {
            fadeIn(tween(200, delayMillis = 30)) togetherWith fadeOut(tween(150)) using SizeTransform(clip = true) { _, _ -> sizeSpec() }
        }) { shown ->
            when (shown) {
                StepState.NOW -> Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Number(shown); Spacer(Modifier.width(12.dp))
                        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    }
                    content()
                }
                StepState.DONE -> Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Number(shown); Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(title, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(summary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text("Change", color = primary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                StepState.LATER -> Row(Modifier.fillMaxWidth().alpha(0.5f).padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Number(shown); Spacer(Modifier.width(12.dp))
                    Text(title, fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** A big tappable answer. [selected] marks what was used last time; [hint] marks the app's guess. */
@Composable
private fun Option(title: String, note: String?, icon: ImageVector, selected: Boolean, hint: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    val line by animateColorAsState(if (selected) MaterialTheme.colorScheme.primary else Glass.border, fadeSpec(), label = "line")
    val width by animateDpAsState(if (selected) 2.dp else 1.dp, fadeSpec(), label = "width")
    val tint by animateColorAsState(if (selected) Color.White else MaterialTheme.colorScheme.primary, fadeSpec(), label = "tint")
    Row(
        Modifier.fillMaxWidth().clip(shape).background(Glass.fill)
            .border(width, line, shape)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).accentWhen(selected, Glass.fillStrong),
            contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            if (note != null) Text(note, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val tag = when { hint -> "Looks like this"; selected -> "Last time"; else -> null }
        if (tag != null) Text(tag, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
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
    val color by animateColorAsState(if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant, fadeSpec(), label = "choice")
    Text(text, fontSize = 13.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, color = color,
        modifier = Modifier.clip(RoundedCornerShape(50))
            .accentWhen(selected, Glass.fillStrong)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp))
}

@Composable
private fun JobCard(modifier: Modifier, job: Job, paused: Boolean, minimal: Boolean, onEdit: () -> Unit, onPlay: () -> Unit) {
    GlassCard(modifier, padding = PaddingValues(14.dp), shape = RoundedCornerShape(24.dp)) {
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
                val pct by animateFloatAsState(job.pct / 100f, tween(300, easing = LinearEasing), label = "progress")
                LinearProgressIndicator(progress = { pct }, Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(50)),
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
