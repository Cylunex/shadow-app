package com.shadow.app.life

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.shadow.app.Mark
import com.shadow.app.ShadowTone
import com.shadow.app.RecordAmount
import com.shadow.app.ShadowSplitRow
import com.shadow.app.localTimestampLabel
import org.json.JSONObject
import java.math.BigDecimal
import java.math.MathContext
import java.time.Instant
import java.time.ZoneId

internal fun PersonalAction.canOpenWithResults(values: Map<String, String>): Boolean {
    if (path == null) return false
    fun filled(key: String) = !values[key].isNullOrBlank()
    return when (capability) {
        "health.route_comparison" -> filled("route") != filled("workout_id")
        "travel.diary" -> filled("trip_id")
        "travel.rail_ticket" -> filled("trip_id") && filled("library_item_id")
        "money.consumption_sources" -> filled("record_id")
        "health.lab_results" -> fields.none { it.key == "left_id" } || filled("left_id") && filled("right_id")
        else -> true
    }
}

@Composable internal fun PersonalRecordReading(capability: String, row: JSONObject, zone: ZoneId, heading: Boolean = true) {
    val title = personalRowTitle(row)
    if (heading && capability != "travel.rail_ticket") Text(title, style = MaterialTheme.typography.titleLarge)
    val shown: Set<String> = when (capability) {
        "library.records" -> {
            val preview = row.optJSONObject("library_preview")
            val kind = preview?.reviewText("item_type")
            val type = libraryTypes.values.firstOrNull { kind in it.second.split(',') }?.first
            val meta = listOfNotNull(type, preview?.reviewText("source"), row.reviewText("happened_on")).joinToString(" · ")
            if (meta.isNotBlank()) DataCaption(meta)
            preview?.reviewText("excerpt")?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            emptySet()
        }
        "library.saved_filters" -> {
            row.reviewText("query")?.let { term ->
                Text("搜索条件", style = MaterialTheme.typography.labelMedium, color = Mark.Library.ink)
                SelectionContainer { Text(term, style = MaterialTheme.typography.bodyLarge) }
            }
            setOf("query")
        }
        "life.merchant_menu" -> {
            val evidence = row.reviewRows("evidence").mapNotNull {
                when (it.reviewText("kind")) {
                    "menu_photo" -> "菜单照片"
                    "meal_intake" -> "实际餐食"
                    "note" -> it.reviewText("note")
                    else -> null
                }
            }.distinct()
            if (evidence.isNotEmpty()) DataCaption("收录依据 · " + evidence.joinToString("、"))
            emptySet()
        }
        "travel.records", "health.records" -> {
            val meta = listOfNotNull(row.reviewText("kind")?.let(::recordKindTitle), row.reviewText("happened_on"),
                row.reviewText("supporting")).distinct().joinToString(" · ")
            if (meta.isNotEmpty()) DataCaption(meta)
            emptySet()
        }
        "money.reconcile_expenses" -> {
            val label = when (row.reviewText("basis")) {
                "same_time_amount" -> "同一时刻、同额"; "same_day_amount" -> "同一天、同额"; else -> null
            }
            if (label != null) DataCaption("$label · ${row.reviewRows("records").size} 笔")
            emptySet()
        }
        "travel.rail_ticket" -> {
            val from = row.reviewText("origin") ?: row.reviewText("station_from")
            val to = row.reviewText("destination") ?: row.reviewText("station_to")
            val service = row.reviewText("service_number")
            val fare = railTicketFareText(row)
            ShadowSplitRow(leading = {
                val name = service ?: if (title == "记录") "铁路确认单" else title
                Text(name, style = MaterialTheme.typography.headlineSmall, color = Mark.Travel.ink)
                if (service != null && title != service) DataCaption(title)
            }, trailing = if (fare == null) null else ({
                Text(fare, style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"))
                DataCaption("票面价格")
            }))
            if (from != null || to != null) {
                val line = MaterialTheme.colorScheme.outlineVariant
                Canvas(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp)) {
                    drawLine(line, Offset(0f, center.y), Offset(size.width, center.y), strokeWidth = 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())))
                }
                RailTicketRoute(from, to)
            }
            setOf("origin", "destination", "station_from", "station_to", "service_number", "printed_fare")
        }
        "travel.diary" -> {
            row.reviewText("body")?.let { SelectionContainer { Text(it, style = MaterialTheme.typography.bodyLarge) } }
            val references = row.reviewRows("refs").mapNotNull { it.reviewText("title") }
            if (references.isNotEmpty()) DataCaption("关联资料 · " + references.joinToString("、"))
            setOf("body")
        }
        "life.capture_workspace", "life.offline_day" -> {
            val start = row.reviewText("started_at")?.let { runCatching { Instant.parse(it) }.getOrNull() }
            val end = row.reviewText("ended_at")?.let { runCatching { Instant.parse(it) }.getOrNull() }
            if (start != null && end != null) {
                LifeTimeBand(start, end, zone, Mark.Library)
                setOf("started_at", "ended_at")
            } else emptySet()
        }
        "life.clips" -> {
            val start = row.reviewText("start_ms")?.toIntOrNull()
            val end = row.reviewText("end_ms")?.toIntOrNull()
            if (start != null && end != null && end > start) {
                Text("${clipTimestamp(start)} — ${clipTimestamp(end)}", style = MaterialTheme.typography.headlineSmall, color = Mark.Library.ink)
                DataCaption("原音内位置 · 时长 ${(end - start).toBigDecimal().movePointLeft(3).stripTrailingZeros().toPlainString()} 秒")
                setOf("start_ms", "end_ms")
            } else emptySet()
        }
        "money.return_cases" -> {
            val code = row.reviewText("currency")
            val expected = row.reviewText("expected_amount")
            val received = row.reviewText("received")
            val pending = row.reviewText("remaining")
            pending?.let { RecordAmount("待退款", it, Mark.Money, code) }
            val refunds = listOfNotNull(expected?.let { "预期退款" to listOfNotNull(it, code).joinToString(" ") },
                received?.let { "已分配到账" to listOfNotNull(it, code).joinToString(" ") })
            LifeMetricGrid(refunds, itemColors = refunds.map { if (it.first == "预期退款") ShadowTone.Blue.ink else ShadowTone.Green.ink })
            val goal = expected?.toBigDecimalOrNull()
            val actual = received?.toBigDecimalOrNull()
            if (goal != null && goal > BigDecimal.ZERO && actual != null) {
                LinearProgressIndicator(progress = { actual.divide(goal, MathContext.DECIMAL64).coerceIn(BigDecimal.ZERO, BigDecimal.ONE).toFloat() },
                    modifier = Modifier.fillMaxWidth(), color = when {
                        actual > goal -> ShadowTone.Orange.accent
                        actual.compareTo(goal) == 0 -> ShadowTone.Green.accent
                        else -> ShadowTone.Gold.accent
                    }, trackColor = MaterialTheme.colorScheme.outlineVariant, drawStopIndicator = {})
            }
            row.reviewText("returned_on")?.let { DataCaption("寄回日期 · $it") }
            setOf("currency", "remaining")
        }
        "health.lab_results" -> {
            row.reviewText("value")?.let { LabHeadline(row, listOfNotNull(it, row.reviewText("unit")).joinToString(" ")) }
            row.reviewText("reference")?.let { DataCaption("原报告参考范围 · $it") }
            row.reviewText("report_title")?.let {
                DataCaption(listOfNotNull(it, row.reviewText("page")?.let { page -> "第 ${page} 页" }).joinToString(" · "))
            }
            setOf("raw_name", "value", "unit", "reference", "report_title", "page")
        }
        "health.episodes" -> {
            row.reviewText("started_on")?.let { DataCaption(it + " 至 " + (row.reviewText("ended_on") ?: "尚未结束")) }
            val zoneId = row.reviewText("time_zone") ?: zone.id
            row.reviewRows("points").sortedBy { Instant.parse(it.getString("at")) }.forEach { point ->
                LabelValue(pointTime(point, zoneId), pointSummary(point))
            }
            setOf("started_on", "ended_on")
        }
        else -> emptySet()
    }
    PersonalRecordFacts(row, shown + listOfNotNull(personalTitleField(row)), recordZone(row.reviewText("time_zone"), zone))
}

