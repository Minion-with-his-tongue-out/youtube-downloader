package com.personal.ytdownloader.ui

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personal.ytdownloader.DownloadManager
import com.personal.ytdownloader.Engine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

data class LibItem(val uri: Uri, val name: String, val folder: String, val size: Long, val date: Long, val mime: String)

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

@Composable
fun LibraryScreen(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var items by remember { mutableStateOf<List<LibItem>>(emptyList()) }
    var refresh by remember { mutableStateOf(0) }
    var query by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf<LibItem?>(null) }
    val jobs by DownloadManager.jobs.collectAsStateWithLifecycle()
    val savedCount = jobs.sumOf { it.saved }

    LaunchedEffect(refresh, savedCount) { items = withContext(Dispatchers.IO) { queryLibrary(ctx) } }
    LifecycleResumeEffect(Unit) { refresh++; onPauseOrDispose { } }

    val shown = if (query.isBlank()) items else items.filter { it.name.contains(query, true) || it.folder.contains(query, true) }

    LazyColumn(modifier.fillMaxWidth(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Column {
                Text("Library", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("${items.size} files · ${Engine.humanSize(items.sumOf { it.size })} · Download/${Engine.FOLDER}",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item {
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text("Search") }, singleLine = true)
        }
        if (shown.isEmpty()) item {
            Text(if (items.isEmpty()) "Nothing downloaded yet." else "No matches.", color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(24.dp))
        }
        items(shown, key = { it.uri.toString() }) { f ->
            Section(null, Modifier.clickable { open(ctx, f) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (f.mime.startsWith("audio")) Icons.Rounded.AudioFile else Icons.Rounded.VideoFile, null,
                        tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
                    Spacer(Modifier.size(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(f.name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                        Text(listOf(Engine.humanSize(f.size), DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(f.date)),
                            f.folder).filter { it.isNotBlank() }.joinToString(" · "),
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "More") }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem(text = { Text("Open") }, onClick = { menu = false; open(ctx, f) })
                            DropdownMenuItem(text = { Text("Share") }, onClick = {
                                menu = false
                                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(f.mime)
                                    .putExtra(Intent.EXTRA_STREAM, f.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
                            })
                            DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; confirmDelete = f })
                        }
                    }
                }
            }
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

private fun open(ctx: Context, f: LibItem) {
    runCatching {
        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(f.uri, f.mime.ifEmpty { "video/*" })
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
