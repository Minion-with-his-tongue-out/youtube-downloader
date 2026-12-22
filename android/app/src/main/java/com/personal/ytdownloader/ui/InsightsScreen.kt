package com.personal.ytdownloader.ui

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.TouchApp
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personal.ytdownloader.DownloadRecord
import com.personal.ytdownloader.Engine
import com.personal.ytdownloader.History
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

private enum class Range(val label: String, val days: Int) { WEEK("7 days", 7), MONTH("30 days", 30), YEAR("12 months", 365) }

private data class Bar(val label: String, val value: Int)

@Composable
fun InsightsScreen(modifier: Modifier = Modifier) {
    val records by History.records.collectAsStateWithLifecycle()
    val usage by History.usage.collectAsStateWithLifecycle()
    val minimal = LocalMinimal.current
    var range by remember { mutableStateOf(Range.WEEK) }
    val today = LocalDate.now()

    val inRange = records.filter { History.dayOf(it.at) > today.minusDays(range.days.toLong()) }
    val prev = records.filter {
        val d = History.dayOf(it.at)
        d <= today.minusDays(range.days.toLong()) && d > today.minusDays(2L * range.days)
    }
    val bars = remember(records, range) { bars(records, range, today) }
    val creators = remember(records) { History.creators(records) }
    val avatars by History.avatars.collectAsStateWithLifecycle()

    LazyColumn(modifier.fillMaxWidth(), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 140.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { ScreenHeader("Insights", "Only on this phone. Nothing is sent anywhere.") }
        item { Segmented(Range.values().toList(), range, { it.label }) { range = it } }

        if (records.isEmpty()) item {
            EmptyState(Icons.Rounded.Insights, "No downloads yet", "Your downloads, favourite creators and habits will show up here.")
        }

        // ---- downloads over time
        item {
            GlassCard {
                Label("Downloads")
                Row(verticalAlignment = Alignment.Bottom) {
                    val count by animateIntAsState(inRange.size, tween(450), label = "count")
                    GradientText(count.toString(), MaterialTheme.typography.displaySmall.copy(fontSize = 54.sp))
                    Spacer(Modifier.width(10.dp))
                    val diff = inRange.size - prev.size
                    if (range != Range.YEAR) Text(
                        when { diff > 0 -> "+$diff vs previous ${range.label}"; diff < 0 -> "$diff vs previous ${range.label}"; else -> "same as before" },
                        fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 12.dp))
                }
                Text("${Engine.humanSize(inRange.sumOf { it.size })} · ${hours(inRange)} of content",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!minimal && records.isNotEmpty()) BarChart(bars, Modifier.fillMaxWidth().height(150.dp))
            }
        }

        // ---- tiles
        item {
            val videos = inRange.count { !it.isAudio }
            val music = inRange.count { it.isAudio }
            val people = inRange.map { it.channel }.filter { it.isNotBlank() }.distinct().size
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StatTile(videos.toString(), "Videos", Icons.Rounded.Movie, Modifier.weight(1f), highlight = true)
                    StatTile(music.toString(), "Music", Icons.Rounded.MusicNote, Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StatTile(people.toString(), "Creators", Icons.Rounded.People, Modifier.weight(1f))
                    StatTile(Engine.humanSize(records.sumOf { it.size }).substringBefore(' '),
                        Engine.humanSize(records.sumOf { it.size }).substringAfter(' ') + " saved in total", Icons.Rounded.SdStorage, Modifier.weight(1f))
                }
            }
        }

        // ---- app use
        item {
            val week = (0 until 7).map { today.minusDays(it.toLong()).toString() }
            val opens = week.sumOf { usage[it]?.first ?: 0 }
            val secs = week.sumOf { usage[it]?.second ?: 0L }
            GlassCard {
                Label("Using the app")
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MiniStat(streak(usage.keys, today).toString(), "day streak", Icons.Rounded.LocalFireDepartment, Modifier.weight(1f))
                    MiniStat(opens.toString(), "opens this week", Icons.Rounded.TouchApp, Modifier.weight(1f))
                    MiniStat(minutes(secs), "this week", Icons.Rounded.Schedule, Modifier.weight(1f))
                }
                if (!minimal) BarChart(
                    week.reversed().map { d -> Bar(LocalDate.parse(d).dayOfWeek.getDisplayName(TextStyle.NARROW, Locale.getDefault()),
                        ((usage[d]?.second ?: 0L) / 60).toInt()) },
                    Modifier.fillMaxWidth().height(90.dp), unit = " min")
            }
        }

        // ---- top creators
        if (creators.isNotEmpty()) item {
            val top = inRange.filter { it.channel.isNotBlank() }.groupingBy { it.channel }.eachCount()
                .entries.sortedByDescending { it.value }.take(5)
            GlassCard {
                Label("Top creators · ${range.label}")
                if (top.isEmpty()) Text("No downloads in this period.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val max = top.maxOfOrNull { it.value } ?: 1
                top.forEachIndexed { i, (name, n) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${i + 1}", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(20.dp))
                        Avatar(name, 34.dp, avatars[creators.firstOrNull { it.name == name }?.url])
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Spacer(Modifier.height(4.dp))
                            val part by animateFloatAsState(n / max.toFloat(), sizeSpec(), label = "part")
                            Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)).background(Glass.fillStrong)) {
                                Box(Modifier.fillMaxWidth(part).height(6.dp).clip(RoundedCornerShape(50))
                                    .background(if (minimal) Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primary))
                                        else accentFill()))
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Text("$n", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // ---- habits
        if (records.isNotEmpty()) item {
            val byDay = records.groupingBy { History.dayOf(it.at).dayOfWeek }.eachCount().maxByOrNull { it.value }?.key
            val byHour = records.groupingBy { java.time.Instant.ofEpochMilli(it.at).atZone(java.time.ZoneId.systemDefault()).hour }
                .eachCount().maxByOrNull { it.value }?.key
            val fav = records.groupingBy { it.format + " · " + it.quality }.eachCount().maxByOrNull { it.value }?.key
            val avg = records.mapNotNull { it.duration }.takeIf { it.isNotEmpty() }?.average()
            GlassCard {
                Label("Your habits")
                Habit("Busiest day", byDay?.getDisplayName(TextStyle.FULL, Locale.getDefault()) ?: "-")
                Habit("Busiest time", byHour?.let { "%02d:00 to %02d:00".format(it, (it + 1) % 24) } ?: "-")
                Habit("Favourite format", fav ?: "-")
                Habit("Average length", avg?.let { Engine.humanDuration(it) } ?: "-")
                Habit("First download", records.minOf { it.at }.let {
                    java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(it)) })
            }
        }
    }
}

