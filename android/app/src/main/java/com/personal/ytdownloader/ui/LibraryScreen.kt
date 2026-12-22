package com.personal.ytdownloader.ui

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personal.ytdownloader.DownloadManager
import com.personal.ytdownloader.DownloadRecord
import com.personal.ytdownloader.Engine
import com.personal.ytdownloader.History
import com.personal.ytdownloader.PlayerActivity
import com.personal.ytdownloader.WatchState
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Person
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

data class LibItem(val uri: Uri, val name: String, val folder: String, val size: Long, val date: Long, val mime: String) {
    val audio get() = mime.startsWith("audio")
    val playable get() = mime.startsWith("audio") || mime.startsWith("video")
}

/** Files this app saved into Download/YouTube Downloader (queried through MediaStore). */
fun queryLibrary(ctx: Context): List<LibItem> {
    val out = mutableListOf<LibItem>()
    val proj = arrayOf(
        MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.RELATIVE_PATH,
        MediaStore.Downloads.SIZE, MediaStore.Downloads.DATE_ADDED, MediaStore.Downloads.MIME_TYPE,
    )
    ctx.contentResolver.query(
        MediaStore.Downloads.EXTERNAL_CONTENT_URI, proj,
        "${MediaStore.Downloads.RELATIVE_PATH} LIKE ? AND ${MediaStore.Downloads.IS_PENDING} = 0",
        arrayOf(Engine.RELATIVE_ROOT + "%"), "${MediaStore.Downloads.DATE_ADDED} DESC",
    )?.use { c ->
        while (c.moveToNext()) {
            val id = c.getLong(0)
            out += LibItem(
                uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id),
                name = c.getString(1) ?: "",
                folder = (c.getString(2) ?: "").removePrefix(Engine.RELATIVE_ROOT).trimEnd('/'),
                size = c.getLong(3), date = c.getLong(4) * 1000, mime = c.getString(5) ?: "",
            )
        }
    }
    return out
}

private enum class Kind(val label: String) { ALL("All"), VIDEO("Videos"), AUDIO("Music") }
private enum class Sort(val label: String) {
    NEWEST("Newest"), OLDEST("Oldest"), TITLE("Title A to Z"), CREATOR("Creator A to Z"),
    LONGEST("Longest"), SHORTEST("Shortest"), LARGEST("Largest"), SMALLEST("Smallest"),
}
private enum class Watched(val label: String) { ANY("Any"), NEW("Not played yet"), STARTED("Half watched"), DONE("Finished") }

/** Play [items] in the in-app player, starting at [start]. */
fun playFiles(ctx: Context, items: List<LibItem>, start: LibItem, records: Map<String, DownloadRecord>) {
    val list = items.filter { it.playable }
    PlayerActivity.open(ctx, list.map { it.uri.toString() },
        list.map { records[it.uri.toString()]?.title ?: it.name.substringBeforeLast('.') },
        list.map { it.mime }, list.indexOf(start).coerceAtLeast(0),
        thumbs = list.map { records[it.uri.toString()]?.thumb.orEmpty() },
        artists = list.map { records[it.uri.toString()]?.channel.orEmpty() })
}

