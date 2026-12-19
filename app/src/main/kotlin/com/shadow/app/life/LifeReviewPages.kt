package com.shadow.app.life

import com.shadow.app.ShadowFilterChip
import com.shadow.app.ShadowCard
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal fun domainLabels(row:JSONObject):String = row.getJSONArray("domains").let { a ->
    (0 until a.length()).mapNotNull { reviewDomains[a.getString(it)] }.joinToString("、")
}
internal fun limitations(row:JSONObject):List<String> = row.optJSONArray("limitations")?.let { a->List(a.length(),a::getString) }.orEmpty()
internal fun labValue(row:JSONObject)=listOfNotNull(row.getString("value").decimalText(),row.reviewText("unit")).joinToString(" ")
private fun episodeTime(stamp:String,zone:String):String =
    Instant.parse(stamp).atZone(ZoneId.of(zone)).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
internal fun pointTime(row:JSONObject,zone:String):String = episodeTime(row.getString("at"),zone)

internal fun episodeInterval(row: JSONObject): String {
    val zone = row.getString("time_zone")
    val start = row.reviewText("started_at")?.let { episodeTime(it,zone) } ?: row.getString("started_on")
    val end = row.reviewText("ended_at")?.let { episodeTime(it,zone) } ?: row.reviewText("ended_on") ?: "尚未结束"
    return "$start 至 $end"
}

internal fun episodeSummary(row: JSONObject): String {
    val end = row.reviewText("ended_on")
    val minutes = row.reviewText("duration_minutes")?.toDoubleOrNull()
    val points = row.reviewRows("points").sortedBy { Instant.parse(it.getString("at")) }
    val scores = points.mapNotNull { it.reviewText("severity")?.toIntOrNull() }
    return buildList {
        add(if (end == null) "进行中" else "已结束")
        if (minutes != null) add(if (minutes > 0 && minutes < 1) "不足 1 分钟" else "${minutes.toLong()} 分钟")
        else if (end != null) {
            val days = LocalDate.parse(end).toEpochDay() - LocalDate.parse(row.getString("started_on")).toEpochDay() + 1
            add("涉及 $days 个日期")
        }
        add("${points.size} 条进展")
        if (scores.isNotEmpty()) {
            add("最近评分 ${scores.last()}/10")
            add("最高 ${scores.max()}/10")
        }
    }.joinToString(" · ")
}
internal fun pointSummary(row:JSONObject)=listOfNotNull(row.reviewText("severity")?.let { "程度 $it/10" },row.reviewText("note")).joinToString(" · ")
internal fun outcome(value:String?)=when(value) { "completed"->"已完成"; "not_done"->"本人记录未完成";else->"尚未记录执行结果" }

