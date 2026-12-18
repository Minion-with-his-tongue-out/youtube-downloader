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

/** Play [items] in the in-app player, starting at [start]. */
fun playFiles(ctx: Context, items: List<LibItem>, start: LibItem, records: Map<String, DownloadRecord>) {
    val list = items.filter { it.playable }
    PlayerActivity.open(ctx, list.map { it.uri.toString() },
        list.map { records[it.uri.toString()]?.title ?: it.name.substringBeforeLast('.') },
        list.map { it.mime }, list.indexOf(start).coerceAtLeast(0))
}

@Composable
fun LibraryScreen(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val minimal = LocalMinimal.current
    var items by remember { mutableStateOf<List<LibItem>>(emptyList()) }
    var refresh by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(Kind.ALL) }
    var confirmDelete by remember { mutableStateOf<LibItem?>(null) }
    val jobs by DownloadManager.jobs.collectAsStateWithLifecycle()
    val history by History.records.collectAsStateWithLifecycle()
    val records = remember(history) { history.associateBy { it.uri } }
    val savedCount = jobs.sumOf { it.saved }

    LaunchedEffect(refresh, savedCount) { items = withContext(Dispatchers.IO) { queryLibrary(ctx) } }
    LifecycleResumeEffect(Unit) { refresh++; onPauseOrDispose { } }

    val shown = items.filter {
        (kind == Kind.ALL || (kind == Kind.AUDIO) == it.audio) &&
            (query.isBlank() || it.name.contains(query, true) || it.folder.contains(query, true) ||
                records[it.uri.toString()]?.channel?.contains(query, true) == true)
    }

    LazyColumn(modifier.fillMaxWidth(), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 140.dp),
        verticalArrangement = Arrangement.spacedBy(if (minimal) 8.dp else 12.dp)) {
        item {
            ScreenHeader("Library", "${items.size} files · ${Engine.humanSize(items.sumOf { it.size })}")
        }
        item { SearchField(query, "Search titles or channels") { query = it } }
        item { Segmented(Kind.values().toList(), kind, { it.label }) { kind = it } }
        if (shown.isEmpty()) item {
            EmptyState(Icons.Rounded.VideoLibrary, if (items.isEmpty()) "Nothing here yet" else "No matches",
                if (items.isEmpty()) "Videos and MP3s you download show up here, ready to play." else "Try another word.")
        }
        items(shown, key = { it.uri.toString() }) { f ->
            val rec = records[f.uri.toString()]
            LibraryRow(f, rec, minimal,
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
private fun LibraryRow(f: LibItem, rec: DownloadRecord?, minimal: Boolean, onPlay: () -> Unit, onShare: () -> Unit,
                       onOpenWith: () -> Unit, onDelete: () -> Unit) {
    val title = rec?.title ?: f.name.substringBeforeLast('.')
    val meta = listOfNotNull(
        rec?.channel?.takeIf { it.isNotBlank() } ?: f.folder.takeIf { it.isNotBlank() },
        Engine.humanSize(f.size),
        DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(f.date)),
    ).joinToString(" · ")
    GlassCard(onClick = onPlay, padding = PaddingValues(if (minimal) 12.dp else 10.dp), shape = RoundedCornerShape(22.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!minimal) {
                Thumb(rec?.thumb, Modifier.width(124.dp).aspectRatio(16f / 9f), audio = f.audio) {
                    Box(Modifier.align(Alignment.Center).size(30.dp).clip(CircleShape).background(Color(0x66000000)),
                        contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.PlayArrow, null, tint = Color.White, modifier = Modifier.size(20.dp))
                    }
                    Badge(Engine.humanDuration(rec?.duration))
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
