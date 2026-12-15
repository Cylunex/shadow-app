package com.shadow.app

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import java.time.LocalDate

/** Give densely spaced readings a precise alternative to dragging a fingertip. */
@Composable internal fun TrendNavigator(
    kind: String, hasPrevious: Boolean, hasNext: Boolean, step: (Int) -> Unit,
    content: @Composable () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton({ step(-1) }, enabled = hasPrevious) {
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "上一个$kind")
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { content() }
        IconButton({ step(1) }, enabled = hasNext) {
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "下一个$kind")
        }
    }
}

@Composable internal fun TrendDates(first: LocalDate, last: LocalDate, dense: Boolean) {
    val style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val space = maxWidth / LocalDensity.current.fontScale
        val sameYear = first.year == last.year
        fun label(d: LocalDate) = when {
            first == last || !dense && space >= 148.dp -> d.toString()
            !sameYear && space >= 104.dp -> "${d.year % 100}/${d.monthValue}/${d.dayOfMonth}"
            else -> "${d.monthValue}/${d.dayOfMonth}"
        }
        if (first == last) Text(label(first), Modifier.align(Alignment.Center), style = style, color = muted)
        else {
            Text(label(first), Modifier.align(Alignment.CenterStart), style = style, color = muted)
            val days = last.toEpochDay() - first.toEpochDay()
            if (dense && days > 5 && space >= (if (sameYear) 148.dp else 206.dp)) {
                Text(label(first.plusDays(days / 2)), Modifier.align(Alignment.Center), style = style, color = muted)
            }
            Text(label(last), Modifier.align(Alignment.CenterEnd), style = style, color = muted)
        }
    }
}

internal const val TREND_ZOOM_THRESHOLD = 24
private const val TREND_WINDOW_SIZE = 14

/** Split into similarly sized pages so the last page never consists of a single orphan point.
 * The page stays fixed while dragging, and follows keyboard, slider or arrow selection across a boundary.
 */
internal fun trendWindow(count: Int, selected: Int, zoomed: Boolean): IntRange {
    require(selected in 0 until count)
    if (!zoomed || count <= TREND_ZOOM_THRESHOLD) return 0 until count
    val pages = (count - 1) / TREND_WINDOW_SIZE + 1
    val page = selected.toLong() * pages / count
    fun boundary(index: Long) = ((index * count + pages - 1) / pages).toInt()
    return boundary(page) until boundary(page + 1)
}

@Composable internal fun TrendZoomControl(window: IntRange, count: Int, unit: String = "数据点", toggle: () -> Unit) {
    if (count <= TREND_ZOOM_THRESHOLD) return
    val zoomed = window.count() < count
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(if (zoomed) "${window.first + 1}–${window.last + 1} / $count" else "共 $count 个$unit",
            Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = toggle) { Text(if (zoomed) "查看全段" else "放大时段") }
    }
}
