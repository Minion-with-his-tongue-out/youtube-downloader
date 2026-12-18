package com.personal.ytdownloader.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage

val CardShape = RoundedCornerShape(26.dp)

/** A rounded "glass" card: faint fill + hairline border, like the reference designs. */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    shape: Shape = CardShape,
    padding: PaddingValues = PaddingValues(18.dp),
    strong: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier.fillMaxWidth().clip(shape)
            .background(if (strong) Glass.fillStrong else Glass.fill)
            .border(1.dp, Glass.border, shape)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(padding),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@Composable
fun Section(title: String?, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null,
            content: @Composable ColumnScope.() -> Unit) {
    GlassCard(modifier) {
        if (title != null || action != null) Row(verticalAlignment = Alignment.CenterVertically) {
            if (title != null) Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            action?.invoke()
        }
        content()
    }
}

/** Big bold page title with an optional line under it and something on the right. */
@Composable
fun ScreenHeader(title: String, subtitle: String? = null, trailing: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineLarge)
            if (subtitle != null) Text(subtitle, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing?.invoke()
    }
}

/** Round glass icon button (header actions). */
@Composable
fun RoundIcon(icon: ImageVector, description: String, modifier: Modifier = Modifier, active: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier.size(44.dp).clip(CircleShape)
            .background(if (active) accentFill() else Brush.linearGradient(listOf(Glass.fillStrong, Glass.fillStrong)))
            .border(1.dp, Glass.border, CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, description, Modifier.size(22.dp), tint = if (active) Color.White else MaterialTheme.colorScheme.onSurface) }
}

/** Pill button filled with the accent gradient (plain colour in minimalist mode). */
@Composable
fun GradientButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    icon: ImageVector? = null, loading: Boolean = false, height: Dp = 56.dp,
) {
    val brush = if (LocalMinimal.current) Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primary))
    else accentFill()
    Row(
        modifier.height(height).clip(RoundedCornerShape(50)).background(brush)
            .alpha(if (enabled) 1f else 0.55f)
            .clickable(enabled = enabled && !loading, onClick = onClick).padding(horizontal = 22.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        if (loading) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
            Spacer(Modifier.size(10.dp))
        } else if (icon != null) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(20.dp))
            Spacer(Modifier.size(8.dp))
        }
        Text(text, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Small glass pill button. */
@Composable
fun PillButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true) {
    Row(
        modifier.height(40.dp).clip(RoundedCornerShape(50)).background(Glass.fillStrong)
            .border(1.dp, Glass.border, RoundedCornerShape(50)).alpha(if (enabled) 1f else 0.5f)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) { Icon(icon, null, Modifier.size(18.dp)); Spacer(Modifier.size(6.dp)) }
        Text(text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** Pill-shaped segmented choice; the chosen one is filled with the accent gradient. */
@Composable
fun <T> Segmented(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    val minimal = LocalMinimal.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(50)).background(Glass.fillStrong)
            .border(1.dp, Glass.border, RoundedCornerShape(50)).padding(4.dp),
    ) {
        options.forEach { o ->
            val on = o == selected
            Box(
                Modifier.weight(1f).height(42.dp).clip(RoundedCornerShape(50))
                    .background(
                        if (!on) Brush.linearGradient(listOf(Color.Transparent, Color.Transparent))
                        else if (minimal) Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primary))
                        else accentFill()
                    )
                    .clickable { onSelect(o) },
                contentAlignment = Alignment.Center,
            ) {
                Text(label(o), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp,
                    fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                    color = if (on) Color.White else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun ToggleRow(title: String, subtitle: String? = null, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange, colors = SwitchDefaults.colors(
            checkedTrackColor = MaterialTheme.colorScheme.primary, uncheckedTrackColor = Glass.fillStrong,
            uncheckedBorderColor = Glass.border))
    }
}

@Composable
fun Chip(text: String, modifier: Modifier = Modifier) {
    Text(
        text, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSecondaryContainer, maxLines = 1,
        modifier = modifier.clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

@Composable
fun Label(text: String) = Text(text.uppercase(), style = MaterialTheme.typography.labelMedium, letterSpacing = 1.2.sp,
    color = MaterialTheme.colorScheme.onSurfaceVariant)

/** Text painted with the accent gradient (for the big numbers). */
@Composable
fun GradientText(text: String, style: TextStyle, modifier: Modifier = Modifier) {
    if (LocalMinimal.current) Text(text, style = style, modifier = modifier)
    else Text(text, modifier = modifier, style = style.copy(brush = Brush.linearGradient(
        listOf(Color.White, LocalAccent.current[1], LocalAccent.current[2]).let { if (LocalDark.current) it else LocalAccent.current })))
}

/** A video thumbnail (or a plain icon tile in minimalist mode / when there is none). */
@Composable
fun Thumb(url: String?, modifier: Modifier, audio: Boolean = false, shape: Shape = RoundedCornerShape(14.dp),
          overlay: @Composable BoxScope.() -> Unit = {}) {
    val minimal = LocalMinimal.current
    Box(modifier.clip(shape).background(
        if (minimal) Brush.linearGradient(listOf(Glass.fillStrong, Glass.fillStrong))
        else Brush.linearGradient(LocalAccent.current.map { it.copy(alpha = 0.35f) })),
        contentAlignment = Alignment.Center) {
        Icon(if (audio) Icons.Rounded.AudioFile else Icons.Rounded.Movie, null,
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
        if (!minimal && !url.isNullOrBlank()) {
            AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        overlay()
    }
}

/** Little dark label on a thumbnail corner (duration, LIVE, ...). */
@Composable
fun BoxScope.Badge(text: String, alignment: Alignment = Alignment.BottomEnd) {
    if (text.isNotEmpty()) Text(text, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.align(alignment).padding(5.dp).clip(RoundedCornerShape(6.dp))
            .background(Color(0xB3000000)).padding(horizontal = 5.dp, vertical = 1.dp))
}

/** Round avatar with the creator's initial on the accent gradient. */
@Composable
fun Avatar(name: String, size: Dp = 44.dp, image: String? = null) {
    Box(Modifier.size(size).clip(CircleShape).background(
        if (LocalMinimal.current) Brush.linearGradient(listOf(Glass.fillStrong, Glass.fillStrong)) else accentFill()),
        contentAlignment = Alignment.Center) {
        Text(name.trim().firstOrNull()?.uppercase() ?: "?", color = if (LocalMinimal.current) MaterialTheme.colorScheme.onSurface else Color.White,
            fontWeight = FontWeight.Bold, fontSize = (size.value * 0.42f).sp)
        if (!LocalMinimal.current && !image.isNullOrBlank()) AsyncImage(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

@Composable
fun EmptyState(icon: ImageVector, title: String, text: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 48.dp, horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(72.dp).clip(CircleShape).background(Glass.fillStrong), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(34.dp), tint = MaterialTheme.colorScheme.primary)
        }
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(text, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}
