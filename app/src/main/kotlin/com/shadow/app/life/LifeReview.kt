package com.shadow.app.life

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

internal enum class LifeReviewSection(val title: String, val card: String? = null) {
    Reviews("生活复盘", "life.review"), Wellness("饮食与健康复盘"), Weekly("每周行动"),
    Intervals("间隔事项", "life.interval_event"), Labs("体检指标", "life.lab_result"),
    Episodes("不适记录", "life.health_episode"), Recovery("晨起恢复"), Evening("训练与次晨睡眠"), Private("私密周期")
}

internal enum class ReviewEdit(val title: String, val capability: String, val resource: String) {
    Review("生成复盘","life.generate_review","life_review"),
    Week("填写每周行动","agent.set_intention","agent_intention"),
    Event("编辑间隔事项","life.save_interval_event","interval_event"),
    Occurrence("记录一次发生","life.record_occurrence","interval_occurrence"),
    Lab("填写体检指标","health.save_lab_result","lab_observation"),
    Episode("填写不适记录","health.save_episode","symptom_episode"),
    Rest("标记休息日","health.set_rest_day","workout_rest_day"),
    Morning("填写晨起感受","health.save_morning_checkin","health_raw")
}

internal val reviewDomains = linkedMapOf("meals" to "餐食","health" to "健康","money" to "收支","items" to "物品","library" to "资料")
internal fun reviewMonday(day: LocalDate): LocalDate = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
internal fun JSONObject.reviewRows(key: String): List<JSONObject> = optJSONArray(key)?.let { a -> List(a.length(),a::getJSONObject) }.orEmpty()
internal fun reviewId(value: String): String = value.also { require(it.matches(Regex("[a-z][a-z0-9_]{7,127}"))) { "记录编号无效。" } }
internal fun JSONObject.reviewText(key: String): String? = if (isNull(key)) null else optString(key).trim().takeIf(String::isNotEmpty)
private fun JSONObject.keep(source: JSONObject, vararg keys: String) {
    for (key in keys) if (!source.isNull(key)) put(key,source.get(key))
}
internal fun reviewDraft(edit: ReviewEdit, base: JSONObject?, day: LocalDate, zone: ZoneId): JSONObject {
    val d = JSONObject().put("time_zone",zone.id)
    val row = base ?: JSONObject()
    when (edit) {
        ReviewEdit.Review -> {
            d.put("from_on",day.minusDays(6).toString()).put("to_on",day.toString()).put("domains",JSONArray(reviewDomains.keys.toList()))
            d.keep(row,"from_on","to_on","time_zone","domains")
        }
        ReviewEdit.Week -> {
            val start = reviewMonday(day)
            d.put("valid_from",start.toString()).put("valid_to_exclusive",start.plusWeeks(1).toString()).put("key","wellness.week.$start")
            d.keep(row,"statement","goal_outcome","state","category","minutes","amount","currency","project_ref")
        }
        ReviewEdit.Event -> {
            d.keep(row,"name","archived","remind_after_days")
            row.optJSONObject("cadence_summary")?.let { summary ->
                val days = summary.optInt("median")
                if (summary.optInt("days") >= 3 && days in 1..3650) d.put("typical_days",days)
            }
        }
        ReviewEdit.Occurrence -> {
            d.put("event_id",row.getString("event_id")).put("occurred_on",day.toString())
            d.keep(row,"occurred_on","occurred_at","time_zone","source_kind","source_id","note")
        }
        ReviewEdit.Lab -> { d.put("tested_on",day.toString()).put("page",1); d.keep(row,"report_id","report_revision","report_title","page","tested_on","raw_name","value","unit","reference") }
        ReviewEdit.Episode -> {
            d.put("started_on",day.toString()).put("points",JSONArray())
            d.keep(row,"title","started_on","started_at","ended_on","ended_at","time_zone","points","note")
        }
        ReviewEdit.Rest -> {
            d.put("occurred_on",row.getString("date")).put("is_rest",row.getBoolean("is_rest"))
            if(!row.isNull("rest_revision"))d.put("expected_revision",row.getInt("rest_revision"))
        }
        ReviewEdit.Morning -> {
            d.put("wake_date",row.reviewText("wake_date") ?: day.toString())
            row.optJSONObject("checkin")?.let { d.keep(it,"energy_level","sleep_quality","notes"); d.put("expected_revision",it.getInt("revision")) }
        }
    }
    if (edit != ReviewEdit.Morning && row.has("revision") && row.has("id")) {
        d.put("id",reviewId(row.getString("id"))).put("expected_revision",row.getInt("revision"))
    }
    return d
}

