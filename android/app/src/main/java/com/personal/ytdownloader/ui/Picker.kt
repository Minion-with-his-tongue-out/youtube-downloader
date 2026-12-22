package com.personal.ytdownloader.ui

import kotlinx.coroutines.flow.first
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.personal.ytdownloader.Engine
import com.personal.ytdownloader.Entry
import com.personal.ytdownloader.ScanResult
import kotlinx.coroutines.launch

private enum class Show(val label: String) { ALL("All"), NEW("Not saved yet"), SAVED("Already saved") }
private enum class Length(val label: String, val min: Double, val max: Double) {
    ANY("Any", 0.0, Double.MAX_VALUE), SHORT("Under 4 min", 0.0, 240.0),
    MEDIUM("4 to 20 min", 240.0, 1200.0), LONG("Over 20 min", 1200.0, Double.MAX_VALUE),
}
private enum class Order(val label: String) {
    DEFAULT("Newest first"), OLDEST("Oldest first"), VIEWS("Most viewed"),
    LONGEST("Longest"), SHORTEST("Shortest"), TITLE("Title A to Z"),
}

/** Loads more of a channel: videos [start] to [start]+[count]-1. */
typealias PageLoader = suspend (start: Int, count: Int) -> ScanResult

private const val PAGE = 60

/**
 * YouTube-style list of a playlist/channel's videos with tick boxes, like the desktop picker.
 * Videos in [downloaded] (already saved before) are marked, and "New only" ticks just the rest.
 * With a [loader], older videos load as you scroll ([scan] is then just the first page).
 * New videos arrive ticked when [tickNew], unticked otherwise.
 */
