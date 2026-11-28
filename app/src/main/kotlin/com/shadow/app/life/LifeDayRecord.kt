package com.shadow.app.life

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val recordIdPattern = Regex("[a-z][a-z0-9_]{7,127}")
private val healthKinds = setOf("measurement", "observation", "daily_wellbeing", "sleep_session", "workout_session", "daily_activity", "habit_log")

internal data class DayRecordTarget(val domain: String, val kind: String, val id: String, val parentId: String?) {
    val path: String? get() {
        if (!recordIdPattern.matches(id) || parentId != null && !recordIdPattern.matches(parentId)) return null
        return when (domain) {
            "meals" -> if (kind == "meal") "/api/life/records/$id?sections=meal" else null
            "money" -> when (kind) {
                "money_entry" -> "/api/life/records/$id?sections=money"
                "purchase" -> "/api/life/records/$id?sections=purchase"
                else -> null
            }
            "health" -> if (kind in healthKinds) "/api/health/records/$id" else null
            "travel" -> when (kind) {
                "trip" -> "/api/travel/trips/$id"
                "visit", "reservation", "trip_segment" -> parentId?.let { "/api/travel/trips/$it" }
                else -> null
            }
            "library" -> if (kind == "activity_capture") "/api/life/activities/$id" else null
            "items" -> when (kind) {
                "owned_item" -> "/api/life/owned-items?id=$id&limit=1"
                "owned_item_event" -> parentId?.let { "/api/life/owned-items?id=$it&limit=1" }
                else -> null
            }
            "plans" -> when (kind) {
                "project" -> "/api/life/projects?id=$id&limit=1"
                "action_completion" -> parentId?.let { "/api/life/projects?id=$it&limit=1" }
                else -> null
            }
            else -> null
        }
    }
}

internal data class DayRecordDetail(
    val title: String, val fields: List<Pair<String, String>>, val mealDate: LocalDate? = null,
)

private fun JSONObject.field(key: String): String? = if (isNull(key)) null else getString(key).takeIf(String::isNotBlank)
private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)
private fun JSONObject.requireRow(key: String, id: String?) = getJSONArray(key).objects().singleOrNull { it.field("id") == id }
    ?: error("当前账号已无法查看这条记录。")

private val valueNames = mapOf(
    "expense" to "支出", "income" to "收入", "refund" to "退款", "weight" to "体重", "body_fat" to "体脂率",
    "steps" to "步数", "heart_rate" to "心率", "sleep_duration" to "睡眠时长", "temperature" to "体温",
    "owned" to "持有", "gifted" to "已赠送", "returned" to "已退货", "disposed" to "已处置", "lost" to "遗失",
    "active" to "进行中", "paused" to "已暂停", "planned" to "已计划", "completed" to "已完成", "cancelled" to "已取消",
    "open" to "待完成", "maintenance" to "维护", "repair" to "维修",
    "return" to "退货", "dispose" to "处置", "gift" to "赠送", "restore" to "恢复", "note" to "备注",
    "flight" to "航班", "rail" to "铁路", "hotel" to "住宿", "restaurant" to "餐厅", "activity" to "活动",
    "walk" to "步行", "bike" to "骑行", "taxi" to "出租车", "car" to "汽车", "bus" to "公交", "metro" to "地铁", "ferry" to "渡轮",
    "confirmed" to "已确认", "pending" to "待确认", "changed" to "已变更", "refunded" to "已退款", "waitlisted" to "候补",
    "app_usage" to "应用使用", "screen_text" to "屏幕文字", "stay" to "停留", "manual" to "手动记录", "recording" to "录音",
)
internal fun lifeRecordLabel(value: String?) = value?.let { valueNames[it] ?: it }

private val stamp = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")
private fun timeOf(value: String?, zone: ZoneId): String? = value?.let { Instant.parse(it).atZone(zone).format(stamp) }
private fun JSONObject.zone() = field("time_zone")?.let(ZoneId::of) ?: ZoneId.systemDefault()
private fun JSONObject.numberWithUnit(value: String, unit: String): String? {
    val number = field(value) ?: return null
    return field(unit)?.let { "$number $it" } ?: number
}

