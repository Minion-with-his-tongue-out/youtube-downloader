package com.personal.ytdownloader.ui

import androidx.compose.ui.draw.rotate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A sideways-scrolling row of filter chips. */
@Composable
fun FilterRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically, content = content)
}

/** Chip that's highlighted when [active]; used for on/off filters. */
@Composable
fun FilterChip(text: String, active: Boolean, icon: ImageVector? = null, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Row(
        Modifier.clip(shape)
            .accentWhen(active, Glass.fillStrong)
            .border(1.dp, if (active) Color.Transparent else Glass.border, shape)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val color by animateColorAsState(if (active) Color.White else MaterialTheme.colorScheme.onSurface, fadeSpec(), label = "chip")
        if (icon != null) { Icon(icon, null, tint = color, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)) }
        Text(text, color = color, fontSize = 13.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
    }
}

/** Chip showing "[label]: [choice]" that opens a menu of [options]. Highlighted when not on the first (default) option. */
@Composable
fun <T> MenuChip(label: String, options: List<T>, selected: T, name: (T) -> String, icon: ImageVector? = null, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val active = selected != options.firstOrNull()
    Box {
        val shape = RoundedCornerShape(50)
        Row(
            Modifier.clip(shape)
                .accentWhen(active, Glass.fillStrong)
                .border(1.dp, if (active) Color.Transparent else Glass.border, shape)
                .clickable { open = true }.animateContentSize(sizeSpec()).padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val color by animateColorAsState(if (active) Color.White else MaterialTheme.colorScheme.onSurface, fadeSpec(), label = "chip")
            if (icon != null) { Icon(icon, null, tint = color, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)) }
            Text(if (label.isEmpty()) name(selected) else "$label: ${name(selected)}", color = color, fontSize = 13.sp,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
            val turn by animateFloatAsState(if (open) 180f else 0f, slideSpec(), label = "arrow")
            Icon(Icons.Rounded.KeyboardArrowDown, null, tint = color, modifier = Modifier.size(18.dp).rotate(turn))
        }
        DropdownMenu(open, { open = false }) {
            options.forEach { o ->
                DropdownMenuItem(text = { Text(name(o)) }, onClick = { open = false; onSelect(o) },
                    trailingIcon = if (o == selected) ({ Icon(Icons.Rounded.Check, null) }) else null)
            }
        }
    }
}
