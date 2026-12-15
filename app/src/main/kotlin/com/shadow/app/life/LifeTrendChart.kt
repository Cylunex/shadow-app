package com.shadow.app.life

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.shadow.app.ShadowTone
import com.shadow.app.TrendDates
import com.shadow.app.TrendNavigator
import com.shadow.app.shadowDark
import java.time.LocalDate
import kotlin.math.roundToLong

// Index ranges refer to the stable, date-sorted readings, not the original API order.
internal data class TrendBucket(
    val indices: IntRange, val first: LocalDate, val last: LocalDate,
    val low: Double, val high: Double, val mean: Double,
)

internal fun trendBuckets(sorted: List<Pair<LocalDate, Double>>, days: Int, months: Int = 0): List<TrendBucket> {
    require(days > 0)
    if (sorted.isEmpty()) return emptyList()
    // Align backwards so that the most recent period is complete. Never invent a reading on a missing day.
    val end = sorted.last().first.toEpochDay()
    fun bin(day: LocalDate) = if (months == 0) (end - day.toEpochDay()) / days
        else (day.year * 12L + day.monthValue - 1) / months
    return buildList {
        var start = 0
        for (i in sorted.indices) {
            if (i != sorted.lastIndex && bin(sorted[i].first) == bin(sorted[i + 1].first)) continue
            val rows = sorted.subList(start, i + 1)
            add(TrendBucket(start..i, rows.first().first, rows.last().first, rows.minOf { it.second },
                rows.maxOf { it.second }, rows.sumOf { it.second.toBigDecimal() }
                    .divide(rows.size.toBigDecimal(), java.math.MathContext.DECIMAL64).toDouble()))
            start = i + 1
        }
    }
}

// Limit both the number of time intervals and the number of selectable readings on a detail page.
private const val PAGE_SIZE = 14