@Composable internal fun ReviewFacts(row: JSONObject, other: JSONObject? = null) {
    val metrics=row.getJSONObject("metrics")
    val coverage=row.getJSONObject("coverage")
    val available = reviewDomains.filterKeys { metrics.has(it) || coverage.has(it) }
    var selected by rememberSaveable(row.optString("id")) { mutableStateOf(available.keys.firstOrNull()) }
    val domain = selected?.takeIf { it in available } ?: available.keys.firstOrNull()
    if (domain != null) {
        Text("各领域记录覆盖", style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((key, title) in available) {
                val covered = coverage.optJSONObject(key)
                val label = covered?.takeIf { key != "items" && it.has("days_recorded") && it.has("period_days") }
                    ?.let { "$title ${it.getInt("days_recorded")}/${it.getInt("period_days")} 天" } ?: title
                ShadowFilterChip(domain == key, { selected = key }, {
                    Column(Modifier.padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(label)
                        if (key != "items" && covered?.optInt("period_days") == 7) {
                            val recorded = covered.getInt("days_recorded").coerceIn(0, 7)
                            val mark = lifeDomainMark(key)
                            Row(Modifier.clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                repeat(7) { index ->
                                    Spacer(Modifier.size(5.dp).background(
                                        if (index < recorded) mark.ink else MaterialTheme.colorScheme.outlineVariant, CircleShape))
                                }
                            }
                        }
                    }
                })
            }
        }
        val fact = metrics.optJSONObject(domain)
        val c = coverage.optJSONObject(domain)
        val prior = other?.optJSONObject("metrics")?.optJSONObject(domain)
        val priorCoverage = other?.optJSONObject("coverage")?.optJSONObject(domain)
        val accent = lifeDomainMark(domain)
        ShadowCard(padding = 14.dp) {
            if (domain == "items") DataCaption("物品状态取自生成复盘时的记录")
            if (other == null) {
                c?.reviewText("records")?.let { DataCaption("本期记录 $it 条") }
                if (domain == "meals") fact?.reviewText("records")?.let { Text("共 $it 餐") }
            } else {
                val records = c?.reviewText("records") ?: "—"
                val old = priorCoverage?.reviewText("records") ?: "—"
                DataCaption("本期记录 $records 条 · 对照 $old 条")
                if (domain != "items") priorCoverage?.let {
                    DataCaption("对照期记录 ${it.optInt("days_recorded")} / ${it.optInt("period_days")} 天")
                }
            }
            if (domain == "money") {
                val current = fact?.reviewRows("totals").orEmpty().associateBy { it.getString("currency") }
                val previous = prior?.reviewRows("totals").orEmpty().associateBy { it.getString("currency") }
                val currencies = current.keys + previous.keys
                if (currencies.isEmpty()) DataCaption("区间内没有收支流水。")
                for (currency in currencies) {
                    val now = current[currency]
                    val old = previous[currency]
                    Text(currency, style = MaterialTheme.typography.titleMedium, color = accent.ink)
                    val amounts = linkedMapOf("net_spending" to "净支出", "net_cashflow" to "净现金流",
                        "gross_expense" to "支出", "refund" to "退款", "income" to "收入", "entries" to "笔数")
                    if (other == null) ValueFacts(amounts.mapNotNull { (key,label) ->
                        now?.reviewText(key)?.let { label to it.decimalText() }
                    }) { ledgerTone(it)?.ink }
                    else for ((key, label) in amounts) {
                        val value = now?.reviewText(key)
                        val before = old?.reviewText(key)
                        if (value != null || before != null) {
                            val change = amountChange(value, before)
                            Column {
                                Text("$label  ${value?.decimalText() ?: "无记录"}", color = ledgerTone(label)?.ink ?: MaterialTheme.colorScheme.onSurface,
                                    style = MaterialTheme.typography.titleMedium)
                                DataCaption("对照 ${before?.decimalText() ?: "无记录"}" + (change?.let { " · 差额 $it" } ?: ""))
                            }
                        }
                    }
                }
            } else {
                val measures = when (domain) {
                    "health" -> listOf("measurements" to "健康测量", "workouts" to "训练", "active_days" to "有记录天数", "day_coverage" to "记录覆盖率")
                    "meals" -> listOfNotNull(if (other != null) "records" to "餐食" else null, "recorded_days" to "有记录天数", "day_coverage" to "记录覆盖率")
                    "library" -> listOf("captured" to "收藏资料", "reading_activity" to "更新过阅读进度的资料")
                    else -> listOf("owned" to "持有", "gifted" to "送出", "returned" to "退回", "disposed" to "处置", "lost" to "遗失", "idle_owned" to "持有且未填启用日")
                }
                fun read(source: JSONObject?, key: String): String? {
                    val value = source?.reviewText(key) ?: source?.optJSONObject("by_state")?.reviewText(key) ?: return null
                    return if (key == "day_coverage") value.toBigDecimalOrNull()?.let {
                        it.movePointRight(2).stripTrailingZeros().toPlainString() + "%"
                    } else value
                }
                ValueFacts(measures.mapNotNull { (key, label) ->
                    val value = read(fact, key)
                    val before = read(prior, key)
                    if (value == null && before == null) null else
                        label to ((value ?: "无记录") + if (other == null) "" else "  ·  对照 ${before ?: "无记录"}")
                }) { accent.ink }
            }
            c?.reviewText("evidence_included")?.let {
                DataCaption("本期来源 $it 条" + (if (c.optBoolean("evidence_truncated")) "（部分）" else "") +
                    priorCoverage?.reviewText("evidence_included")?.let { count ->
                        " · 对照 $count 条" + if (priorCoverage.optBoolean("evidence_truncated")) "（部分）" else ""
                    }.orEmpty())
            }
        }
    }
    limitations(row).forEach { Text(it,style=MaterialTheme.typography.bodySmall) }
}
internal fun wellnessReadings(period: JSONObject): Map<String, String> = buildMap {
    put("餐食", "${period.getInt("meals")} 餐 · ${period.getInt("meal_days")} 天")
    put("平均体重", period.reviewText("average_weight_kg")?.let { "$it kg · ${period.getInt("weight_days")} 天" } ?: "未记录")
    put("日均睡眠", durationLabel(period.reviewText("average_sleep_minutes"))?.let { "$it · ${period.getInt("sleep_days")} 天" } ?: "未记录")
    put("训练", "${period.getInt("workout_sessions")} 次" + (period.reviewText("workout_minutes")?.let { " · 已知 $it 分钟" } ?: ""))
    for ((key, info) in dietNutrients) {
        val value = period.getJSONObject("nutrients").optJSONObject(key) ?: continue
        val mean = value.reviewText("average_on_complete_days") ?: continue
        put("${info.first}日均","$mean ${info.second} · 完整 ${value.getInt("complete_days")} 天 · ${value.getInt("estimated_items")} 项估算")
    }
}

