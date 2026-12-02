package com.shadow.app.life

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import com.shadow.app.Mark
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val exactTime = DateTimeFormatter.ofPattern("HH:mm:ss")
private val fullTime = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")

/** Position an actual interval within its first local day, including 23/25-hour days. */
@Composable internal fun LifeTimeBand(start: Instant, end: Instant, zone: ZoneId, mark: Mark) {
    val local = start.atZone(zone)
    val day = local.toLocalDate()
    val nextDay = day.plusDays(1).atStartOfDay(zone).toInstant()
    val midnight = day.atStartOfDay(zone).toInstant()
    val dayMillis = Duration.between(midnight, nextDay).toMillis().toFloat()
    val first = Duration.between(midnight, start).toMillis() / dayMillis
    val last = Duration.between(midnight, minOf(nextDay, end)).toMillis() / dayMillis
    val ink = mark.ink
    val track = MaterialTheme.colorScheme.outlineVariant
    val endTime = end.atZone(zone)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("${local.format(exactTime)} — ${endTime.format(if (day == endTime.toLocalDate()) exactTime else fullTime)}",
            style = MaterialTheme.typography.titleMedium)
        if (last >= first) Canvas(Modifier.fillMaxWidth().height(11.dp)) {
            val y = size.height / 2
            val pad = 3.dp.toPx()
            val w = (size.width - 2 * pad).coerceAtLeast(0f)
            drawLine(track, Offset(pad, y), Offset(pad + w, y), 3.dp.toPx(), StrokeCap.Round)
            drawLine(ink, Offset(pad + first * w, y), Offset(pad + last * w, y), 5.dp.toPx(), StrokeCap.Round)
        }
        DataCaption("$day · ${zone.id}" + if (end >= start) " · ${captureDuration(Duration.between(start, end).seconds)}" else "")
    }
}