internal fun reviewCommand(edit: ReviewEdit, d: JSONObject, now: Instant = Instant.now()): JournalCommand {
    val v = JSONObject()
    fun field(key: String, label: String, max: Int, required: Boolean = true): String? {
        val text = d.reviewText(key)
        require(!required || text != null) { "请填写$label。" }
        require(text == null || text.length <= max) { "${label}最多 $max 字。" }
        if (text != null) v.put(key,text)
        return text
    }
    fun date(key: String, label: String, required: Boolean = true): LocalDate? {
        val value = field(key,label,10,required) ?: return null
        return runCatching { LocalDate.parse(value) }.getOrNull() ?: error("${label}请按年-月-日填写。")
    }
    val zone = ZoneId.of(d.getString("time_zone"))
    fun time(key:String, day: LocalDate?, label:String): Instant? {
        val text = d.reviewText(key) ?: return null
        val instant = runCatching { Instant.parse(text) }.getOrNull()
            ?: runCatching { LocalDateTime.parse(text).atZone(zone).toInstant() }.getOrNull()
            ?: error("${label}请输入本地日期和时间，例如 2026-11-30T08:30。")
        require(instant.atZone(zone).toLocalDate() == day) { "${label}与日期不一致。" }
        v.put(key,instant.toString())
        return instant
    }
    when (edit) {
        ReviewEdit.Review -> {
            val from = requireNotNull(date("from_on","开始日期"))
            val to = requireNotNull(date("to_on","结束日期"))
            require(!to.isBefore(from) && to <= from.plusDays(365)) { "复盘范围须为 1 到 366 天。" }
            val domains = d.getJSONArray("domains").let { a -> List(a.length(),a::getString) }
            require(domains.isNotEmpty() && domains.distinct() == domains && domains.all(reviewDomains::containsKey)) { "请至少选择一个复盘领域。" }
            v.put("domains",JSONArray(domains)).put("time_zone",zone.id)
        }
        ReviewEdit.Week -> {
            val start = requireNotNull(date("valid_from","周一日期"))
            require(reviewMonday(start) == start && d.getString("key") == "wellness.week.$start")
            v.put("key",d.getString("key")).put("valid_to_exclusive",start.plusWeeks(1).toString()).put("scope","health")
                .put("kind","goal").put("category",d.reviewText("category") ?: "goal").put("assertion","explicit")
                .put("state",d.reviewText("state") ?: "active").put("goal_outcome",d.reviewText("goal_outcome") ?: JSONObject.NULL)
            field("statement","周行动",2000)
            v.keep(d,"project_ref","minutes","amount","currency")
            if (d.has("id")) v.put("reason","本人更新每周行动")
        }
        ReviewEdit.Event -> {
            field("name","事项名称",160)
            v.put("archived",d.optBoolean("archived"))
            if (d.has("remind_after_days")) {
                val days = d.reviewText("remind_after_days")?.let {
                    it.toIntOrNull()?.takeIf { value -> value in 1..3650 } ?: error("提醒间隔须为 1 至 3650 天。")
                }
                v.put("remind_after_days",days ?: JSONObject.NULL)
            }
        }
        ReviewEdit.Occurrence -> {
            v.put("event_id",reviewId(d.getString("event_id"))).put("time_zone",zone.id)
            if (d.has("source_kind")) v.keep(d,"source_kind","source_id")
            else { val on=date("occurred_on","发生日期"); time("occurred_at",on,"发生时刻") }
            field("note","备注",1000,false)
        }
        ReviewEdit.Lab -> {
            val report = d.reviewText("report_id") ?: error("请选择报告原件。")
            v.put("report_id",reviewId(report)).put("report_revision",d.getInt("report_revision"))
            val page = d.reviewText("page")?.toIntOrNull()
            require(page != null && page > 0) { "原件页码须为正整数。" }
            v.put("page",page)
            date("tested_on","检验日期"); field("raw_name","原指标名",200); field("value","原报告结果",200)
            field("unit","原单位",200,false); field("reference","参考范围",200,false)
        }
        ReviewEdit.Episode -> {
            field("title","不适名称",200); field("note","备注",4000,false)
            val start = requireNotNull(date("started_on","开始日期"))
            val end = date("ended_on","结束日期",false)
            val startAt = time("started_at",start,"开始时刻")
            val endAt = time("ended_at",end,"结束时刻")
            require((end == null || end >= start) && (endAt == null || startAt == null || endAt >= startAt)) { "结束时间早于开始时间。" }
            val points = d.reviewRows("points")
            require(points.size <= 100) { "每条记录最多可记 100 个进展。" }
            for (p in points) {
                val at = Instant.parse(p.getString("at"))
                val on = at.atZone(zone).toLocalDate()
                require(on >= start && (end == null || on <= end) && (startAt == null || at >= startAt) && (endAt == null || at <= endAt)) { "进展时间不在这次不适的区间内。" }
            }
            v.put("points",JSONArray(points)).put("time_zone",zone.id)
        }
        ReviewEdit.Rest -> {
            date("occurred_on","休息日期")
            v.put("time_zone",zone.id).put("is_rest",d.getBoolean("is_rest"))
        }
        ReviewEdit.Morning -> {
            date("wake_date","起床日期")
            v.put("time_zone",zone.id).put("filled_at",now.toString())
            for (key in listOf("energy_level","sleep_quality")) {
                val value = d.reviewText(key)
                val score = value?.toIntOrNull()
                require(value == null || score != null && score in 0..10) { "评分须为 0 到 10 的整数。" }
                v.put(key,score ?: JSONObject.NULL)
            }
            val note = field("notes","晨起感受",2000,false)
            v.put("notes",note ?: JSONObject.NULL)
            require(listOf("energy_level","sleep_quality","notes").any { !v.isNull(it) }) { "请填一项评分或晨起感受。" }
        }
    }
    d.reviewText("id")?.let { v.put(when(edit) { ReviewEdit.Review -> "review_id"; ReviewEdit.Event -> "event_id"; ReviewEdit.Occurrence -> "occurrence_id"; else -> "id" },reviewId(it)) }
    v.keep(d,"expected_revision")
    return JournalCommand(edit.capability,v)
}