@Composable internal fun InsightChart(
    values: List<Pair<LocalDate, Double>>, daily: Boolean = false,
    ink: Color = MaterialTheme.colorScheme.primary, selected: LocalDate? = null,
    dateRange: ClosedRange<LocalDate>? = null, valueUnit: String = "",
    settings: HomeHealthSettings? = null, metric: String = "", description: String? = null,
    inspectedActions: (@Composable (sourceIndex: Int) -> Unit)? = null,
) {
    if (values.isEmpty()) return
    val sourceIndices = remember(values) { values.indices.sortedBy { values[it].first } }
    val ordered = remember(values) { sourceIndices.map { values[it] } }
    val span = ordered.last().first.toEpochDay() - ordered.first().first.toEpochDay() + 1
    val days = ((span + PAGE_SIZE - 1) / PAGE_SIZE).toInt().coerceAtLeast(1)
    val months = when {
        span > 731 -> 3
        span > 366 -> 2
        span >= 180 -> 1
        else -> 0
    }
    val groups = remember(ordered) {
        if (ordered.size > PAGE_SIZE) trendBuckets(ordered, days, months) else emptyList()
    }
    val dense = groups.isNotEmpty()
    val haptics = LocalHapticFeedback.current
    val selectionKey = remember(values, selected, metric, valueUnit, daily) { listOf(values, selected, metric, valueUnit, daily).hashCode() }
    var focus by rememberSaveable(selectionKey) { mutableIntStateOf(-1) }
    var detail by rememberSaveable(selectionKey) { mutableStateOf(false) }
    val rawIndex = focus.takeIf { it in ordered.indices } ?: ordered.lastIndex
    val groupIndex = if (dense) groups.indexOfFirst { rawIndex in it.indices } else -1
    val overview = dense && !detail
    val group = groups.getOrNull(groupIndex)
    val visible = if (dense && detail && group != null) {
        // Many measurements can share one day. Bound the page even in that case.
        val end = group.indices.last - (group.indices.last - rawIndex) / PAGE_SIZE * PAGE_SIZE
        maxOf(group.indices.first, end - PAGE_SIZE + 1)..end
    } else ordered.indices
    val observed = remember(ordered, visible, overview) {
        if (overview) groups.map { it.first to it.mean } else ordered.subList(visible.first, visible.last + 1)
    }
    val shownDates = dateRange.takeUnless { dense && detail }
    val first = shownDates?.start ?: ordered[visible.first].first
    val last = shownDates?.endInclusive ?: ordered[visible.last].first
    val low = remember(ordered, visible) { visible.minOf { ordered[it].second } }
    val high = remember(ordered, visible) { visible.maxOf { ordered[it].second } }
    val limits = remember(metric, settings, valueUnit, low, high) {
        settings?.scale(metric)?.chartBoundaries(valueUnit, low, high).orEmpty()
    }
    val statuses = remember(observed, metric, settings, valueUnit, overview) {
        val scale = if (overview) null else settings?.scale(metric)
        observed.map { scale?.status(it.second, valueUnit) }
    }
    val active = when {
        overview -> groupIndex
        dense -> rawIndex - visible.first
        focus in ordered.indices -> focus
        selected != null -> observed.indexOfLast { it.first == selected }
        else -> -1
    }
    fun number(value: Double) = if (metric.isEmpty()) insightNumber(value)
        else value.toString().healthNumberText(metric, settings, valueUnit)
    val multiYear = ordered.first().first.year != ordered.last().first.year
    fun short(date: LocalDate) = if (multiYear) date.toString() else "${date.monthValue}/${date.dayOfMonth}"
    val largeText = LocalDensity.current.fontScale > 1.25f
    val reading = if (overview && group != null) {
        val period = if (group.first == group.last) short(group.first) else "${short(group.first)} – ${short(group.last)}"
        val mean = if (kotlin.math.abs(group.mean) < 1.0)
            group.mean.toBigDecimal().round(java.math.MathContext(3)).stripTrailingZeros().toPlainString()
        else insightNumber(group.mean)
        val count = if (largeText) "" else " · ${group.indices.count()} 次"
        val spread = if (group.low == group.high) "" else "\n范围 ${number(group.low)}–${number(group.high)} $valueUnit"
        "$period$count\n均值 $mean $valueUnit$spread".trimEnd()
    } else observed.getOrNull(active)?.takeIf { dense || focus >= 0 || statuses[active] != null }?.let { (day, value) ->
        val separator = if (dense && largeText) "\n" else " · "
        val dateLabel = if (multiYear) day.toString() else "${day.monthValue}月${day.dayOfMonth}日"
        val label = "$dateLabel$separator${number(value)} $valueUnit".trimEnd()
        listOfNotNull(label, statuses[active]?.label).joinToString(" · ")
    }
    fun inspect(index: Int): Boolean {
        if (index == focus || index !in ordered.indices) return false
        focus = index
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        return true
    }
    fun adjacent(direction: Int): Int = when {
        overview -> groups.getOrNull(groupIndex + direction)?.indices?.last ?: -1
        active < 0 -> if (direction < 0) ordered.lastIndex else 0
        else -> rawIndex + direction
    }
    val previous = adjacent(-1)
    val next = adjacent(1)
    if (dense) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                if (overview) {
                    val legend = when (months) {
                        3 -> "季度均值"
                        2 -> "每两个月均值"
                        1 -> "月均值"
                        else -> if (days == 1) "每日均值" else "${days} 天均值"
                    }
                    LegendMark(ink, legend, false)
                    LegendMark(ink, "最低至最高", true)
                } else DataCaption("第 ${rawIndex + 1} / ${ordered.size} 次")
            }
            TextButton(onClick = { detail = !detail }) { Text(if (overview) "逐次查看" else "返回概览") }
        }
    }
    val dark = shadowDark
    val colors = remember(statuses, dark, ink) { statuses.map { it?.tone?.inkFor(dark) ?: ink } }
    val referenceInk = ShadowTone.Green.ink
    val height = if (dense || observed.size > 7 || description != null) 156.dp else 96.dp
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val axis = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
    val ticks = when {
        high == low -> listOf(number(low))
        dense -> listOf(number(high), number(low / 2 + high / 2), number(low)).distinct()
        else -> listOf(number(high), number(low))
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Column(Modifier.widthIn(max = 84.dp).height(height), verticalArrangement = if (low == high) Arrangement.Center else Arrangement.SpaceBetween) {
            for (tick in ticks) Text(tick, style = axis, color = muted, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        Column(Modifier.weight(1f)) {
            TrendPlot(observed, if (overview) groups else emptyList(), if (overview) maxOf(days, months * 31) else 1,
                first..last, daily, low..high, limits, referenceInk, colors, active, dense || focus >= 0,
                Modifier.fillMaxWidth().height(height).padding(horizontal = 5.dp, vertical = 8.dp).semantics {
                    contentDescription = description ?: "趋势图，${values.size} 个观测值"
                    if (reading != null) {
                        stateDescription = reading.replace('\n', ' ')
                    }
                    customActions = buildList {
                        if (previous in ordered.indices) add(CustomAccessibilityAction("上一个数据点") { inspect(previous) })
                        if (next in ordered.indices) add(CustomAccessibilityAction("下一个数据点") { inspect(next) })
                    }
                }) { index, tap ->
                if (!dense && tap && index == focus) focus = -1
                else inspect(if (overview) groups[index].indices.last else visible.first + index)
            }
            TrendDates(first, last, dense)
        }
    }
    if (dense && reading != null) {
        val kind = if (overview) "时段" else "读数"
        TrendNavigator(kind, previous in ordered.indices, next in ordered.indices, { inspect(adjacent(it)) }) {
            Text(reading, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                color = colors[active], textAlign = TextAlign.Center)
        }
    } else if (reading != null) Text(reading, style = MaterialTheme.typography.bodySmall, color = colors[active])
    else DataCaption("点按或滑动图表查看读数")
    if (limits.isNotEmpty()) {
        val bounds = limits.joinToString("、") {
            it.toBigDecimal().round(java.math.MathContext(12)).stripTrailingZeros().toPlainString()
        }
        Text("参考虚线 · $bounds $valueUnit", color = referenceInk, style = MaterialTheme.typography.labelMedium)
    }
    if (!overview && (focus >= 0 || dense)) inspectedActions?.invoke(sourceIndices[rawIndex])
    HealthStatusLegend(statuses)
}

@Composable private fun LegendMark(ink: Color, text: String, range: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.width(15.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(if (range) 6.dp else 15.dp, if (range) 11.dp else 2.dp)
                .background(if (range) ink.copy(alpha = .35f) else ink, CircleShape))
        }
        Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable private fun TrendPlot(
    observed: List<Pair<LocalDate, Double>>, groups: List<TrendBucket>, period: Int,
    dates: ClosedRange<LocalDate>, daily: Boolean, bounds: ClosedFloatingPointRange<Double>,
    limits: List<Double>, referenceInk: Color, colors: List<Color>, active: Int, focused: Boolean,
    modifier: Modifier, select: (Int, Boolean) -> Unit,
) {
    val surface = MaterialTheme.colorScheme.surface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val rule = MaterialTheme.colorScheme.outlineVariant
    val overview = groups.isNotEmpty()
    val first = dates.start
    val last = dates.endInclusive
    val low = bounds.start
    val high = bounds.endInclusive
    val span = last.toEpochDay() - first.toEpochDay()
    val positions = remember(observed, first, last, daily, groups) {
        val counts = if (daily || overview) emptyMap() else observed.groupingBy { it.first }.eachCount()
        var position = 0
        FloatArray(observed.size) { index ->
            val day = observed[index].first
            val elapsed = day.toEpochDay() - first.toEpochDay()
            when {
                overview && span > 0 -> (elapsed + (groups[index].last.toEpochDay() - day.toEpochDay()) * .5f) / span
                counts.isNotEmpty() && counts.size < observed.size -> {
                    position = if (index > 0 && observed[index - 1].first == day) position + 1 else 0
                    ((elapsed + (position + .5) / counts.getValue(day)) / (span + 1)).toFloat()
                }
                span == 0L -> .5f
                else -> elapsed.toFloat() / span
            }
        }
    }
    val currentSelect by rememberUpdatedState(select)
    fun nearest(x: Float, width: Int): Int {
        val fraction = (x / width.coerceAtLeast(1)).coerceIn(0f, 1f)
        val match = positions.binarySearch(fraction)
        if (match >= 0) return match
        val next = -match - 1
        return when {
            next == 0 -> 0
            next == positions.size -> positions.lastIndex
            fraction - positions[next - 1] <= positions[next] - fraction -> next - 1
            else -> next
        }
    }
    Canvas(modifier.pointerInput(positions) {
        detectTapGestures { position ->
            val index = if (daily) {
                val offset = (span * (position.x / size.width.coerceAtLeast(1)).toDouble()).roundToLong().coerceIn(0L, span)
                observed.indexOfLast { it.first == first.plusDays(offset) }.takeIf { it >= 0 } ?: return@detectTapGestures
            } else nearest(position.x, size.width)
            currentSelect(index, true)
        }
    }.pointerInput(positions) {
        detectHorizontalDragGestures(onDragStart = { currentSelect(nearest(it.x, size.width), false) }) { change, _ ->
            change.consume()
            currentSelect(nearest(change.position.x, size.width), false)
        }
    }) {
        fun y(value: Double) = if (high == low) size.height / 2 else ((high - value) / (high - low) * size.height).toFloat()
        fun point(index: Int) = Offset(positions[index] * size.width, y(observed[index].second))
        fun spacing(i: Int) = minOf(
            if (i > 0) positions[i] - positions[i - 1] else 1f,
            if (i < positions.lastIndex) positions[i + 1] - positions[i] else 1f,
        ) * size.width
        val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))
        if (high != low) {
            drawLine(rule, Offset.Zero, Offset(size.width, 0f), 1.dp.toPx())
            drawLine(rule, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
        }
        if (high == low || size.height > 110.dp.toPx()) {
            drawLine(rule, Offset(0f, center.y), Offset(size.width, center.y), 1.dp.toPx())
        }
        for (limit in limits) drawLine(referenceInk, Offset(0f, y(limit)), Offset(size.width, y(limit)),
            strokeWidth = 1.dp.toPx(), pathEffect = dash)
        for ((i, group) in groups.withIndex()) {
            val x = point(i).x
            if (group.low != group.high) drawLine(colors[i].copy(alpha = if (i == active) .48f else .24f),
                Offset(x, y(group.high)), Offset(x, y(group.low)),
                minOf(8.dp.toPx(), spacing(i) * .48f), StrokeCap.Round)
        }
        for (i in 1 until observed.size) {
            val gap = observed[i].first.toEpochDay() - (groups.getOrNull(i - 1)?.last ?: observed[i - 1].first).toEpochDay()
            if (daily && gap > period) continue
            val line = if (colors[i - 1] == colors[i]) colors[i] else muted
            drawLine(line, point(i - 1), point(i), 2.dp.toPx(), StrokeCap.Round, pathEffect = if (gap > period) dash else null)
        }
        for (i in observed.indices) {
            if (i == active) continue
            val radius = minOf(if (overview) 3.dp.toPx() else 2.6.dp.toPx(), spacing(i) * .28f)
            if (radius >= 1.4.dp.toPx() || daily) drawCircle(colors[i], maxOf(radius, 1.5.dp.toPx()), point(i))
        }
        if (active in observed.indices) {
            val p = point(active)
            if (focused && !overview) drawLine(muted, Offset(p.x, 0f), Offset(p.x, size.height), 1.dp.toPx(), pathEffect = dash)
            drawCircle(surface, 6.dp.toPx(), p)
            drawCircle(colors[active], 5.dp.toPx(), p)
            drawCircle(surface, 2.4.dp.toPx(), p)
        }
    }
}
