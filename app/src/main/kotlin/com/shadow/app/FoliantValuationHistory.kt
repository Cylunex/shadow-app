package com.shadow.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.shadow.bot.ApiFailure
import org.json.JSONObject
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.text.NumberFormat
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs
import com.shadow.app.life.DataCaption

internal fun BigDecimal.investmentAmount(): String =
    NumberFormat.getNumberInstance(Locale.CHINA).apply {
        minimumFractionDigits = 2
        maximumFractionDigits = 2
        roundingMode = RoundingMode.HALF_UP
    }.format(this)

private fun BigDecimal?.snapshotAmount() = this?.investmentAmount() ?: "—"

private fun BigDecimal.signedPercentNumber(): String {
    val rounded = setScale(2, RoundingMode.HALF_UP)
    return (if (rounded.signum() > 0) "+" else "") + rounded.toPlainString()
}

private data class FoliantSnapshot(
    val day: LocalDate, val marketValue: BigDecimal?, val cost: BigDecimal?,
    val pnlRatio: BigDecimal?, val count: BigDecimal?, val valueChange: BigDecimal?,
) {
    val percent get() = pnlRatio?.movePointRight(2)?.signedPercentNumber()?.let { "$it%" } ?: "—"
}

private fun snapshotHistory(data: JSONObject): List<FoliantSnapshot> {
    require(data.getString("currency") == "CNY")
    val records = data.getJSONArray("records")
    val history = List(records.length()) { index ->
        val row = records.getJSONObject(index)
        FoliantSnapshot(LocalDate.parse(row.getString("snap_date")), row.folioNumber("total_mv"),
            row.folioNumber("total_cost"), row.folioNumber("pnl_pct"),
            row.folioNumber("n_stocks"), row.folioNumber("daily_mv_change"))
    }
    require(history.zipWithNext().all { (older, newer) -> older.day < newer.day })
    return history
}