internal fun episodePoint(localTime: String, zone: ZoneId, score: String, note: String, original: String? = null): JSONObject {
    val local = runCatching { LocalDateTime.parse(localTime.trim()) }.getOrNull() ?: error("请填写进展的本地日期和时间。")
    val text = note.trim()
    val number = score.trim().toIntOrNull()
    require(score.isBlank() || number != null && number in 0..10) { "程度须为 0 到 10 的整数。" }
    require(number != null || text.isNotBlank()) { "请记录程度或进展说明。" }
    require(text.length <= 200) { "进展说明最多 200 字。" }
    val offsets = zone.rules.getValidOffsets(local)
    require(offsets.isNotEmpty()) { "这个本地时刻不存在，请检查进展时间。" }
    val at = original?.takeIf { Instant.parse(it).atZone(zone).toLocalDateTime().withSecond(0).withNano(0) == local }
        ?: local.toInstant(offsets.first()).toString()
    return JSONObject().put("at",at).apply {
        if (number != null) put("severity",number)
        if (text.isNotEmpty()) put("note",text)
    }
}

internal fun morningAverages(rows: List<JSONObject>, end: java.time.LocalDate): List<String> {
    val dated = rows.groupBy { end.toEpochDay() - java.time.LocalDate.parse(it.getString("wake_date")).toEpochDay() }
    fun summary(label: String, ages: LongRange): String? {
        val days = ages.flatMap { dated[it].orEmpty() }
        val sleep = days.mapNotNull { it.optJSONObject("sleep")?.reviewText("minutes")?.toIntOrNull() }
        fun score(key: String, name: String): String? {
            val scores = days.mapNotNull { it.optJSONObject("checkin")?.reviewText(key)?.toIntOrNull() }
            if (scores.isEmpty()) return null
            return "$name ${String.format(java.util.Locale.ROOT,"%.1f",scores.average())}（${scores.size} 天）"
        }
        val values = listOfNotNull(
            if (sleep.isEmpty()) null else "睡眠 ${durationLabel(sleep.average().toString())}（${sleep.size} 天）",
            score("energy_level","精力"), score("sleep_quality","睡眠质量")
        )
        return if (values.isEmpty()) null else "$label · ${values.joinToString(" · ")}"
    }
    val all = summary("14 天", 0L..13L) ?: return emptyList()
    return listOf(all, summary("近 7 天", 0L..6L) ?: "近 7 天 · 无数据", summary("前 7 天", 7L..13L) ?: "前 7 天 · 无数据")
}
