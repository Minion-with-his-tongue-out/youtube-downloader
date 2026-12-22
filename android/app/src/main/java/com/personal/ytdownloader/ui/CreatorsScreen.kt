package com.personal.ytdownloader.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.People
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.personal.ytdownloader.ChannelTab
import com.personal.ytdownloader.Creator
import com.personal.ytdownloader.DownloadManager
import com.personal.ytdownloader.Engine
import com.personal.ytdownloader.History
import com.personal.ytdownloader.ScanResult
import com.personal.ytdownloader.Scope
import com.personal.ytdownloader.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class Browse(val creator: Creator, val url: String, val scan: ScanResult)

/** Channels you've downloaded from. Tap one to see its newest videos and pick more to download. */
@Composable
fun CreatorsScreen(settings: Settings, modifier: Modifier = Modifier) {
    val records by History.records.collectAsStateWithLifecycle()
    val avatars by History.avatars.collectAsStateWithLifecycle()
    val creators = remember(records) { History.creators(records) }
    val minimal = LocalMinimal.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var tab by remember { mutableStateOf(ChannelTab.VIDEOS) }
    // Creators you've saved this kind from (counted from just those downloads), then everyone else
    val withKind = remember(records, tab) { History.creators(records.filter { it.kind == tab }) }
    val others = remember(creators, withKind) {
        val have = withKind.map { it.url.ifBlank { it.name } }.toSet()
        creators.filter { it.url.ifBlank { it.name } !in have }
    }
    val noun = when (tab) { ChannelTab.SHORTS -> "Shorts"; ChannelTab.LIVE -> "live streams"; else -> "videos" }
    var loading by remember { mutableStateOf<String?>(null) }
    var browse by remember { mutableStateOf<Browse?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    fun open(c: Creator) {
        if (c.url.isBlank()) { error = "YouTube didn't say which channel this came from, so it can't be browsed."; return }
        loading = c.url
        scope.launch {
            try {
                val url = Engine.normaliseChannelUrl(c.url, tab)
                val scan = withContext(Dispatchers.IO) { Engine.scanPage(url, 1, 60) }
                History.setAvatar(c.url, scan.avatar)
                // Now we know for sure which of your saved files are in this tab
                History.learnKind(scan.entries.map { it.id }.filter { it in c.videoIds }, tab)
                if (scan.entries.isEmpty()) error = "No ${tab.label.lowercase()} found on ${c.name}."
                else browse = Browse(c, url, scan.copy(title = c.name, channel = "", avatar = scan.avatar.ifBlank { avatars[c.url].orEmpty() }))
            } catch (e: Exception) {
                error = "Couldn't load ${c.name}: ${e.message?.lines()?.lastOrNull { it.isNotBlank() }?.take(200)}"
            } finally { loading = null }
        }
    }

    fun match(list: List<Creator>) = if (query.isBlank()) list else list.filter { it.name.contains(query, true) }
    val shown = match(withKind)
    val rest = match(others)

    LazyColumn(modifier.fillMaxWidth(), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 140.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { ScreenHeader("Creators", "${creators.size} channels you've downloaded from") }
        if (creators.isNotEmpty()) {
            item { SearchField(query, "Find a creator") { query = it } }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Label("Show")
                    Segmented(listOf(ChannelTab.VIDEOS, ChannelTab.SHORTS, ChannelTab.LIVE), tab, { it.label }) { tab = it }
                }
            }
            item {
                Text(if (withKind.isEmpty()) "You haven't saved any $noun yet. Tap a creator to browse theirs."
                    else "${withKind.size} ${if (withKind.size == 1) "creator" else "creators"} you've saved $noun from. Tap one to browse their $noun.",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else item {
            EmptyState(Icons.Rounded.People, "No creators yet",
                "After you download a video, its channel appears here so you can quickly grab more of their videos.")
        }
        // Same key in both groups, so a creator glides between them when the choice changes
        items(shown, key = { it.url.ifBlank { it.name } }) { c -> Box(Modifier.animateItem()) {
            if (minimal) CreatorRow(c, noun, avatars[c.url], loading == c.url) { open(c) }
            else CreatorCard(c, noun, avatars[c.url], loading == c.url) { open(c) }
        } }
        if (rest.isNotEmpty()) {
            item(key = "others") { Box(Modifier.animateItem()) { Label(if (shown.isEmpty()) "Your creators" else "No $noun saved from these yet") } }
            items(rest, key = { it.url.ifBlank { it.name } }) { c -> Box(Modifier.animateItem()) {
                CreatorRow(c.copy(count = 0), noun, avatars[c.url], loading == c.url) { open(c) }
            } }
        }
    }

    browse?.let { b ->
        PickerDialog(b.scan, initialSkip = b.scan.entries.map { it.id }.toSet(), editing = false,
            downloaded = b.creator.videoIds, onDismiss = { browse = null }, tickNew = false,
            loader = { start, count -> withContext(Dispatchers.IO) { Engine.scanPage(b.url, start, count) } }) { skip, scan ->
            DownloadManager.add(b.url, settings.copy(scope = Scope.CHANNEL), title = b.creator.name, scan = scan, skip = skip)
            browse = null
        }
    }
    error?.let { msg ->
        AlertDialog(onDismissRequest = { error = null }, confirmButton = { TextButton({ error = null }) { Text("OK") } },
            text = { Text(msg) })
    }
}

private fun ago(ms: Long): String {
    val days = ((System.currentTimeMillis() - ms) / 86_400_000L).toInt()
    return when {
        days <= 0 -> "today"
        days == 1 -> "yesterday"
        days < 30 -> "$days days ago"
        days < 365 -> "${days / 30} months ago"
        else -> "${days / 365} years ago"
    }
}

/** Glass card over a blurred frame of their latest download, like the reference cards. */
@Composable
private fun CreatorCard(c: Creator, noun: String, avatar: String?, loading: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(26.dp)
    Box(Modifier.fillMaxWidth().height(150.dp).clip(shape).border(1.dp, Glass.border, shape).clickable(enabled = !loading, onClick = onClick)) {
        Box(Modifier.fillMaxSize().background(accentBrush(LocalAccent.current.map { it.copy(alpha = 0.5f) })))
        if (c.lastThumb.isNotBlank()) AsyncImage(c.lastThumb, null, Modifier.fillMaxSize().blur(18.dp), contentScale = ContentScale.Crop)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0x33000000), Color(0xCC0D0A16)))))
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(c.name, 48.dp, avatar)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(c.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Last download ${ago(c.lastAt)}", color = Color.White.copy(alpha = 0.75f), fontSize = 12.sp)
                }
                Box(Modifier.size(40.dp).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
                    if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                    else Icon(Icons.AutoMirrored.Rounded.ArrowForward, "Browse", tint = Color.White)
                }
            }
            Spacer(Modifier.weight(1f))
            Row(verticalAlignment = Alignment.Bottom) {
                Text("${c.count}", color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.ExtraBold)
                Spacer(Modifier.width(6.dp))
                Text(if (c.count == 1) noun.removeSuffix("s").let { if (it == "Short") "Short" else it } else noun, color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp,
                    modifier = Modifier.padding(bottom = 7.dp))
                Spacer(Modifier.weight(1f))
                Text(Engine.humanSize(c.size), color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp, modifier = Modifier.padding(bottom = 7.dp))
            }
        }
    }
}

@Composable
private fun CreatorRow(c: Creator, noun: String, avatar: String?, loading: Boolean, onClick: () -> Unit) {
    GlassCard(onClick = onClick, padding = PaddingValues(14.dp), shape = RoundedCornerShape(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(c.name, 38.dp, avatar)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(c.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (c.count == 0) "Last download ${ago(c.lastAt)}" else "${c.count} ${if (c.count == 1) noun.removeSuffix("s") else noun} · ${ago(c.lastAt)}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            else Icon(Icons.AutoMirrored.Rounded.ArrowForward, "Browse", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