@Composable internal fun WellnessComparison(current: JSONObject, previous: JSONObject) {
    val left = wellnessReadings(current)
    val right = wellnessReadings(previous)
    Text("本期 ${current.getString("from")} 至 ${current.getString("to")}", style = MaterialTheme.typography.titleSmall)
    Text("前一期 ${previous.getString("from")} 至 ${previous.getString("to")}", style = MaterialTheme.typography.bodyMedium)
    val groups = listOf("饮食", "体重", "睡眠", "训练")
    var selected by rememberSaveable { mutableStateOf(groups.first()) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (group in groups) ShadowFilterChip(selected == group, { selected = group }, { Text(group) })
    }
    val names = (left.keys + right.keys).filter {
        when (selected) {
            "体重" -> it == "平均体重"
            "睡眠" -> it == "日均睡眠"
            "训练" -> it == "训练"
            else -> it == "餐食" || it.endsWith("日均")
        }
    }
    for (name in names) {
        if (name != selected) Text(name, style = MaterialTheme.typography.titleMedium)
        LifeMetricGrid(listOf("本期" to (left[name] ?: "未记录"), "前一期" to (right[name] ?: "未记录")))
    }
}

internal data class AgendaBill(val id: String, val day: LocalDate)

internal fun agendaBill(row: JSONObject): AgendaBill? {
    val target = row.optJSONObject("target")?.takeIf { it.optString("kind") == "money_occurrence" } ?: return null
    val id = target.reviewText("id")?.let { runCatching { reviewId(it) }.getOrNull() } ?: return null
    // Finance looks up an occurrence by its original billing month even after a snooze.
    val origin = target.reviewText("original_due_on") ?: row.reviewText("due_on") ?: return null
    return runCatching { AgendaBill(id, LocalDate.parse(origin)) }.getOrNull()
}

internal fun agendaProject(row: JSONObject): DayRecordTarget? {
    val dest = row.optJSONObject("target") ?: return null
    val parent = dest.reviewText("project_id") ?: return null
    val project = DayRecordTarget("plans", "project", parent, null).takeIf { it.path != null } ?: return null
    val action = when (row.optString("source_kind")) {
        "project_action" -> row.reviewText("source_id")?.takeIf {
            dest.optString("kind") == "project" && dest.reviewText("id") == parent
        }
        // source_id identifies the habit, while primary_action points to this occurrence.
        "health_habit" -> row.optJSONObject("primary_action")?.takeIf {
            dest.optString("kind") == "health_habit" && it.optString("capability") == "life.save_action_item"
        }?.reviewText("target_id")
        else -> null
    } ?: return project
    return DayRecordTarget("plans", "action_completion", action, parent).takeIf { it.path != null } ?: project
}