private fun hours(rs: List<DownloadRecord>): String {
    val s = rs.sumOf { it.duration ?: 0.0 }
    return if (s >= 3600) "%.1f h".format(s / 3600) else "${(s / 60).toInt()} min"
}

private fun minutes(secs: Long) = if (secs >= 3600) "%.1fh".format(secs / 3600.0) else "${secs / 60}m"

/** Days in a row (ending today or yesterday) on which the app was opened. */
private fun streak(days: Set<String>, today: LocalDate): Int {
    var d = if (today.toString() in days) today else today.minusDays(1)
    var n = 0
    while (d.toString() in days) { n++; d = d.minusDays(1) }
    return n
}

private fun bars(records: List<DownloadRecord>, range: Range, today: LocalDate): List<Bar> = when (range) {
    Range.YEAR -> (11 downTo 0).map { m ->
        val month = today.minusMonths(m.toLong())
        Bar(month.month.getDisplayName(TextStyle.NARROW, Locale.getDefault()),
            records.count { val d = History.dayOf(it.at); d.year == month.year && d.month == month.month })
    }
    else -> (range.days - 1 downTo 0).map { back ->
        val day = today.minusDays(back.toLong())
        Bar(if (range == Range.WEEK) day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())
            else if (day.dayOfWeek == DayOfWeek.MONDAY || back == 0) day.dayOfMonth.toString() else "",
            records.count { History.dayOf(it.at) == day })
    }
}

/** Rounded gradient bars; the tallest one gets its number shown above it. */
@Composable
private fun BarChart(data: List<Bar>, modifier: Modifier, unit: String = "") {
    val accent = LocalAccent.current
    val track = Glass.fillStrong
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val max = (data.maxOfOrNull { it.value } ?: 0).coerceAtLeast(1)
    val peak = data.indexOfLast { it.value == max && it.value > 0 }
    // Bars rise from the bottom whenever the numbers change
    val grow = remember(data) { Animatable(0f) }
    LaunchedEffect(data) { grow.animateTo(1f, tween(500)) }
    Column(modifier) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            Canvas(Modifier.matchParentSize()) {
                val slot = size.width / data.size
                val w = (slot * 0.56f).coerceAtMost(28.dp.toPx())
                val top = 18.dp.toPx()
                data.forEachIndexed { i, b ->
                    val x = slot * i + (slot - w) / 2
                    drawRoundRect(track, Offset(x, top), Size(w, size.height - top), CornerRadius(w / 2))
                    if (b.value > 0) {
                        val h = ((size.height - top) * b.value / max * grow.value).coerceAtLeast(w)
                        drawRoundRect(
                            Brush.verticalGradient(if (i == peak) listOf(accent[2], accent[0]) else listOf(accent[0].copy(alpha = 0.85f), accent[0].copy(alpha = 0.45f)),
                                startY = size.height - h, endY = size.height),
                            Offset(x, size.height - h), Size(w, h), CornerRadius(w / 2))
                    }
                }
            }
            if (peak >= 0) Row(Modifier.fillMaxWidth()) {
                data.indices.forEach { i ->
                    Box(Modifier.weight(1f), contentAlignment = Alignment.TopCenter) {
                        if (i == peak) Text("${data[i].value}$unit", fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth()) {
            data.forEach { b ->
                Text(b.label, fontSize = 10.sp, color = labelColor, maxLines = 1, modifier = Modifier.weight(1f),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
    }
}

/** Big-number tile like the "Statistic" grid in the reference design. */
@Composable
private fun StatTile(value: String, label: String, icon: ImageVector, modifier: Modifier, highlight: Boolean = false) {
    val minimal = LocalMinimal.current
    val shape = RoundedCornerShape(24.dp)
    Column(
        modifier.height(118.dp).clip(shape)
            .background(if (highlight && !minimal) accentFill() else Brush.linearGradient(listOf(Glass.fill, Glass.fill)))
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Text(value, fontSize = 34.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f),
                color = if (highlight && !minimal) Color.White else MaterialTheme.colorScheme.onSurface, maxLines = 1)
            if (!minimal) Icon(icon, null, tint = if (highlight) Color.White else MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.weight(1f))
        Text(label.uppercase(), fontSize = 11.sp, letterSpacing = 1.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = if (highlight && !minimal) Color.White.copy(alpha = 0.85f) else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun MiniStat(value: String, label: String, icon: ImageVector, modifier: Modifier) {
    Column(modifier) {
        if (!LocalMinimal.current) Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        Text(value, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
        Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

@Composable
private fun Habit(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Text(value, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
    }
}