private fun clipTimestamp(ms: Int): String = java.lang.String.format(java.util.Locale.ROOT, "%d:%02d.%03d", ms / 60000, ms / 1000 % 60, ms % 1000)

@Composable internal fun PersonalEvidenceLinks(capability: String, row: JSONObject, open: (DayRecordTarget) -> Unit) {
    val links = when (capability) {
        "money.reconcile_expenses" -> row.reviewRows("records").map { match ->
            val stamp = localTimestampLabel(match.reviewText("occurred_at"), recordZone(match.reviewText("time_zone")))
            val label = listOfNotNull(match.reviewText("counterparty") ?: "查看账目", stamp).joinToString(" · ")
            label to DayRecordTarget("money", "money_entry", match.getString("record_id"), null)
        }
        "health.evening_sleep" -> row.reviewRows("workouts").mapIndexed { index, workout ->
            "查看当天训练 ${index + 1}" to DayRecordTarget("health", "workout_session", workout.getString("id"), null)
        } + listOfNotNull(row.reviewText("sleep_id")?.let { "查看主睡眠" to DayRecordTarget("health", "sleep_session", it, null) })
        else -> emptyList()
    }
    links.forEach { (label, target) ->
        if (target.path != null) TextButton(onClick = { open(target) }) { Text(label) }
    }
}

