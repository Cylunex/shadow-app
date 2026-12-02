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
import androidx.compose.ui.graphics.StrokeCap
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
import java.time.LocalDate
import kotlin.math.abs

private data class FoliantSnapshot(
    val day: LocalDate, val marketValue: BigDecimal?, val cost: BigDecimal?,
    val pnlRatio: BigDecimal?, val count: BigDecimal?, val valueChange: BigDecimal?,
) {
    val percent get() = pnlRatio?.movePointRight(2)?.setScale(2, RoundingMode.HALF_UP)?.stripTrailingZeros()?.toPlainString()?.let { "$it%" } ?: "—"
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
    FoliantReadPage("snapshots", read, onDenied) { data, refresh ->
        val history = remember(data) { runCatching { snapshotHistory(data) }.getOrNull() }
        if (history == null || history.isEmpty()) {
            Column(Modifier.padding(16.dp)) {
                FolioHeading("估值走势", refresh)
                Text(if (history == null) "暂时无法解析这份估值记录。" else "还没有股票组合估值记录。")
            }
        } else if (selected != null) {
            val index = history.indexOfFirst { it.day.toString() == selected }
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item { Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { selected = null }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回估值历史") }
                    FolioHeading("单日估值", refresh)
                } }
                if (index < 0) item { Text("所选日期已不在当前估值历史中。") }
                else {
                    val point = history[index]
                    item { SnapshotHeader(point) }
                    item { FolioMetrics("持仓成本（元）" to point.cost.investmentText(),
                        "持仓盈亏率" to point.percent, "持仓股票数" to point.count.investmentText(), changes = mapOf("持仓盈亏率" to point.pnlRatio)) }
                    if (index > 0 && point.valueChange != null) item {
                        InvestmentFact("快照记录的市值变动（元）", point.valueChange.investmentText(), investmentChangeColor(point.valueChange))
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
                item(key = "heading") { FolioHeading("估值走势", refresh) }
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
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for ((period, label) in listOf(30 to "近30天", 90 to "近90天", 0 to "全部")) {
                            ShadowFilterChip(selected = days == period, onClick = { days = period }, label = { Text(label) })
                        }
                    }
                    val points = visible.map { point -> point.day to when (series) {
                        "持仓成本" -> point.cost
                        "持仓盈亏率" -> point.pnlRatio?.movePointRight(2)
                        else -> point.marketValue
                    } }
                    DatedInvestmentChart(points, series, if (series == "持仓盈亏率") "%" else " 元")
                }
                item(key = "header") {
                    Text("估值记录 · ${visible.size} 份", style = MaterialTheme.typography.titleMedium)
                }
                items(visible.asReversed(), key = { it.day.toString() }) { point ->
                    ShadowCard(onClick = { selected = point.day.toString() }, padding = 14.dp) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(point.day.toString(), style = MaterialTheme.typography.titleSmall)
                            Text("市值 ${point.marketValue.investmentText()} 元", style = MaterialTheme.typography.bodyLarge)
                            Text("持仓盈亏率 ${point.percent}", style = MaterialTheme.typography.labelMedium, color = investmentChangeColor(point.pnlRatio))
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun SnapshotHeader(point: FoliantSnapshot) {
    FolioBanner("股票组合市值（元）", point.marketValue.investmentText(), listOf("估值日期 · ${point.day}"))
}

@Composable internal fun DatedInvestmentChart(points: List<Pair<LocalDate, BigDecimal?>>, label: String, unit: String) {
    val values = points.mapNotNull { it.second }
    if (values.isEmpty()) { Text("所选区间没有可绘制的${label}。"); return }
    val low = values.minOrNull()!!
    val high = values.maxOrNull()!!
    val span = high - low
    val first = points.first().first.toEpochDay()
    val last = points.last().first.toEpochDay()
    val color = Mark.Investment.ink
    val grid = MaterialTheme.colorScheme.outlineVariant
    val surface = MaterialTheme.colorScheme.surface
    val samples = remember(points) { points.mapNotNull { (day, value) -> value?.let { day to it } } }
    var selected by remember(samples, label) { mutableIntStateOf(-1) }
    val reading = samples.getOrNull(selected)?.let { (day, value) -> "$day · $label ${value.investmentText()}$unit" }
    fun step(direction: Int): Boolean {
        val next = if (selected < 0 && direction < 0) samples.lastIndex else selected + direction
        if (next !in samples.indices) return false
        selected = next
        return true
    }
    val hasGaps = points.any { it.second == null } || points.zipWithNext().any { (a, b) -> b.first.toEpochDay() - a.first.toEpochDay() > 1 }
    val gapNote = if (hasGaps) "未记录的日期留白。" else ""
    val description = "${label}趋势，${points.first().first} 至 ${points.last().first}，最低 ${low.investmentText()}${unit}，最高 ${high.investmentText()}${unit}。$gapNote"
    Text("区间最高 ${high.investmentText()}${unit}", style = MaterialTheme.typography.labelSmall)
    Canvas(Modifier.fillMaxWidth().height(120.dp).padding(4.dp).pointerInput(samples, first, last) {
        detectTapGestures { position ->
            val dayAtTap = first + (last - first) * (position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f).toDouble()
            selected = samples.indices.minBy { abs(samples[it].first.toEpochDay() - dayAtTap) }
        }
    }.onKeyEvent { event ->
        event.type == KeyEventType.KeyDown && when (event.key) {
            Key.DirectionLeft -> step(-1)
            Key.DirectionRight -> step(1)
            else -> false
        }
    }.focusable().semantics {
        contentDescription = description
        if (reading != null) stateDescription = reading
        customActions = buildList {
            if (selected != 0) add(CustomAccessibilityAction("上一个数据点") { step(-1) })
            if (selected < samples.lastIndex) add(CustomAccessibilityAction("下一个数据点") { step(1) })
        }
    }) {
        for (y in listOf(0f, size.height / 2, size.height))
            drawLine(grid, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
        var previous: Offset? = null
        var previousDay: Long? = null
        for (sample in points) {
            val day = sample.first.toEpochDay()
            val value = sample.second
            if (value == null) {
                previous = null
                continue
            }
            val x = if (first == last) .5f else (sample.first.toEpochDay() - first).toFloat() / (last - first)
            val y = if (span.signum() == 0) .5f else (high - value).divide(span, MathContext.DECIMAL64).toFloat()
            val pos = Offset(x * size.width, y * size.height)
            if (previousDay == day - 1) previous?.let { drawLine(color, it, pos, 2.dp.toPx(), StrokeCap.Round) }
            drawCircle(color, if (points.size <= 30) 2.7.dp.toPx() else 1.2.dp.toPx(), pos)
            if (samples.getOrNull(selected)?.first == sample.first) {
                drawLine(color.copy(alpha = .48f), Offset(pos.x, 0f), Offset(pos.x, size.height), 1.dp.toPx())
                drawCircle(color, 4.dp.toPx(), pos)
                drawCircle(surface, 2.dp.toPx(), pos)
            }
            previous = pos
            previousDay = day
        }
    }
    Text("区间最低 ${low.investmentText()}${unit}", style = MaterialTheme.typography.labelSmall)
    Text(reading ?: "点选图表查看当日数值", style = MaterialTheme.typography.labelMedium,
        color = if (reading == null) MaterialTheme.colorScheme.onSurfaceVariant else color)
    Text("${points.first().first} 至 ${points.last().first}", style = MaterialTheme.typography.bodySmall)
    if (hasGaps) Text(gapNote, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