internal fun DayRecordTarget.readDetail(json: JSONObject): DayRecordDetail {
    check(path != null)
    val fields = mutableListOf<Pair<String, String>>()
    fun add(label: String, value: String?) { if (value != null) fields.add(label to value) }
    fun append(row: JSONObject, vararg columns: Pair<String, String>) {
        for ((label, field) in columns) add(label, row.field(field))
    }
    if (domain == "meals") {
        check(json.getString("meal_id") == id && json.getString("state") == "active") { "这餐已无法查看。" }
        return DayRecordDetail("餐食详情", emptyList(), LocalDate.parse(json.getString("occurred_on")))
    }
    val title = when (domain) {
        "money" -> if (kind == "purchase") {
            val purchase = json.getJSONObject("purchase")
            val recordId = json.getString("record_id")
            check(purchase.getString("record_id") == recordId && id in setOf(recordId, purchase.getString("id")))
            add("总额", purchase.field("amount")?.let { lifeMoneyText(it, purchase.getString("currency")) })
            append(purchase, "购买日期" to "occurred_on", "渠道" to "channel_name_raw", "分类" to "category", "备注" to "note")
            add("购买时间", timeOf(purchase.field("occurred_at"), purchase.zone()))
            for (line in json.getJSONArray("purchase_items").objects()) {
                val quantity = line.numberWithUnit("quantity", "unit")
                val amount = line.field("line_amount")?.let { lifeMoneyText(it, purchase.getString("currency")) }
                add("商品", listOfNotNull(line.getString("raw_name"), quantity, amount).joinToString(" · "))
            }
            purchase.field("merchant") ?: "购买详情"
        } else {
            val entry = json.getJSONObject("money_entry")
            val recordId = json.getString("record_id")
            check(entry.getString("record_id") == recordId && id in setOf(recordId, entry.getString("id")))
            add("金额", lifeMoneyText(entry.getString("amount"), entry.getString("currency"), entry.getInt("source_scale")))
            add("类型", lifeRecordLabel(entry.field("entry_type")))
            append(entry, "交易日期" to "occurred_on", "分类" to "category", "支付方式" to "payment_method", "备注" to "note")
            add("交易时间", timeOf(entry.field("occurred_at"), entry.zone()))
            entry.field("counterparty") ?: "收支详情"
        }
        "health" -> {
            val fact = json.getJSONObject("fact")
            check(json.getString("kind") == kind && (fact.field("id") == id || kind == "observation" && fact.field("raw_id") == id))
            val label = lifeRecordLabel(fact.field("label") ?: fact.field("metric") ?: fact.field("metric_key"))
            add("测量值", fact.numberWithUnit("value", "unit"))
            append(fact, "记录日期" to "occurred_on", "起床日期" to "wake_date", "总时长（分钟）" to "total_minutes",
                "步数" to "steps", "活动分钟数" to "active_minutes", "运动时长（分钟）" to "duration_minutes",
                "距离（公里）" to "distance_km", "活动热量（千卡）" to "effective_calories_kcal", "运动热量（千卡）" to "calories_kcal",
                "情绪评分" to "mood_score", "精力评分" to "energy_level", "睡眠质量" to "sleep_quality",
                "完成次数" to "done_count", "习惯" to "habit_key", "备注" to "note", "备注" to "notes")
            for ((caption, key) in listOf("记录时间" to "occurred_at", "开始" to "started_at", "结束" to "ended_at")) {
                add(caption, timeOf(fact.field(key), fact.zone()))
            }
            fact.optJSONArray("related_observations")?.objects()?.filter { it.field("id") != fact.field("id") }?.forEach {
                add(lifeRecordLabel(it.field("metric_key")) ?: "关联指标", it.numberWithUnit("value", "unit"))
            }
            label ?: when (kind) {
                "sleep_session" -> "睡眠记录"; "workout_session" -> fact.field("session_type") ?: "运动记录"
                "daily_activity" -> "每日活动"; "daily_wellbeing" -> "每日感受"; "habit_log" -> "习惯记录"
                else -> "健康详情"
            }
        }
        "travel" -> {
            val trip = json.getJSONObject("trip")
            check(trip.getString("id") == (if (kind == "trip") id else parentId))
            if (kind == "trip") {
                append(trip, "开始日期" to "starts_on", "结束日期" to "ends_on", "时区" to "time_zone", "备注" to "note")
                json.getJSONArray("visits").objects().forEach { add("到访", listOfNotNull(it.field("occurred_on"), it.field("place_name")).joinToString(" · ")) }
                json.getJSONArray("reservations").objects().forEach { add("预订", it.field("title")) }
                trip.getString("title")
            } else {
                val array = when (kind) { "visit" -> "visits"; "reservation" -> "reservations"; else -> "segments" }
                val row = json.requireRow(array, id)
                add("所属行程", trip.getString("title"))
                append(row, "到访日期" to "occurred_on", "出发地" to "origin", "目的地" to "destination", "班次" to "service_number", "备注" to "note")
                add("状态", lifeRecordLabel(row.field("state")))
                add("方式", lifeRecordLabel(row.field("mode") ?: row.field("reservation_type")))
                val zone = row.field("time_zone")?.let(ZoneId::of) ?: trip.zone()
                add("到访时间", timeOf(row.field("occurred_at"), zone))
                add("开始", timeOf(row.field("starts_at"), zone))
                add("结束", timeOf(row.field("ends_at"), zone))
                row.field("title") ?: row.field("place_name") ?: "行程路段"
            }
        }
        "items" -> {
            val item = json.requireRow("items", if (kind == "owned_item") id else parentId)
            if (kind == "owned_item") {
                add("持有状态", lifeRecordLabel(item.field("ownership_state")))
                append(item, "位置" to "location", "开始持有" to "started_on", "退货截止" to "return_by", "保修截止" to "warranty_ends_on")
                item.getJSONArray("events").objects().forEach { add(it.getString("occurred_on"), lifeRecordLabel(it.field("event_kind"))) }
                item.getString("name")
            } else {
                val event = item.requireRow("events", id)
                add("物品", item.getString("name"))
                append(event, "日期" to "occurred_on", "说明" to "note", "关联资料" to "document_title")
                add("费用", event.numberWithUnit("cost_amount", "cost_currency"))
                lifeRecordLabel(event.getString("event_kind")) ?: "物品记录"
            }
        }
        "plans" -> if (kind == "project") {
            val project = json.requireRow("items", id)
            append(project, "目标" to "goal", "开始日期" to "starts_on", "结束日期" to "ends_on")
            add("状态", lifeRecordLabel(project.field("state")))
            for ((label, section) in listOf("里程碑" to "milestones", "行动" to "actions")) {
                for (item in project.getJSONArray(section).objects()) {
                    add(label, listOfNotNull(item.getString("title"), lifeRecordLabel(item.field("state")), item.field("due_on")).joinToString(" · "))
                }
            }
            project.getString("title")
        } else {
            val project = json.requireRow("items", parentId)
            val action = project.requireRow("actions", id)
            add("所属计划", project.getString("title"))
            append(project, "计划目标" to "goal")
            add("状态", lifeRecordLabel(action.field("state")))
            add("截止日期", action.field("due_on"))
            val zone = action.field("scheduled_time_zone")?.let(ZoneId::of) ?: ZoneId.systemDefault()
            add("计划时间", timeOf(action.field("scheduled_at"), zone))
            action.getString("title")
        }
        else -> {
            check(json.getString("id") == id)
            add("类型", lifeRecordLabel(json.field("kind")))
            add("开始", timeOf(json.field("started_at"), json.zone()))
            add("结束", timeOf(json.field("ended_at"), json.zone()))
            append(json, "时区" to "time_zone", "应用" to "app_package", "关联项目" to "project_title", "内容" to "text")
            json.getString("title")
        }
    }
    return DayRecordDetail(title, fields)
}