@Composable
fun PickerDialog(
    scan: ScanResult, initialSkip: Set<String>, editing: Boolean, onDismiss: () -> Unit,
    downloaded: Set<String> = emptySet(), loader: PageLoader? = null, tickNew: Boolean = true,
    onConfirm: (skip: Set<String>, scan: ScanResult) -> Unit,
) {
    var current by remember { mutableStateOf(scan) }
    var asked by remember { mutableStateOf(scan.entries.size) }  // how far into the list has been asked for
    var loading by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var skip by remember { mutableStateOf(initialSkip) }
    var query by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(Show.ALL) }
    var length by remember { mutableStateOf(Length.ANY) }
    var order by remember { mutableStateOf(Order.DEFAULT) }
    val minimal = LocalMinimal.current
    val scope = rememberCoroutineScope()
    val entries = current.entries
    val more = loader != null && !current.complete

    fun load(count: Int) {
        if (loading || loader == null || current.complete) return
        loading = true; loadError = null
        scope.launch {
            try {
                val page = loader(asked + 1, count)
                val known = current.entries.map { it.id }.toHashSet()
                val fresh = page.entries.filter { it.id !in known }
                if (!tickNew) skip = skip + fresh.map { it.id }
                asked += count
                current = current.copy(entries = current.entries + fresh, complete = page.complete)
            } catch (e: Exception) {
                loadError = "Couldn't load more: " + (e.message?.lines()?.lastOrNull { it.isNotBlank() }?.take(160) ?: "")
            } finally { loading = false }
        }
    }

    val shown = remember(entries, query, show, length, order, downloaded) {
        var list = entries.filter { e ->
            (query.isBlank() || e.title.contains(query, true)) &&
                when (show) { Show.ALL -> true; Show.NEW -> e.id !in downloaded; Show.SAVED -> e.id in downloaded } &&
                (length == Length.ANY || (e.duration != null && e.duration >= length.min && e.duration < length.max))
        }
        list = when (order) {
            Order.DEFAULT -> list
            Order.OLDEST -> if (list.all { it.uploaded != null }) list.sortedBy { it.uploaded } else list.reversed()
            Order.VIEWS -> list.sortedByDescending { it.views ?: -1 }
            Order.LONGEST -> list.sortedByDescending { it.duration ?: -1.0 }
            Order.SHORTEST -> list.sortedBy { it.duration ?: Double.MAX_VALUE }
            Order.TITLE -> list.sortedBy { it.title.lowercase() }
        }
        list
    }
    val filtering = query.isNotBlank() || show != Show.ALL || length != Length.ANY || order != Order.DEFAULT
    val chosen = entries.count { it.id !in skip }
    val saved = entries.count { it.id in downloaded }

    // Load the next page when the list is scrolled near its end (only while showing the plain list)
    val listState = rememberLazyListState()
    LaunchedEffect(listState, more, filtering) {
        if (!more || filtering) return@LaunchedEffect
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { last ->
            if (last >= listState.layoutInfo.totalItemsCount - 6) load(PAGE)
        }
    }

    // Slides up when opened; closing plays the way back down first
    val open = remember { MutableTransitionState(false).apply { targetState = true } }
    fun close(then: () -> Unit) {
        if (!open.targetState) return
        open.targetState = false
        scope.launch { snapshotFlow { open.isIdle && !open.currentState }.first { it }; then() }
    }

    // The dialog's own window doesn't get the system bar sizes, so take them from the screen behind it
    val bars = WindowInsets.systemBars.asPaddingValues()
    Dialog(onDismissRequest = { close(onDismiss) }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = androidx.compose.ui.platform.LocalView.current
        androidx.compose.runtime.SideEffect {
            (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window?.setFlags(
                android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        }
        AnimatedVisibility(open, enter = slideInVertically(sizeSpec()) { it / 4 } + fadeIn(fadeSpec()),
            exit = slideOutVertically(tween(200)) { it / 4 } + fadeOut(tween(180))) { AppBackground {
            Column(Modifier.fillMaxSize().padding(bars)) {
                Row(Modifier.padding(start = 18.dp, end = 18.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (current.channel.isNotBlank() || current.avatar.isNotBlank()) {
                        Avatar(current.channel.ifBlank { current.title }, 46.dp, current.avatar)
                        Spacer(Modifier.width(12.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(current.title.ifBlank { "Videos" }, style = MaterialTheme.typography.titleLarge,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(
                            current.channel.takeIf { it.isNotBlank() && it != current.title },
                            if (more) "newest ${entries.size} loaded" else if (entries.size == 1) "1 video" else "all ${entries.size} videos",
                            saved.takeIf { it > 0 }?.let { "$it already saved" },
                        ).joinToString(" · "), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                    RoundIcon(Icons.Rounded.Close, "Close", onClick = { close(onDismiss) })
                }
                Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SearchField(query, "Search these videos") { query = it }
                    FilterRow {
                        MenuChip("", Order.values().toList(), order, { it.label }, Icons.AutoMirrored.Rounded.Sort) { order = it }
                        if (downloaded.isNotEmpty()) MenuChip("Show", Show.values().toList(), show, { it.label }) { show = it }
                        MenuChip("Length", Length.values().toList(), length, { it.label }, Icons.Rounded.Timer) { length = it }
                    }
                    FilterRow {
                        PillButton("All", { skip = skip - shown.map { it.id }.toSet() })
                        PillButton("None", { skip = skip + shown.map { it.id } })
                        if (downloaded.isNotEmpty()) PillButton("New only", {
                            skip = (skip - shown.map { it.id }.toSet()) + shown.filter { it.id in downloaded }.map { it.id }
                        })
                        Text("$chosen chosen", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                LazyColumn(Modifier.weight(1f), state = listState, contentPadding = PaddingValues(horizontal = 12.dp)) {
                    items(shown, key = { it.id }) { e ->
                        PickRow(e, ticked = e.id !in skip, saved = e.id in downloaded, minimal = minimal, Modifier.animateItem()) {
                            skip = if (e.id !in skip) skip + e.id else skip - e.id
                        }
                    }
                    item {
                        Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            val muted = MaterialTheme.colorScheme.onSurfaceVariant
                            when {
                                loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(10.dp))
                                    Text("Loading older videos...", fontSize = 13.sp, color = muted)
                                }
                                loadError != null -> {
                                    Text(loadError!!, fontSize = 13.sp, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                                    PillButton("Try again", { load(PAGE) })
                                }
                                more -> {
                                    Text(if (filtering) "Only the newest ${entries.size} videos are searched so far."
                                        else "Showing the newest ${entries.size}. Scroll down for older ones.",
                                        fontSize = 13.sp, color = muted, textAlign = TextAlign.Center)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        PillButton("Load $PAGE more", { load(PAGE) })
                                        PillButton("Load all", { load(100_000) })
                                    }
                                }
                                loader != null -> Text(if (entries.size == 1) "That's everything: this channel has 1 video."
                                    else "That's everything: all ${entries.size}, back to the very first one.",
                                    fontSize = 13.sp, color = muted, textAlign = TextAlign.Center)
                            }
                            if (shown.isEmpty() && !loading) Text("No videos match.", fontSize = 13.sp, color = muted)
                        }
                    }
                }
                Row(Modifier.padding(18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    PillButton("Cancel", { close(onDismiss) }, Modifier.weight(1f))
                    GradientButton(if (editing) "Save choice" else "Download $chosen", { close { onConfirm(skip, current) } }, Modifier.weight(2f),
                        enabled = chosen > 0, icon = if (editing) null else Icons.Rounded.Download, height = 50.dp)
                }
            }
        } }
    }
}

@Composable
private fun PickRow(e: Entry, ticked: Boolean, saved: Boolean, minimal: Boolean, modifier: Modifier, onToggle: () -> Unit) {
    Row(
        modifier.fillMaxWidth().clickable(onClick = onToggle).padding(horizontal = 6.dp, vertical = if (minimal) 4.dp else 7.dp),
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
                if (saved) Badge("SAVED", Alignment.TopStart)
            }
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(e.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            val sub = listOfNotNull(
                if (minimal) Engine.humanDuration(e.duration).takeIf { it.isNotBlank() } else null,
                e.views?.let { views(it) },
                e.uploaded?.let { agoSeconds(it) },
                e.section.takeIf { it.isNotBlank() },
                if (minimal && saved) "already saved" else null,
            ).joinToString(" · ")
            if (sub.isNotBlank()) Text(sub, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

private fun views(n: Long): String = when {
    n >= 1_000_000_000 -> "%.1fB views".format(n / 1e9)
    n >= 1_000_000 -> "%.1fM views".format(n / 1e6)
    n >= 1_000 -> "%.0fK views".format(n / 1e3)
    else -> "$n views"
}.replace(".0", "")

/** "3 weeks ago" from a time in seconds. */
fun agoSeconds(s: Long): String {
    val days = (System.currentTimeMillis() / 1000 - s) / 86_400
    return when {
        days < 1 -> "today"
        days < 2 -> "yesterday"
        days < 14 -> "$days days ago"
        days < 60 -> "${days / 7} weeks ago"
        days < 730 -> "${days / 30} months ago"
        else -> "${days / 365} years ago"
    }
}
