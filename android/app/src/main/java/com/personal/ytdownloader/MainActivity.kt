package com.personal.ytdownloader

import android.Manifest
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personal.ytdownloader.ui.AppTheme
import com.personal.ytdownloader.ui.DownloadScreen
import com.personal.ytdownloader.ui.LibraryScreen
import com.personal.ytdownloader.ui.SettingsScreen

class MainActivity : ComponentActivity() {
    /** A link shared from the YouTube app, waiting to be put in the link box */
    private val sharedUrl = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        handleShare(intent)
        Updater.checkOnStart(this)
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != 0) {
            registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
                .launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            val settings by SettingsStore.state.collectAsStateWithLifecycle()
            var tab by rememberSaveable { mutableIntStateOf(0) }
            if (sharedUrl.value != null && tab != 0) tab = 0
            AppTheme(settings) {
                Scaffold(bottomBar = {
                    NavigationBar {
                        listOf("Download" to Icons.Rounded.Download, "Library" to Icons.Rounded.VideoLibrary,
                            "Settings" to Icons.Rounded.Settings).forEachIndexed { i, (label, icon) ->
                            NavigationBarItem(selected = tab == i, onClick = { tab = i },
                                icon = { Icon(icon, null) }, label = { Text(label) })
                        }
                    }
                }) { pad ->
                    val m = Modifier.padding(pad)
                    when (tab) {
                        0 -> DownloadScreen(settings, sharedUrl.value, onSharedUsed = { sharedUrl.value = null }, modifier = m)
                        1 -> LibraryScreen(modifier = m)
                        else -> SettingsScreen(settings, modifier = m)
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    private fun handleShare(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND) {
            Engine.extractUrl(intent.getStringExtra(Intent.EXTRA_TEXT))?.let { sharedUrl.value = it }
        }
    }
}
