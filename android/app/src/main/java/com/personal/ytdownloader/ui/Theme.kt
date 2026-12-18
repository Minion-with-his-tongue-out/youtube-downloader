package com.personal.ytdownloader.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import com.personal.ytdownloader.Settings
import com.personal.ytdownloader.ThemeMode

/** Same accent sets as the desktop app (three colours each, used as a gradient). */
val ACCENTS: Map<String, List<Color>> = linkedMapOf(
    "violet" to listOf(Color(0xFF8B5CF6), Color(0xFFD946EF), Color(0xFFEC4899)),
    "ocean" to listOf(Color(0xFF3B82F6), Color(0xFF06B6D4), Color(0xFF14B8A6)),
    "emerald" to listOf(Color(0xFF10B981), Color(0xFF22C55E), Color(0xFF84CC16)),
    "sunset" to listOf(Color(0xFFF97316), Color(0xFFEF4444), Color(0xFFE11D48)),
    "rose" to listOf(Color(0xFFF43F5E), Color(0xFFEC4899), Color(0xFFF472B6)),
    "slate" to listOf(Color(0xFF64748B), Color(0xFF475569), Color(0xFF334155)),
)
const val DYNAMIC = "dynamic" // Samsung One UI / Material You wallpaper colours

val LocalAccent = compositionLocalOf { ACCENTS.getValue("violet") }

fun accentBrush(c: List<Color>) = Brush.linearGradient(c)

@Composable
fun AppTheme(settings: Settings, content: @Composable () -> Unit) {
    val dark = when (settings.theme) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val ctx = LocalContext.current
    val dynamic = settings.accent == DYNAMIC && Build.VERSION.SDK_INT >= 31
    val scheme = if (dynamic) {
        if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
    } else {
        val a = ACCENTS[settings.accent] ?: ACCENTS.getValue("violet")
        if (dark) darkColorScheme(
            primary = lerp(a[0], Color.White, 0.25f), onPrimary = Color.White,
            primaryContainer = lerp(a[0], Color(0xFF14101F), 0.55f), onPrimaryContainer = Color.White,
            secondary = lerp(a[2], Color.White, 0.25f),
            secondaryContainer = lerp(a[1], Color(0xFF14101F), 0.65f), onSecondaryContainer = Color.White,
            background = Color(0xFF0E0B17), surface = Color(0xFF0E0B17),
            surfaceContainer = Color(0xFF1A1526), surfaceContainerHigh = Color(0xFF221C31),
            surfaceContainerLow = Color(0xFF15111F), surfaceVariant = Color(0xFF221C31),
        ) else lightColorScheme(
            primary = lerp(a[0], Color.Black, 0.1f), onPrimary = Color.White,
            primaryContainer = lerp(a[0], Color.White, 0.8f), onPrimaryContainer = lerp(a[0], Color.Black, 0.6f),
            secondary = lerp(a[2], Color.Black, 0.1f),
            secondaryContainer = lerp(a[1], Color.White, 0.82f), onSecondaryContainer = lerp(a[1], Color.Black, 0.6f),
            background = Color(0xFFF8F6FC), surface = Color(0xFFF8F6FC),
            surfaceContainer = Color(0xFFFFFFFF), surfaceContainerHigh = Color(0xFFF1EDF8),
            surfaceContainerLow = Color(0xFFFFFFFF),
        )
    }
    val accent = if (dynamic) listOf(scheme.primary, scheme.tertiary, scheme.secondary)
    else ACCENTS[settings.accent] ?: ACCENTS.getValue("violet")
    androidx.compose.runtime.CompositionLocalProvider(LocalAccent provides accent) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