@Composable internal fun FoliantPerformanceView(read: suspend (String, String) -> JSONObject, onDenied: (ApiFailure) -> Unit) {
    var days by rememberSaveable { mutableIntStateOf(30) }
    var series by rememberSaveable { mutableStateOf("市值") }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val list = key(days) { rememberLazyListState() }
    BackHandler(selected != null) { selected = null }
    FoliantReadPage("snapshots", read, onDenied, pullRefreshLabel = "刷新估值") { data, refresh, canRefresh ->
        val heading: @Composable () -> Unit = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("估值走势", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                ShadowRefreshButton("刷新估值", canRefresh, refresh)
            }
        }
        val history = remember(data) { runCatching { snapshotHistory(data) }.getOrNull() }
        if (history == null || history.isEmpty()) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item { heading() }
                if (history == null) item { Text("暂时无法解析这份估值记录。") }
                else item { ShadowEmptyState(Mark.Investment, "还没有股票组合估值记录。") }
            }
        } else if (selected != null) {
            val index = history.indexOfFirst { it.day.toString() == selected }
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item { Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { selected = null }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回估值历史") }
                    Text("单日估值", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    ShadowRefreshButton("刷新估值", canRefresh, refresh)
                } }
                if (index < 0) item { Text("所选日期已不在当前估值历史中。") }
                else {
                    val point = history[index]
                    item { SnapshotHeader(point) }
                    item { FolioMetrics("持仓成本（元）" to point.cost.snapshotAmount(),
                        "持仓盈亏率" to point.percent, "持仓股票数" to point.count.investmentText(), changes = mapOf("持仓盈亏率" to point.pnlRatio)) }
                    if (index > 0 && point.valueChange != null) item {
                        InvestmentFact("快照记录的市值变动（元）", point.valueChange.snapshotAmount(), investmentChangeColor(point.valueChange))
                        Text("${history[index - 1].day} 至 ${point.day}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        } else {
            val latest = history.last().day
            val visible = remember(history, days) {
                if (days == 0) history else history.dropWhile { it.day < latest.minusDays(days.toLong() - 1) }
            }
            LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item(key = "heading") { heading() }
                item(key = "latest") { SnapshotHeader(history.last()) }
                item(key = "range") {
                    val choices = listOf("市值", "持仓成本", "持仓盈亏率")
                    var choosing by remember { mutableStateOf(false) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("估值历史", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        Box {
                            TextButton(onClick = { choosing = true }) {
                                Text(series); Icon(Icons.Outlined.ArrowDropDown, "选择趋势指标")
                            }
                            DropdownMenu(choosing, { choosing = false }) {
                                choices.forEach { choice -> DropdownMenuItem(text = { Text(choice) },
                                    onClick = { series = choice; choosing = false }) }
                            }
                        }
                    }
                    ShadowChipRow {
                        for ((period, label) in listOf(30 to "近30天", 90 to "近90天", 0 to "全部")) {
                            ShadowFilterChip(selected = days == period, onClick = { days = period }, label = { Text(label) })
                        }
                    }
                    val points = visible.map { point -> point.day to when (series) {
                        "持仓成本" -> point.cost
                        "持仓盈亏率" -> point.pnlRatio?.movePointRight(2)
                        else -> point.marketValue
                    } }
                    if (series == "持仓盈亏率") DatedInvestmentChart(points, series, "%") { it.signedPercentNumber() }
                    else DatedInvestmentChart(points, series, " 元") { it.snapshotAmount() }
                }
                item(key = "header") {
                    Text("估值记录 · ${visible.size} 份", style = MaterialTheme.typography.titleMedium)
                }
                items(visible.asReversed(), key = { it.day.toString() }) { point ->
                    ShadowCard(onClick = { selected = point.day.toString() }, padding = 14.dp) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(point.day.toString(), style = MaterialTheme.typography.titleSmall)
                            Text("市值 ${point.marketValue.snapshotAmount()} 元", style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"))
                            if (series == "持仓成本" && point.cost != null) Text("持仓成本 ${point.cost.snapshotAmount()} 元",
                                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"))
                            Text("持仓盈亏率 ${point.percent}", style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                color = investmentChangeColor(point.pnlRatio))
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun SnapshotHeader(point: FoliantSnapshot) {
    FolioBanner("股票组合市值（元）", point.marketValue?.snapshotAmount(), listOf("估值日期 · ${point.day}"), emptyLabel = "暂无估值")
}

internal const val MIN_TREND_POINTS = 4

@Composable internal fun DatedInvestmentChart(points: List<Pair<LocalDate, BigDecimal?>>, label: String, unit: String,
    format: (BigDecimal) -> String = { it.investmentText() }) {
    val samples = remember(points) { points.mapNotNull { (day, value) -> value?.let { day to it } } }
    if (samples.isEmpty()) {
        DataCaption("所选区间暂无${label}记录")
        return
    }
    if (samples.size < MIN_TREND_POINTS) {
        DataCaption("记录不足，暂不绘图")
        return
    }
    val low = samples.minOf { it.second }
    val high = samples.maxOf { it.second }
    val span = high - low
    val first = points.first().first
    val last = points.last().first
    val days = last.toEpochDay() - first.toEpochDay()
    val segments = remember(points) {
        (1 until points.size).filter { index ->
            val (day, value) = points[index]
            val (previousDay, previousValue) = points[index - 1]
            value != null && previousValue != null && day == previousDay.plusDays(1)
        }
    }
    val hasBridges = segments.size < samples.lastIndex
    val hasBlankEdges = first != samples.first().first || last != samples.last().first
    val gapNote = when {
        hasBridges -> "虚线表示两笔记录之间缺少数据"
        hasBlankEdges -> "未记录的日期留白"
        else -> null
    }
    val color = Mark.Investment.ink
    val grid = MaterialTheme.colorScheme.outlineVariant
    val surface = MaterialTheme.colorScheme.surface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val axisText = MaterialTheme.typography.labelSmall
    val axisHeight = with(LocalDensity.current) { axisText.lineHeight.toDp() }
    var selected by remember(samples, label) { mutableIntStateOf(samples.lastIndex) }
    val haptics = LocalHapticFeedback.current
    val (day, value) = samples[selected]
    val reading = "$day · $label ${format(value)}$unit"
    fun select(next: Int): Boolean {
        if (next !in samples.indices || next == selected) return false
        selected = next
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        return true
    }
    fun step(direction: Int) = select(selected + direction)
    val description = "${label}趋势，$first 至 $last，最低 ${format(low)}$unit，最高 ${format(high)}$unit。" +
        gapNote?.let { "$it。" }.orEmpty()
    ShadowCard(padding = 14.dp) {
        FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Column {
                Text("${day.year} 年", style = axisText, color = muted)
                Text("${day.monthValue}月${day.dayOfMonth}日", style = MaterialTheme.typography.titleMedium)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(label, style = axisText, color = muted)
                Text(format(value) + unit, style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"))
            }
        }
        Box(Modifier.fillMaxWidth()) {
            Canvas(Modifier.fillMaxWidth().height(110.dp + axisHeight * 2).pointerInput(samples, label, first, days, haptics) {
                detectTapGestures { position ->
                    val inset = 6.dp.toPx()
                    val portion = ((position.x - inset) / (size.width - 2 * inset).coerceAtLeast(1f)).coerceIn(0f, 1f)
                    val dateAtTap = first.toEpochDay() + days * portion.toDouble()
                    select(samples.indices.minBy { abs(samples[it].first.toEpochDay() - dateAtTap) })
                }
            }.onKeyEvent { event ->
                event.type == KeyEventType.KeyDown && when (event.key) {
                    Key.DirectionLeft -> step(-1)
                    Key.DirectionRight -> step(1)
                    else -> false
                }
            }.focusable().semantics {
                contentDescription = description
                stateDescription = reading
                customActions = buildList {
                    if (selected > 0) add(CustomAccessibilityAction("上一个数据点") { step(-1) })
                    if (selected < samples.lastIndex) add(CustomAccessibilityAction("下一个数据点") { step(1) })
                }
            }) {
                val inset = 6.dp.toPx()
                val top = axisHeight.toPx()
                val bottom = size.height - top
                val plotHeight = bottom - top
                val positions = points.map { (date, amount) -> amount?.let {
                    val fraction = if (span.signum() == 0) .5f else (high - it).divide(span, MathContext.DECIMAL64).toFloat()
                    val x = if (days == 0L) .5f else (date.toEpochDay() - first.toEpochDay()).toFloat() / days
                    Offset(inset + x * (size.width - 2 * inset), top + (.12f + .76f * fraction) * plotHeight)
                } }
                for (fraction in listOf(.12f, .5f, .88f)) {
                    val y = top + plotHeight * fraction
                    drawLine(grid.copy(alpha = .65f), Offset(inset, y), Offset(size.width - inset, y), .65.dp.toPx())
                }
                val area = Path()
                val line = Path()
                for (index in segments) {
                    val left = requireNotNull(positions[index - 1])
                    val right = requireNotNull(positions[index])
                    area.moveTo(left.x, bottom)
                    area.lineTo(left.x, left.y)
                    area.lineTo(right.x, right.y)
                    area.lineTo(right.x, bottom)
                    area.close()
                    line.moveTo(left.x, left.y)
                    line.lineTo(right.x, right.y)
                }
                drawPath(area, Brush.verticalGradient(listOf(color.copy(alpha = .20f), color.copy(alpha = .018f)), top, bottom))
                drawPath(line, color, style = Stroke(width = 2.25.dp.toPx(), cap = StrokeCap.Round))
                if (hasBridges) {
                    val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
                    val observed = positions.indices.filter { positions[it] != null }
                    for ((a, b) in observed.zipWithNext()) {
                        if (points[b].first != points[a].first.plusDays(1)) {
                            drawLine(color.copy(alpha = .65f), requireNotNull(positions[a]), requireNotNull(positions[b]),
                                1.5.dp.toPx(), pathEffect = dash)
                        }
                    }
                }
                positions.forEachIndexed { index, position ->
                    if (position != null) {
                        drawCircle(color, if (points.size <= 30) 2.8.dp.toPx() else 1.3.dp.toPx(), position)
                        if (points[index].first == day) {
                            drawLine(color.copy(alpha = .38f), position, Offset(position.x, bottom), 1.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx())))
                            drawCircle(color, 4.8.dp.toPx(), position)
                            drawCircle(surface, 2.4.dp.toPx(), position)
                        }
                    }
                }
            }
            if (span.signum() != 0) {
                Text("高 ${format(high)}$unit", Modifier.align(Alignment.TopStart), style = axisText, color = muted)
                Text("低 ${format(low)}$unit", Modifier.align(Alignment.BottomStart), style = axisText, color = muted)
            }
        }
        if (first != last) {
            val sameYear = first.year == last.year
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(if (sameYear) "${first.monthValue}/${first.dayOfMonth}" else first.toString(), color = muted, style = axisText)
                Text(if (sameYear) "${last.monthValue}/${last.dayOfMonth}" else last.toString(), color = muted, style = axisText)
            }
        }
        if (gapNote != null) Text(gapNote, style = axisText, color = muted)
    }
}
