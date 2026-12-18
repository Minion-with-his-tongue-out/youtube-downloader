package com.personal.ytdownloader

import android.Manifest
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personal.ytdownloader.ui.AppBackground
import com.personal.ytdownloader.ui.AppTheme
import com.personal.ytdownloader.ui.CreatorsScreen
import com.personal.ytdownloader.ui.DownloadScreen
import com.personal.ytdownloader.ui.Glass
import com.personal.ytdownloader.ui.InsightsScreen
import com.personal.ytdownloader.ui.LibraryScreen
import com.personal.ytdownloader.ui.LocalAccent
import com.personal.ytdownloader.ui.LocalDark
import com.personal.ytdownloader.ui.SettingsScreen
import com.personal.ytdownloader.ui.accentFill

private data class Tab(val label: String, val icon: ImageVector)

private val TABS = listOf(
    Tab("Download", Icons.Rounded.Download), Tab("Library", Icons.Rounded.VideoLibrary),
    Tab("Creators", Icons.Rounded.People), Tab("Insights", Icons.Rounded.Insights), Tab("Settings", Icons.Rounded.Settings),
)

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
            BackHandler(enabled = tab != 0) { tab = 0 }
            AppTheme(settings) {
                AppBackground {
                    Box(Modifier.fillMaxSize()) {
                        val m = Modifier.fillMaxSize().statusBarsPadding()
                        when (tab) {
                            0 -> DownloadScreen(settings, sharedUrl.value, onSharedUsed = { sharedUrl.value = null }, modifier = m)
                            1 -> LibraryScreen(modifier = m)
                            2 -> CreatorsScreen(settings, modifier = m)
                            3 -> InsightsScreen(modifier = m)
                            else -> SettingsScreen(settings, modifier = m)
                        }
                        FloatingNav(tab, Modifier.align(Alignment.BottomCenter)) { tab = it }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        History.appShown()
    }

    override fun onStop() {
        History.appHidden()
        super.onStop()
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

/** Floating rounded bar: icons only, the chosen tab grows into a gradient pill with its name. */
@Composable
private fun FloatingNav(selected: Int, modifier: Modifier, onSelect: (Int) -> Unit) {
    val shape = RoundedCornerShape(32.dp)
    val bar = if (LocalDark.current) Color(0xF01B1628) else Color(0xF5FFFFFF)
    Row(
        modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp).fillMaxWidth()
            .shadow(18.dp, shape, ambientColor = Color.Black, spotColor = Color.Black)
            .clip(shape).background(bar).border(1.dp, Glass.border, shape).padding(6.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
    ) {
        TABS.forEachIndexed { i, t ->
            val on = i == selected
            val tint by animateColorAsState(if (on) Color.White else MaterialTheme.colorScheme.onSurfaceVariant, label = "tint")
            Row(
                Modifier.height(48.dp).clip(RoundedCornerShape(50))
                    .then(if (on) Modifier.background(accentFill()) else Modifier)
                    .clickable(remember { MutableInteractionSource() }, null) { onSelect(i) }
                    .padding(horizontal = if (on) 16.dp else 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(t.icon, t.label, tint = tint, modifier = Modifier.size(22.dp))
                if (on) {
                    Spacer(Modifier.size(6.dp))
                    Text(t.label, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1)
                }
            }
        }
    }
}