private val recordLabels = mapOf(
    "date" to "日期","occurred_on" to "发生日期","local_day" to "当地日期","tested_on" to "检查日期","time_zone" to "时区",
    "started_at" to "开始","ended_at" to "结束","started_on" to "开始日期","ended_on" to "结束日期","query" to "筛选条件",
    "route" to "路线","session_type" to "运动类型","distance_km" to "距离（公里）","duration_seconds" to "时长（秒）",
    "start_ms" to "起点（毫秒）","end_ms" to "终点（毫秒）","quote" to "摘录","text" to "正文","body" to "小记",
    "raw_name" to "原始名称","raw_amount" to "原额","amount" to "金额","currency" to "币种","remaining" to "待退款",
    "merchant" to "商户","unit_price" to "单价","base_unit" to "单位","paid_amount" to "实付","line_amount" to "商品金额",
    "report_title" to "报告","page" to "页码","value" to "结果","unit" to "单位","reference" to "参考范围",
    "station_from" to "出发站","station_to" to "到达站","origin" to "出发地","destination" to "目的地",
    "service_number" to "班次","confirmation_code" to "确认码","printed_fare" to "票面价格","starts_at" to "出发时间",
    "wake_date" to "起床日","sleep_minutes" to "次晨睡眠","duration_minutes" to "用时（分钟）",
    "minutes_per_km" to "配速（分钟/公里）","heart_rate_avg" to "平均心率（次/分）","rpe" to "主观运动强度",
    "source_name" to "来源","external_id" to "外部编号","revision" to "修订","note" to "备注"
)
@Composable private fun RailTicketRoute(from: String?, to: String?) {
    if (from == null || to == null) {
        from?.let { RailTicketStation("出发站", it) }
        to?.let { RailTicketStation("到达站", it) }
        return
    }
    val measurer = rememberTextMeasurer()
    val stationStyle = MaterialTheme.typography.titleLarge
    val labelStyle = MaterialTheme.typography.labelMedium
    val arrowSize = 20.dp
    val gap = 12.dp
    val routeOverhead = with(LocalDensity.current) { arrowSize.roundToPx() + 2 * gap.roundToPx() }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stationWidth = (constraints.maxWidth - routeOverhead) / 2
        val horizontal = listOf("出发站" to labelStyle, "到达站" to labelStyle, from to stationStyle, to to stationStyle).all { (text, style) ->
            measurer.measure(text, style, softWrap = false, maxLines = 1).size.width <= stationWidth
        }
        val arrow: @Composable () -> Unit = {
            val rotation = when {
                horizontal -> 0f
                LocalLayoutDirection.current == LayoutDirection.Rtl -> -90f
                else -> 90f
            }
            Icon(Icons.AutoMirrored.Outlined.ArrowForward, contentDescription = "前往",
                modifier = Modifier.size(arrowSize).rotate(rotation), tint = Mark.Travel.ink)
        }
        if (horizontal) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap)) {
                RailTicketStation("出发站", from, Modifier.weight(1f))
                arrow()
                RailTicketStation("到达站", to, Modifier.weight(1f), Alignment.End)
            }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                RailTicketStation("出发站", from)
                arrow()
                RailTicketStation("到达站", to)
            }
        }
    }
}