@Composable internal fun WeekAgenda(store:LifeReviewStore,date:LocalDate,zone:ZoneId,open:(DayRecordTarget)->Unit,occurrence:(AgendaBill)->Unit) {
    var data by remember(store,date) { mutableStateOf<JSONObject?>(null) }
    var error by remember(store,date) { mutableStateOf<String?>(null) }
    var retries by remember { mutableIntStateOf(0) }
    LaunchedEffect(store,date,retries) {
        error=null
        try { data=store.agenda(date,zone) } catch(cancel:CancellationException){throw cancel}
        catch (e:Exception){ error=e.message ?: "周安排读取失败。" }
    }
    HorizontalDivider()
    Text("本周日程",style=MaterialTheme.typography.titleLarge)
    error?.let { JournalError(it) { retries++ } }
    data?.let {
        if(it.reviewRows("items").isEmpty()) Text("本周没有到期安排。")
        for((day, rows) in it.reviewRows("items").groupBy { entry -> entry.getString("due_on") }.toSortedMap()) {
            Text(day, style = MaterialTheme.typography.titleMedium)
            for (row in rows) {
            val state=when(row.getString("state")){
                "open","pending"->"待办";"completed","handled"->"已完成";"reminded"->"已提醒";"snoozed"->"已延后"
                "dismissed"->"已忽略";"cancelled"->"已取消";else->"不适用"
            }
            val bill = agendaBill(row)
            val navigate: (() -> Unit)? = if (bill != null) ({ occurrence(bill) })
                else agendaProject(row)?.let { dest -> { open(dest) } }
            val original = bill?.day?.takeUnless { it.toString() == day }?.let { "原定 $it" }
            ItineraryLine(null, state, row.getString("title"), original, navigate)
            }
        }
        if(it.optBoolean("truncated")) Text("本周日程超过 200 条，仅显示前 200 条。")
    }
}

@Composable internal fun WellnessDayEvidence(period:JSONObject,end:LocalDate,meals:(LocalDate)->Unit,open:(DayRecordTarget)->Unit){
    val dates=period.reviewRows("days")
    val labels=dates.associate {row->
        val date=row.getString("date")
        val coverage=listOfNotNull("餐".takeIf{row.getInt("meals")>0},"秤".takeIf{!row.isNull("weight")},
            "眠".takeIf{!row.isNull("sleep")},"练".takeIf{row.getJSONObject("workouts").getInt("sessions")>0}).joinToString("")
        date to listOf(date.takeLast(5),coverage).filter(String::isNotBlank).joinToString(" ")
    }
    if(labels.isEmpty())return
    var picked by androidx.compose.runtime.saveable.rememberSaveable(end.toString()){mutableStateOf(end.toString())}
    val current=dates.firstOrNull{it.getString("date")==picked} ?: dates.last()
    val date=LocalDate.parse(current.getString("date"))
    Text("按日核对",style=MaterialTheme.typography.titleMedium)
    val weeks = labels.entries.sortedBy { it.key }.chunked(7)
    val week = weeks.indexOfFirst { group -> group.any { it.key == date.toString() } }.coerceAtLeast(0)
    if (weeks.size > 1) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(enabled = week > 0, onClick = { picked = weeks[week - 1].last().key }) { Text("前 7 天") }
            TextButton(enabled = week < weeks.lastIndex, onClick = { picked = weeks[week + 1].first().key }) { Text("后 7 天") }
        }
    }
    InsightChoices(weeks[week].associate { it.key to it.value },date.toString(), inset = 0.dp){picked=it}
    val energy=current.getJSONObject("nutrients").getJSONObject("energy_kcal")
    ReviewRow("$date · ${current.getInt("meals")} 餐",nutrientSummary("energy_kcal",energy)){meals(date)}
    current.optJSONObject("weight")?.let{w->ReviewRow("当天体重 ${w.healthReadingText().orEmpty()}","查看原测量"){
        open(DayRecordTarget("health",w.getString("kind"),w.getString("id"),null))}}
    current.optJSONObject("sleep")?.let{sleep->ReviewRow(listOfNotNull("主睡眠", durationLabel(sleep.reviewText("minutes"))).joinToString(" "),"查看这晚的原始记录"){
        open(DayRecordTarget("health","sleep_session",sleep.getString("id"),null))}}
    val training=current.getJSONObject("workouts")
    Text("实际训练 ${training.getInt("sessions")} 次 · "+(training.reviewText("minutes")?.let{"已知 $it 分钟"} ?: "时长未记录"))
}
