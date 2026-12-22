package com.personal.ytdownloader.ui

import androidx.compose.animation.core.tween
import androidx.compose.animation.animateColorAsState
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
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
/** Minimalist mode: plain cards, no thumbnails, no charts or glows */
val LocalMinimal = compositionLocalOf { false }
val LocalDark = compositionLocalOf { true }

fun accentBrush(c: List<Color>) = Brush.linearGradient(c)

/** The accent gradient, or a plain accent colour in minimalist mode. */
@Composable
fun accentFill(): Brush = if (LocalMinimal.current) Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primary))
    else accentBrush(LocalAccent.current)

/** Glass card colours: a faint white (dark mode) or white card with a hairline border (light mode). */
object Glass {
    val fill @Composable get() = if (LocalDark.current) Color.White.copy(alpha = 0.06f) else Color.White
    val fillStrong @Composable get() = if (LocalDark.current) Color.White.copy(alpha = 0.10f) else Color(0xFFF1EDF8)
    val border @Composable get() = if (LocalDark.current) Color.White.copy(alpha = 0.09f) else Color.Black.copy(alpha = 0.06f)
}

private val Display = TextStyle(fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.8).sp)

private val AppType = Typography().let { t ->
    t.copy(
        displaySmall = t.displaySmall.merge(Display).copy(fontSize = 40.sp),
        headlineLarge = t.headlineLarge.merge(Display).copy(fontSize = 34.sp),
        headlineMedium = t.headlineMedium.merge(Display).copy(fontSize = 28.sp),
        headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.Bold),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.Bold),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    )
}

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
        if (dark) dynamicDarkColorScheme(ctx).copy(background = Color(0xFF0D0B12), surface = Color(0xFF0D0B12))
        else dynamicLightColorScheme(ctx)
    } else {
        val a = ACCENTS[settings.accent] ?: ACCENTS.getValue("violet")
        if (dark) darkColorScheme(
            primary = lerp(a[0], Color.White, 0.2f), onPrimary = Color.White,
            primaryContainer = lerp(a[0], Color(0xFF14101F), 0.55f), onPrimaryContainer = Color.White,
            secondary = lerp(a[2], Color.White, 0.25f),
            secondaryContainer = lerp(a[1], Color(0xFF14101F), 0.62f), onSecondaryContainer = Color.White,
            tertiary = lerp(a[1], Color.White, 0.2f),
            background = Color(0xFF0D0A16), surface = Color(0xFF0D0A16), onSurface = Color(0xFFF4F1FA),
            onSurfaceVariant = Color(0xFFA9A2BC), outline = Color(0xFF4A4360), outlineVariant = Color(0xFF2C2640),
            surfaceContainer = Color(0xFF1A1526), surfaceContainerHigh = Color(0xFF231D33),
            surfaceContainerHighest = Color(0xFF2B2440),
            surfaceContainerLow = Color(0xFF15111F), surfaceVariant = Color(0xFF231D33),
        ) else lightColorScheme(
            primary = lerp(a[0], Color.Black, 0.1f), onPrimary = Color.White,
            primaryContainer = lerp(a[0], Color.White, 0.8f), onPrimaryContainer = lerp(a[0], Color.Black, 0.6f),
            secondary = lerp(a[2], Color.Black, 0.1f),
            secondaryContainer = lerp(a[1], Color.White, 0.82f), onSecondaryContainer = lerp(a[1], Color.Black, 0.6f),
            tertiary = lerp(a[1], Color.Black, 0.1f),
            background = Color(0xFFF5F2FB), surface = Color(0xFFF5F2FB),
            surfaceContainer = Color(0xFFFFFFFF), surfaceContainerHigh = Color(0xFFF1EDF8),
            surfaceContainerHighest = Color(0xFFE9E3F4), surfaceContainerLow = Color(0xFFFFFFFF),
        )
    }
    val accent = if (dynamic) listOf(scheme.primary, scheme.tertiary, scheme.secondary)
    else ACCENTS[settings.accent] ?: ACCENTS.getValue("violet")
    // Picking another accent or theme fades the colours over
    @Composable fun fade(c: Color) = animateColorAsState(c, tween(350), label = "theme").value
    val shownAccent = accent.map { fade(it) }
    val shownScheme = scheme.copy(primary = fade(scheme.primary), background = fade(scheme.background),
        onSurface = fade(scheme.onSurface), onSurfaceVariant = fade(scheme.onSurfaceVariant))
    // Light status-bar icons on the dark theme and dark ones on the light theme
    val view = androidx.compose.ui.platform.LocalView.current
    if (!view.isInEditMode) androidx.compose.runtime.SideEffect {
        (view.context as? android.app.Activity)?.window?.let { w ->
            androidx.core.view.WindowCompat.getInsetsController(w, view).apply {
                isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark
            }
        }
    }
    CompositionLocalProvider(LocalAccent provides shownAccent, LocalMinimal provides settings.minimal, LocalDark provides dark) {
        MaterialTheme(colorScheme = shownScheme, typography = AppType, content = content)
    }
}

/** The page background: deep colour with two soft glows of the accent (left out in minimalist mode). */
@Composable
fun AppBackground(content: @Composable () -> Unit) {
    val bg = MaterialTheme.colorScheme.background
    val a = LocalAccent.current
    val minimal = LocalMinimal.current
    val strength = if (LocalDark.current) 0.32f else 0.16f
    Box(
        Modifier.fillMaxSize().background(bg).drawBehind {
            if (minimal) return@drawBehind
            drawCircle(
                Brush.radialGradient(listOf(a[0].copy(alpha = strength), Color.Transparent),
                    center = Offset(size.width * 0.1f, size.height * 0.04f), radius = size.width * 0.95f),
                radius = size.width * 0.95f, center = Offset(size.width * 0.1f, size.height * 0.04f),
            )
            drawCircle(
                Brush.radialGradient(listOf(a[2].copy(alpha = strength * 0.7f), Color.Transparent),
                    center = Offset(size.width * 1.0f, size.height * 0.62f), radius = size.width * 0.85f),
                radius = size.width * 0.85f, center = Offset(size.width * 1.0f, size.height * 0.62f),
            )
        },
    ) {
        CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides MaterialTheme.colorScheme.onSurface) { content() }
    }
}