@Composable private fun RailTicketStation(label: String, station: String, modifier: Modifier = Modifier, alignment: Alignment.Horizontal = Alignment.Start) {
    Column(modifier, horizontalAlignment = alignment, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        DataCaption(label)
        Text(station, style = MaterialTheme.typography.titleLarge)
    }
}

@Composable private fun PersonalRecordFacts(row: JSONObject, shown: Set<String>, zone: ZoneId) {
    val metrics = mutableListOf<Pair<String,String>>()
    val details = mutableListOf<Pair<String,String>>()
    val measured = setOf("value", "raw_amount", "amount", "remaining", "paid_amount", "line_amount", "unit_price", "distance_km", "duration_seconds",
        "duration_minutes", "heart_rate_avg", "minutes_per_km", "sleep_minutes", "rpe", "printed_fare", "origin", "destination")
    for ((key, label) in recordLabels) {
        if (key in shown) continue
        val value = row.opt(key)
        if (value !is Number && (value !is String || value.isBlank())) continue
        if (key in measured) {
            val unit = when (key) {
                "value" -> row.reviewText("unit")
                "amount", "remaining", "paid_amount", "line_amount" -> row.reviewText("currency")
                else -> null
            }
            val display = if (key == "sleep_minutes") durationLabel(value.toString()) ?: continue
                else listOfNotNull(value.toString(), unit).joinToString(" ")
            metrics += label to display
        } else {
            val display = when (key) {
                "started_at", "ended_at", "starts_at" -> localTimestampLabel(value.toString(), zone) ?: continue
                "session_type" -> trainingType(value.toString())
                else -> value.toString()
            }
            details += label to display
        }
    }
    row.optJSONArray("path")?.takeIf { it.length()>0 }?.let { path ->
        details += "位置" to List(path.length(), path::getString).joinToString(" › ")
    }
    row.reviewText("duration_basis")?.let { basis -> details += "用时口径" to (mapOf("elapsed" to "经过时间", "moving" to "移动时间", "unknown" to "未知")[basis] ?: basis) }
    row.reviewText("relation")?.let { relation -> details += "关联情况" to (mapOf("linked" to "已关联", "suspected_duplicate" to "疑似重复", "order_conflict" to "订单冲突")[relation] ?: relation) }
    row.reviewText("group")?.let { group -> details += "记录分组" to (mapOf("evening" to "晚间训练", "rest" to "休息日", "other" to "其他", "unknown" to "未知")[group] ?: group) }
    row.optJSONArray("workouts")?.let { metrics += "当天训练" to "${it.length()} 次" }
    row.reviewText("serving_amount")?.let { amount -> metrics += "每份" to listOfNotNull(amount, row.reviewText("serving_unit")).joinToString(" ") }
    row.reviewRows("matched").forEach { match -> match.reviewText("title")?.let { details += "对应预订" to it } }
    if (metrics.isNotEmpty()) LifeMetricGrid(metrics)
    details.forEach { (label, value) -> LabelValue(label, value) }
}