@Composable
fun LibraryScreen(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val minimal = LocalMinimal.current
    var items by remember { mutableStateOf<List<LibItem>>(emptyList()) }
    var refresh by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(Kind.ALL) }
    var sort by remember { mutableStateOf(Sort.NEWEST) }
    var creator by remember { mutableStateOf("All") }
    var watched by remember { mutableStateOf(Watched.ANY) }
    var finished by remember { mutableStateOf(emptySet<String>()) }
    var confirmDelete by remember { mutableStateOf<LibItem?>(null) }
    val jobs by DownloadManager.jobs.collectAsStateWithLifecycle()
    val history by History.records.collectAsStateWithLifecycle()
    val records = remember(history) { history.associateBy { it.uri } }
    val savedCount = jobs.sumOf { it.saved }

    LaunchedEffect(refresh, savedCount) { items = withContext(Dispatchers.IO) { queryLibrary(ctx) } }
    LifecycleResumeEffect(Unit) { refresh++; finished = WatchState.finished(ctx); onPauseOrDispose { } }

    fun creatorOf(f: LibItem) = records[f.uri.toString()]?.channel?.takeIf { it.isNotBlank() } ?: f.folder.ifBlank { "Unknown" }
    val creators = remember(items, records) { listOf("All") + items.map { creatorOf(it) }.distinct().sortedBy { it.lowercase() } }
    fun state(f: LibItem): Watched {
        val u = f.uri.toString()
        return when { u in finished -> Watched.DONE; WatchState.position(ctx, u) > 0 -> Watched.STARTED; else -> Watched.NEW }
    }

    val shown = items.filter {
        (kind == Kind.ALL || (kind == Kind.AUDIO) == it.audio) &&
            (creator == "All" || creatorOf(it) == creator) &&
            (watched == Watched.ANY || state(it) == watched) &&
            (query.isBlank() || it.name.contains(query, true) || it.folder.contains(query, true) ||
                records[it.uri.toString()]?.let { r -> r.title.contains(query, true) || r.channel.contains(query, true) } == true)
    }.let { list ->
        fun dur(f: LibItem) = records[f.uri.toString()]?.duration ?: -1.0
        fun title(f: LibItem) = (records[f.uri.toString()]?.title ?: f.name).lowercase()
        when (sort) {
            Sort.NEWEST -> list
            Sort.OLDEST -> list.reversed()
            Sort.TITLE -> list.sortedBy { title(it) }
            Sort.CREATOR -> list.sortedWith(compareBy({ creatorOf(it).lowercase() }, { -it.date }))
            Sort.LONGEST -> list.sortedByDescending { dur(it) }
            Sort.SHORTEST -> list.sortedBy { dur(it).takeIf { d -> d >= 0 } ?: Double.MAX_VALUE }
            Sort.LARGEST -> list.sortedByDescending { it.size }
            Sort.SMALLEST -> list.sortedBy { it.size }
        }
    }

    LazyColumn(modifier.fillMaxWidth(), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 140.dp),
        verticalArrangement = Arrangement.spacedBy(if (minimal) 8.dp else 12.dp)) {
        item {
            ScreenHeader("Library", "${items.size} files · ${Engine.humanSize(items.sumOf { it.size })}")
        }
        item { SearchField(query, "Search titles or channels") { query = it } }
        item { Segmented(Kind.values().toList(), kind, { it.label }) { kind = it } }
        if (items.isNotEmpty()) item {
            FilterRow {
                MenuChip("", Sort.values().toList(), sort, { it.label }, Icons.AutoMirrored.Rounded.Sort) { sort = it }
                if (creators.size > 2) MenuChip("Creator", creators, creator, { it }, Icons.Rounded.Person) { creator = it }
                MenuChip("Played", Watched.values().toList(), watched, { it.label }) { watched = it }
                if (sort != Sort.NEWEST || creator != "All" || watched != Watched.ANY || query.isNotBlank())
                    FilterChip("Clear", false) { sort = Sort.NEWEST; creator = "All"; watched = Watched.ANY; query = "" }
            }
        }
        if (items.isNotEmpty() && shown.size != items.size) item(key = "count") {
            Text("${shown.size} of ${items.size} files", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (shown.isEmpty()) item(key = "empty") {
            Box(Modifier.animateItem()) { EmptyState(Icons.Rounded.VideoLibrary, if (items.isEmpty()) "Nothing here yet" else "No matches",
                if (items.isEmpty()) "Videos and MP3s you download show up here, ready to play." else "Try another word.") }
        }
        items(shown, key = { it.uri.toString() }) { f ->
            val rec = records[f.uri.toString()]
            val u = f.uri.toString()
            val progress = rec?.duration?.takeIf { it > 0 }?.let { d -> (WatchState.position(ctx, u) / 1000.0 / d).toFloat().coerceIn(0f, 1f) }
                ?.takeIf { it > 0f } ?: if (u in finished) 1f else 0f
            LibraryRow(f, rec, minimal, progress, Modifier.animateItem(),
                onPlay = { if (f.playable) playFiles(ctx, shown, f, records) else openWith(ctx, f) },
                onShare = {
                    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(f.mime)
                        .putExtra(Intent.EXTRA_STREAM, f.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
                },
                onOpenWith = { openWith(ctx, f) },
                onDelete = { confirmDelete = f })
        }
    }

    confirmDelete?.let { f ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete this file?") },
            text = { Text(f.name + "\n\nOn Samsung phones it goes to the Recycle bin in My Files if that is turned on.") },
            confirmButton = {
                TextButton(onClick = {
                    runCatching { ctx.contentResolver.delete(f.uri, null, null) }
                    confirmDelete = null; refresh++
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun LibraryRow(f: LibItem, rec: DownloadRecord?, minimal: Boolean, progress: Float, modifier: Modifier, onPlay: () -> Unit, onShare: () -> Unit,
                       onOpenWith: () -> Unit, onDelete: () -> Unit) {
    val title = rec?.title ?: f.name.substringBeforeLast('.')
    val meta = listOfNotNull(
        rec?.channel?.takeIf { it.isNotBlank() } ?: f.folder.takeIf { it.isNotBlank() },
        Engine.humanSize(f.size),
        DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(f.date)),
    ).joinToString(" · ")
    GlassCard(modifier, onClick = onPlay, padding = PaddingValues(if (minimal) 12.dp else 10.dp), shape = RoundedCornerShape(22.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!minimal) {
                Thumb(rec?.thumb, Modifier.width(124.dp).aspectRatio(16f / 9f), audio = f.audio) {
                    Box(Modifier.align(Alignment.Center).size(30.dp).clip(CircleShape).background(Color(0x66000000)),
                        contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.PlayArrow, null, tint = Color.White, modifier = Modifier.size(20.dp))
                    }
                    Badge(Engine.humanDuration(rec?.duration))
                    // How much has been watched, like YouTube's red line
                    if (progress > 0f) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(progress).height(3.dp)
                        .background(MaterialTheme.colorScheme.primary))
                }
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(2.dp))
                Text(meta, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            var menu by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "More") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(text = { Text("Play") }, onClick = { menu = false; onPlay() })
                    DropdownMenuItem(text = { Text("Open with another app") }, onClick = { menu = false; onOpenWith() })
                    DropdownMenuItem(text = { Text("Share") }, onClick = { menu = false; onShare() })
                    DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}

/** Rounded glass search box. */
@Composable
fun SearchField(value: String, hint: String, onChange: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(50.dp).clip(RoundedCornerShape(50)).background(Glass.fill)
            .border(1.dp, Glass.border, RoundedCornerShape(50)).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text(hint, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 15.sp)
            BasicTextField(value, onChange, singleLine = true, modifier = Modifier.fillMaxWidth(),
                textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary))
        }
    }
}

private fun openWith(ctx: Context, f: LibItem) {
    runCatching {
        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(f.uri, f.mime.ifEmpty { "video/*" })
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
