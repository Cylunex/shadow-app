package com.shadow.app

import androidx.core.content.edit
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeJoin

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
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
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shadow.bot.ApiFailure
import org.json.JSONObject
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.text.NumberFormat
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import com.shadow.app.life.DataCaption

internal fun BigDecimal.investmentAmount(): String =
    NumberFormat.getNumberInstance(Locale.CHINA).apply {
        minimumFractionDigits = 2
        maximumFractionDigits = 2
        roundingMode = RoundingMode.HALF_UP
    }.format(this)

private fun BigDecimal?.snapshotAmount() = this?.investmentAmount() ?: "—"

private data class FoliantSnapshot(
    val day: LocalDate, val marketValue: BigDecimal?, val cost: BigDecimal?,
    val pnlRatio: BigDecimal?, val count: BigDecimal?, val valueChange: BigDecimal?, val quality: String, val flagged: Boolean,
) {
    val percentValue get() = pnlRatio?.movePointRight(2)
    val percent get() = percentValue?.signedInvestmentAmount()?.let { "$it%" } ?: "—"
}

private fun snapshotHistory(data: JSONObject): List<FoliantSnapshot> {
    require(data.getString("currency") == "CNY")
    val records = data.getJSONArray("records")
    return List(records.length()) { index ->
        val row = records.getJSONObject(index)
        FoliantSnapshot(LocalDate.parse(row.getString("snap_date")), row.folioNumber("total_mv"),
            row.folioNumber("total_cost"), row.folioNumber("pnl_pct"),
            row.folioNumber("n_stocks"), row.folioNumber("daily_mv_change"),
            listOfNotNull(
                row.folioNumber("quote_count")?.let { "行情 $it 只" },
                row.folioNumber("fallback_count")?.let { "回退 $it 只" },
                row.folioNumber("anomaly_count")?.let { "异常 $it 只" },
            ).joinToString(" · ").ifEmpty { "报价覆盖未提供" },
            row.optInt("anomaly_count") > 0 || row.optInt("fallback_count") > 0)
    }.associateBy { it.day }.values.sortedBy { it.day }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun FoliantPerformanceView(read: suspend (String, String) -> JSONObject, onDenied: (ApiFailure) -> Unit,
    onBack: (() -> Unit)? = null, revision: Int = 0) {
    val prefs = LocalFoliantPreferences.current
    var period by rememberSaveable { mutableIntStateOf(prefs?.getInt("days", 30) ?: 30) }
    var customEnd by rememberSaveable { mutableStateOf<LocalDate?>(null) }
    val choices = listOf("市值", "持仓成本", "持仓盈亏率")
    var series by rememberSaveable { mutableStateOf(prefs?.getString("series", null)?.takeIf { it in choices } ?: choices.first()) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val list = key(period, customEnd) { rememberLazyListState() }
    BackHandler(selected != null) { selected = null }
    val scroll = key(selected != null) { TopAppBarDefaults.pinnedScrollBehavior() }
    Column(Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection)) {
        FoliantReadPage("snapshots", read, onDenied, pullRefreshLabel = "刷新估值", revision = revision, header = { refresh, canRefresh ->
            val back = if (selected != null) { { selected = null } } else onBack
            InvestmentTopBar(back, title = if (selected != null) "单日估值" else "估值走势",
                backLabel = if (selected != null) "返回估值历史" else "返回", scrollBehavior = scroll,
                actions = { ShadowRefreshButton("刷新估值", canRefresh, refresh) })
        }) { data, _, _ ->
            val base = remember(data) { runCatching { snapshotHistory(data) }.getOrNull() }
            val through = customEnd?.takeIf { date ->
                !base.isNullOrEmpty() && data.optBoolean("truncated") && date.minusDays(period - 1L) < base.first().day
            }
            var retry by remember(through) { mutableIntStateOf(0) }
            val archive = key(retry) { datedHistory(data, through, "snapshots", read, onDenied) }
            val history = remember(archive.page, base) {
                if (through == null) base.orEmpty()
                else archive.page?.let { runCatching { snapshotHistory(it) }.getOrNull() }
            }
            if (base.isNullOrEmpty()) {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (base == null) item { Text("暂时无法解析这份估值记录。") }
                    else item { ShadowEmptyState(Mark.Investment, "还没有股票组合估值记录。") }
                }
            } else if (history == null) {
                Column(Modifier.padding(16.dp)) {
                    if (archive.page != null) DataCaption("暂时无法解析这份估值记录。")
                    else if (archive.error != null) DataCaption(archive.error)
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (archive.error != null || archive.page != null) TextButton(onClick = { retry++ }) { Text("重试") }
                    TextButton(onClick = { selected = null; customEnd = null; period = 30 }) { Text("返回最近 30 天") }
                }
            } else if (selected != null) {
                val index = history.indexOfFirst { it.day.toString() == selected }
                LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (index < 0) item { Text("所选日期已不在当前估值历史中。") }
                    else {
                        val point = history[index]
                        item { SnapshotHeader(point) }
                        item { DataCaption(point.quality) }
                        if (index > 0 && point.marketValue != null) {
                            history[index - 1].marketValue?.let { previous ->
                                item { InvestmentFact("市值差额（元）", (point.marketValue - previous).signedInvestmentAmount()) }
                            }
                        }
                        item {
                            ShadowCard(padding = 12.dp) {
                                FolioMetrics("持仓成本（元）" to point.cost.snapshotAmount(), "持仓盈亏率" to point.percent,
                                    "持仓股票数" to point.count.investmentText(), changes = mapOf("持仓盈亏率" to point.percentValue))
                            }
                        }
                        if (index > 0 && point.valueChange != null) item {
                            ShadowCard(padding = 14.dp) {
                                val change = point.valueChange
                                InvestmentFact("扣除净买卖后变动（元）",
                                    change.signedInvestmentAmount(), investmentChangeColor(change))
                                Text("${history[index - 1].day} 至 ${point.day}", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            } else {
                val latest = base.last().day
                val end = customEnd ?: latest
                val days = if (customEnd == null && period in listOf(180,365,730,1095))
                    calendarDays(latest, if (period == 180) 6 else period / 365 * 12) else period
                val from = when (days) {
                    0 -> base.first().day
                    -1 -> LocalDate.now(ZoneId.of("Asia/Shanghai")).withDayOfYear(1)
                    else -> end.minusDays(days - 1L)
                }
                val visible = remember(history, from, end) { history.filter { it.day in from..end } }
                LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item(key = "latest") {
                        if (days == -1 && from > latest) {
                            DataCaption("今年暂无估值记录，最近一次估值为 $latest")
                            SnapshotHeader(base.last())
                        } else visible.lastOrNull()?.let { SnapshotHeader(it) }
                    }
                    item(key = "range") {
                        var choosing by remember { mutableStateOf(false) }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("估值历史", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            Box {
                                TextButton(onClick = { choosing = true }) {
                                    Text(series); Icon(Icons.Outlined.ArrowDropDown, "选择趋势指标")
                                }
                                DropdownMenu(choosing, { choosing = false }) {
                                    choices.forEach { choice ->
                                        DropdownMenuItem(text = { Text(choice) }, onClick = {
                                            series = choice
                                            prefs?.edit { putString("series", choice) }
                                            choosing = false
                                        })
                                    }
                                }
                            }
                        }
                        TrendRangePicker(end, days, extra = mapOf(-1 to "今年以来", 0 to "全部"),
                            extraStart = minOf(from, end), presetEnd = latest) { date, n ->
                            val code = when (n) {
                                calendarDays(latest, 6) -> 180
                                calendarDays(latest, 12) -> 365
                                calendarDays(latest, 24) -> 730
                                calendarDays(latest, 36) -> 1095
                                in listOf(-1, 0, 7, 30, 90) -> n
                                else -> null
                            }
                            customEnd = date.takeUnless { it == latest && code != null }
                            period = if (customEnd == null) requireNotNull(code) else n
                            if (customEnd == null) prefs?.edit { putInt("days", period) }
                            selected = null
                        }
                        if (through == null && data.optBoolean("truncated", base.size >= 365) && from <= base.first().day)
                            DataCaption("服务返回的估值最早到 ${base.first().day}，更早记录未载入")
                        val points = remember(visible, series) {
                            visible.map { point -> point.day to when (series) {
                                "持仓成本" -> point.cost
                                "持仓盈亏率" -> point.percentValue
                                else -> point.marketValue
                            } }
                        }
                        val returns = series == "持仓盈亏率"
                        val flagged = remember(visible) { visible.filter { it.flagged }.mapTo(mutableSetOf()) { it.day } }
                        if (flagged.isNotEmpty()) DataCaption("橙圈标记含回退或异常报价的快照，共 ${flagged.size} 天")
                        DatedInvestmentChart(points, series, if (returns) "%" else " 元", showZero = returns, flagged = flagged, openDay = { selected = it.toString() }) {
                            if (returns) it.signedInvestmentAmount() else it.snapshotAmount()
                        }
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
                                    color = investmentChangeColor(point.percentValue))
                                val details = listOfNotNull(
                                    point.count?.let { "${it.investmentText()} 只股票" },
                                    point.quality,
                                    point.valueChange?.let { "扣除净买卖后变动 ${it.signedInvestmentAmount()} 元" },
                                )
                                if (details.isNotEmpty()) DataCaption(details.joinToString(" · "))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun SnapshotHeader(point: FoliantSnapshot) {
    FolioBanner("股票组合市值（元）", point.marketValue?.let { "¥" + it.investmentAmount() },
        listOf("估值日期 · ${point.day}"), emptyLabel = "暂无估值", emphasizedAmount = true)
}

internal const val MIN_TREND_POINTS = 4

/** Samples are chronological, with unavailable dates omitted. Prefer the earlier point on ties. */
internal fun nearestInvestmentSample(days: DoubleArray, target: Double): Int {
    require(days.isNotEmpty())
    val index = days.binarySearch(target)
    if (index >= 0) return index
    val right = -index - 1
    return when {
        right == 0 -> 0
        right == days.size -> days.lastIndex
        target - days[right - 1] <= days[right] - target -> right - 1
        else -> right
    }
}

@Composable internal fun DatedInvestmentChart(points: List<Pair<LocalDate, BigDecimal?>>, label: String, unit: String,
    showZero: Boolean = false, flagged: Set<LocalDate> = emptySet(), openDay: ((LocalDate) -> Unit)? = null, format: (BigDecimal) -> String = { it.investmentText() }) {
    val valid = remember(points) { points.indices.filter { points[it].second != null } }
    if (valid.isEmpty()) {
        DataCaption("所选区间暂无${label}记录")
        return
    }
    if (valid.size < MIN_TREND_POINTS) {
        DataCaption("记录不足，暂不绘图")
        return
    }
    var selection by rememberSaveable(points, label) { mutableIntStateOf(valid.lastIndex) }
    val selected = selection.coerceIn(valid.indices)
    var zoomed by rememberSaveable(points, label) { mutableStateOf(false) }
    val window = trendWindow(valid.size, selected, zoomed)
    // Slice by observed values but retain all missing records inside the window for dashed gaps.
    val visible = remember(points, window) {
        if (window == valid.indices) points else points.subList(valid[window.first], valid[window.last] + 1)
    }
    val samples = remember(visible) { visible.mapNotNull { (day, value) -> value?.let { day to it } } }
    val low = remember(samples) { samples.minOf { it.second } }
    val high = remember(samples) { samples.maxOf { it.second } }
    val floor = if (showZero) minOf(low, BigDecimal.ZERO) else low
    val ceiling = if (showZero) maxOf(high, BigDecimal.ZERO) else high
    val span = ceiling - floor
    val first = visible.first().first
    val last = visible.last().first
    val days = last.toEpochDay() - first.toEpochDay()
    val sampleDays = remember(samples) { DoubleArray(samples.size) { samples[it].first.toEpochDay().toDouble() } }
    fun normalizedY(amount: BigDecimal): Float {
        val fraction = if (span.signum() == 0) .5f else (ceiling - amount).divide(span, MathContext.DECIMAL64).toFloat()
        return .12f + .76f * fraction
    }
    // Scrubbing changes the selection, not the high-precision scale or the trading-day gaps.
    val coordinates = remember(visible, floor, ceiling) {
        val start = first.toEpochDay()
        visible.map { (date, amount) -> amount?.let {
            val x = if (days == 0L) .5f else (date.toEpochDay() - start).toFloat() / days
            Offset(x, normalizedY(it))
        } }
    }
    val zero = remember(floor, ceiling, showZero) { if (showZero) normalizedY(BigDecimal.ZERO) else null }
    val observed = remember(visible) { visible.indices.filter { visible[it].second != null } }
    val (segments, bridges) = remember(visible) {
        // The response has no trading calendar. Only a returned date with a missing value confirms a gap.
        observed.zipWithNext().partition { (left, right) -> right == left + 1 }
    }
    val hasBlankEdges = first != samples.first().first || last != samples.last().first
    val gapNote = when {
        bridges.isNotEmpty() -> "虚线跨过该指标无数值的记录"
        hasBlankEdges -> "该指标无数值的首尾记录留白"
        else -> null
    }
    val warning = com.shadow.app.ShadowTone.Gold.ink
    val color = Mark.Investment.accent
    val grid = MaterialTheme.colorScheme.outlineVariant
    val surface = MaterialTheme.colorScheme.surface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val axisText = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
    val density = LocalDensity.current
    val axisHeight = with(density) { axisText.lineHeight.toDp() }
    val measure = rememberTextMeasurer()
    val axisLabels = remember(floor, ceiling, unit, format) {
        val values = if (span.signum() == 0) listOf(floor) else listOf(ceiling, (ceiling + floor).divide(BigDecimal(2)), floor)
        val labels = values.map { (if (unit == " 元" && it.abs() >= BigDecimal(10_000)) it.compactInvestmentAmount() else format(it)) + unit }
        // Small price changes can disappear when all three ticks round to the same number of 万 or 亿.
        if (labels.distinct().size == labels.size) labels else values.map { format(it) + unit }
    }
    val desiredGutter = remember(axisLabels, measure, axisText, density) {
        with(density) {
            (axisLabels.maxOfOrNull { measure.measure(it, axisText, maxLines = 1, softWrap = false).size.width } ?: 0).toDp()
        }
    }
    var dragging by remember(samples, label) { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val zeroLine = MaterialTheme.colorScheme.outline
    val positive = investmentDirectionColor(1)
    val negative = investmentDirectionColor(-1)
    val neutral = investmentDirectionColor(0)
    fun pointInk(amount: BigDecimal) = if (!showZero) color else when (amount.roundedChange().signum()) {
        1 -> positive
        -1 -> negative
        else -> neutral
    }
    val pointColors = remember(visible, showZero, color, positive, negative, neutral) {
        visible.map { it.second?.let(::pointInk) }
    }
    val localIndex = selected - window.first
    val (day, value) = samples[localIndex]
    val formattedValue = format(value) + unit
    val reading = "$day · $label $formattedValue"
    fun select(next: Int): Boolean {
        if (next !in valid.indices || next == selection) return false
        selection = next
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        return true
    }
    fun step(direction: Int) = select(selected + direction)
    fun scrub(x: Float, width: Float, inset: Float) {
        val fraction = ((x - inset) / (width - 2 * inset).coerceAtLeast(1f)).coerceIn(0f, 1f)
        val target = first.toEpochDay() + days * fraction.toDouble()
        select(window.first + nearestInvestmentSample(sampleDays, target))
    }
    val description = "${label}趋势，$first 至 $last，最低 ${format(low)}$unit，最高 ${format(high)}$unit。" +
        gapNote?.let { "$it。" }.orEmpty()
    ShadowCard(padding = 14.dp) {
        if (openDay != null) TextButton(onClick = { openDay(day) }) { Text("查看 $day 估值") }
        val header: @Composable () -> Unit = {
            FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Column {
                    Text("${day.year} 年", style = axisText, color = muted)
                    Text("${day.monthValue}月${day.dayOfMonth}日", style = MaterialTheme.typography.titleMedium)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(label, style = axisText, color = muted)
                    Text(formattedValue, style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                        color = if (showZero) pointInk(value) else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
        if (valid.size > TREND_ZOOM_THRESHOLD) {
            TrendNavigator("数据点", selected > 0, selected < valid.lastIndex, { step(it) }, header)
            TrendZoomControl(window, valid.size) { zoomed = !zoomed }
        } else header()
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val gutter = if (desiredGutter <= maxWidth * .38f) desiredGutter else 0.dp
            val chartHeight = 160.dp
            val inset = 6.dp
            Canvas(Modifier.fillMaxWidth().height(chartHeight + axisHeight * 2).padding(start = gutter)
                .pointerInput(samples, label, first, days, haptics, gutter, window) {
                detectTapGestures { position -> scrub(position.x, size.width.toFloat(), inset.toPx()) }
            }.pointerInput(samples, label, first, days, haptics, gutter, window) {
                detectHorizontalDragGestures(
                    onDragStart = {
                        dragging = true
                        scrub(it.x, size.width.toFloat(), inset.toPx())
                    },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        scrub(change.position.x, size.width.toFloat(), inset.toPx())
                    },
                )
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
                    if (selected < valid.lastIndex) add(CustomAccessibilityAction("下一个数据点") { step(1) })
                }
            }) {
                val plotLeft = inset.toPx()
                val plotRight = size.width - plotLeft
                val top = axisHeight.toPx()
                val bottom = size.height - top
                val plotHeight = bottom - top
                val zeroY = zero?.let { top + it * plotHeight }
                val positions = coordinates.map { point -> point?.let {
                    Offset(plotLeft + it.x * (plotRight - plotLeft), top + it.y * plotHeight)
                } }
                for (fraction in listOf(.12f, .5f, .88f)) {
                    val y = top + plotHeight * fraction
                    drawLine(grid, Offset(plotLeft, y), Offset(plotRight, y), .65.dp.toPx())
                }
                val line = Path()
                var lastIndex = -1
                for ((a, b) in segments) {
                    val left = requireNotNull(positions[a])
                    val right = requireNotNull(positions[b])
                    if (a != lastIndex) line.moveTo(left.x, left.y)
                    line.lineTo(right.x, right.y)
                    lastIndex = b
                }
                val crowded = samples.size * 8.dp.toPx() > plotRight - plotLeft
                val stroke = Stroke(width = if (crowded) 1.6.dp.toPx() else 2.5.dp.toPx(),
                    cap = StrokeCap.Round, join = StrokeJoin.Round)
                val lineInk = if (zeroY == null) SolidColor(color) else {
                    val split = (zeroY / size.height).coerceIn(0f, 1f)
                    // Duplicate stops create a hard switch at the zero line.
                    Brush.verticalGradient(0f to positive, split to positive, split to negative, 1f to negative)
                }
                drawPath(line, lineInk, style = stroke)
                if (zeroY != null) {
                    drawLine(zeroLine, Offset(plotLeft, zeroY), Offset(plotRight, zeroY), 1.dp.toPx())
                    for ((a, b) in segments) {
                        if (positions[a]?.y == zeroY && positions[b]?.y == zeroY) {
                            drawLine(neutral, requireNotNull(positions[a]), requireNotNull(positions[b]), stroke.width, cap = StrokeCap.Round)
                        }
                    }
                }
                val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
                for ((a, b) in bridges) {
                    val start = requireNotNull(positions[a])
                    val end = requireNotNull(positions[b])
                    val ink = if (start.y == zeroY && end.y == zeroY) SolidColor(neutral) else lineInk
                    drawLine(ink, start, end, 1.5.dp.toPx(), pathEffect = dash)
                }
                // Keep every price in the path and hit test. Draw the selection last so a nearby dot cannot cover it.
                for ((i, index) in observed.withIndex()) {
                    val position = requireNotNull(positions[index])
                    val left = observed.getOrNull(i - 1)?.let { position.x - requireNotNull(positions[it]).x } ?: size.width
                    val right = observed.getOrNull(i + 1)?.let { requireNotNull(positions[it]).x - position.x } ?: size.width
                    if (visible[index].first in flagged) {
                        drawCircle(warning, 7.dp.toPx(), position, style = androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx()))
                    }
                    if (minOf(left, right) >= 9.dp.toPx()) {
                        drawCircle(requireNotNull(pointColors[index]), 2.8.dp.toPx(), position)
                    }
                }
                val index = observed[localIndex]
                val position = requireNotNull(positions[index])
                val dot = requireNotNull(pointColors[index])
                drawLine(dot, Offset(position.x, top), Offset(position.x, bottom), 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx())))
                drawCircle(surface, 6.dp.toPx(), position)
                drawCircle(dot, 4.8.dp.toPx(), position)
                drawCircle(surface, 2.4.dp.toPx(), position)
            }
            if (gutter == 0.dp) {
                // Wide labels use the top and bottom margins instead of truncating their significant digits.
                Text(axisLabels.first(), Modifier.align(Alignment.TopStart), style = axisText, color = muted)
                if (axisLabels.size > 1) Text(axisLabels.last(), Modifier.align(Alignment.BottomStart), style = axisText, color = muted)
            } else {
                val tickOffset = axisHeight / 2 + chartHeight * .12f
                val ticks = listOf(Alignment.TopStart to tickOffset, Alignment.CenterStart to 0.dp, Alignment.BottomStart to -tickOffset)
                val labelPositions = if (axisLabels.size == 1) listOf(ticks[1]) else ticks
                for ((value, tick) in axisLabels.zip(labelPositions)) {
                    Text(value, Modifier.align(tick.first).offset(y = tick.second).width(gutter), style = axisText, color = muted)
                }
            }
            if (dragging && days > 0) {
                val caption = "${day.monthValue}/${day.dayOfMonth}  $formattedValue"
                val textWidth = with(density) { measure.measure(caption, axisText, maxLines = 1, softWrap = false).size.width.toDp() }
                val width = minOf(textWidth + 18.dp, maxWidth)
                val fraction = (day.toEpochDay() - first.toEpochDay()).toFloat() / days
                val x = gutter + inset + (maxWidth - gutter - inset * 2) * fraction
                val left = (x - width / 2).coerceIn(0.dp, maxWidth - width)
                Surface(Modifier.offset(x = left, y = axisHeight).width(width), shape = MaterialTheme.shapes.small,
                    tonalElevation = 4.dp, shadowElevation = 2.dp) {
                    Text(caption, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = axisText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (first != last) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val gutter = if (desiredGutter <= maxWidth * .38f) desiredGutter else 0.dp
                Box(Modifier.fillMaxWidth().padding(start = gutter + 6.dp, end = 6.dp)) {
                    TrendDates(first, last, dense = true)
                }
            }
        }
        if (showZero) {
            Text("参考线 · 0$unit", style = axisText, color = muted)
            if (low != floor || high != ceiling) {
                Text("区间高 ${format(high)}$unit · 低 ${format(low)}$unit", style = axisText, color = muted)
            }
        }
        if (gapNote != null) Text(gapNote, style = axisText, color = muted)
    }
}
