package com.personal.ytdownloader.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personal.ytdownloader.BuildConfig
import com.personal.ytdownloader.Engine
import com.personal.ytdownloader.Updater

/** "Version 1.x is available [Update now]" card, shown on the Download screen when there is one. */
@Composable
fun AppUpdateBanner() {
    val rel by Updater.available.collectAsStateWithLifecycle()
    val r = rel ?: return
    Section("App update available") {
        Text("Version ${r.name} is ready (you have ${BuildConfig.VERSION_NAME}).", fontSize = 14.sp)
        AppUpdateControls()
    }
}

/** The app-update part of Settings: check button, status, install button. */
@Composable
fun AppUpdateControls(showCheck: Boolean = false) {
    val ctx = LocalContext.current
    val rel by Updater.available.collectAsStateWithLifecycle()
    val status by Updater.status.collectAsStateWithLifecycle()
    val busy by Updater.busy.collectAsStateWithLifecycle()
    if (!Updater.enabled) {
        Text("App updates: built on this PC, so copy new APKs over by hand.", fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        rel?.let { r ->
            Button(enabled = !busy, onClick = {
                if (Updater.canInstall(ctx)) Updater.install(ctx) else Updater.openInstallPermission(ctx)
            }) {
                Text(if (Updater.canInstall(ctx)) "Update now" + (if (r.size > 0) " (${Engine.humanSize(r.size)})" else "")
                     else "Allow updates")
            }
        }
        if (showCheck) OutlinedButton(enabled = !busy, onClick = { Updater.check(ctx) }) { Text("Check for app update") }
    }
    if (rel != null && !Updater.canInstall(ctx)) {
        Text("Android asks once: turn on \"Allow from this source\" for YT Downloader, come back and tap Update now.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (status.isNotEmpty()) Text(status, fontSize = 13.sp)
}
