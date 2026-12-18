package com.shadow.app.life

import org.json.JSONArray
import org.json.JSONObject
import com.shadow.app.localTimestampLabel
import com.shadow.app.recordAmountText
import java.time.LocalDate
import java.time.ZoneId

private val recordIdPattern = Regex("[a-z][a-z0-9_]{7,127}")
private val healthKinds = setOf("measurement", "observation", "daily_wellbeing", "sleep_session", "workout_session", "daily_activity", "habit_log")

internal data class DayRecordTarget(val domain: String, val kind: String, val id: String, val parentId: String?,
    val merchant: String? = null) {
    val path: String? get() {
        if (!recordIdPattern.matches(id) || parentId != null && !recordIdPattern.matches(parentId)) return null
        return when (domain) {
            "parts" -> if(kind in setOf("library_annotation","service_card_use","interval_occurrence"))
                parentId?.let { "/api/life/record-parts/$kind/$it/$id" } else null
            "meals" -> if (kind == "meal") "/api/life/records/$id?sections=meal" else null
            "money" -> when (kind) {
                "amount_evidence" -> parentId?.let { "/api/life/amount-evidence?record_id=$it&id=$id" }
                "money_entry" -> "/api/life/records/$id?sections=money"
                "purchase" -> "/api/life/records/$id?sections=purchase"
                "return_case" -> "/api/money/return-cases?case_id=$id&limit=1"
                else -> null
            }
            "health" -> when (kind) {
                "workout_plan" -> "/api/health?id=$id&limit=1"
                in healthKinds, "weight_sample" -> "/api/health/records/$id"
                else -> null
            }
            "assistant" -> when (kind) {
                "assistant_message" -> parentId?.let { "/api/life/assistant-records/$kind/$id?thread_id=$it" }
                "assistant_thread","assistant_task","assistant_intention","assistant_learning" -> "/api/life/assistant-records/$kind/$id"
                else -> null
            }
            "captures" -> if (kind in setOf("recording","capture_order")) "/api/life/capture-records/$kind/$id" else null
            "dining" -> if (kind=="dish_preference") "/api/life/dish-preferences?id=$id&limit=1" else null
            "personal" -> PersonalSource.find(kind)?.path(id)
            "finance" -> if (kind == "service_card") "/api/money/service-cards?id=$id&limit=1" else
                if (kind in setOf("budget","recurring_plan","recurring_occurrence","spending_intent","use_cycle")) "/api/money/planning-records/$kind/$id" else null
            "imports" -> when (kind) {
                "import_batch" -> "/api/money/imports/$id"
                "import_candidate" -> parentId?.let { "/api/money/imports/$it" }
                "import_file" -> "/api/money/import-files/$id"
                else -> null
            }
            "reviews" -> when (kind) {
                "review" -> "/api/life/reviews?id=$id&limit=1"
                "interval_event" -> "/api/life/interval-events?event_id=$id&limit=1&as_of=${LocalDate.now()}"
                "health_episode" -> "/api/health/episodes?id=$id&limit=1"
                "lab_result" -> "/api/health/lab-results?id=$id&limit=1"
                else -> null
            }
            "kitchen" -> when (kind) {
                "meal_plan_entry" -> parentId?.let { "/api/life/kitchen-records/meal_plan/$it" }
                "shopping_item" -> parentId?.let { "/api/life/kitchen-records/shopping_list/$it" }
                "meal_plan", "shopping_list", "food_stock_lot", "recipe" -> "/api/life/kitchen-records/$kind/$id"
                else -> null
            }
            "travel" -> when (kind) {
                "trip" -> "/api/travel/trips/$id"
                "visit" -> parentId?.let { "/api/travel/trips/$it" } ?: "/api/travel/visits/$id"
                "place", "travel_map" -> "/api/travel/records/$kind/$id"
                "day_plan", "track", "connection", "diary", "checklist", "version", "run" ->
                    parentId?.let { "/api/travel/records/$kind/$id?trip_id=$it" }
                "reservation", "trip_segment" -> parentId?.let { "/api/travel/trips/$it" }
                else -> null
            }
            "library" -> when (kind) {
                "activity_capture" -> "/api/life/activities/$id"
                "library_item" -> "/api/library/items/$id"
                else -> null
            }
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

internal fun dayRecordForCard(kind: String, id: String, parent: String?): DayRecordTarget {
    if (kind == "standalone_visit") {
        require(parent == null)
        return DayRecordTarget("travel", "visit", id, null).also { require(it.path != null) }
    }
    val domain = when (kind) {
        "library_annotation","service_card_use","interval_occurrence" -> "parts"
        "meal" -> "meals"
        "amount_evidence", "money_entry", "purchase" -> "money"
        "return_case" -> "money"
        "assistant_message","assistant_thread","assistant_task","assistant_intention","assistant_learning" -> "assistant"
        "dish_preference" -> "dining"
        "recording", "capture_order" -> "captures"
        "saved_filter", "merchant_dish", "recording_clip", "container" -> "personal"
        "budget", "recurring_plan", "recurring_occurrence", "spending_intent", "use_cycle", "service_card" -> "finance"
        "import_batch", "import_candidate", "import_file" -> "imports"
        "review", "interval_event", "health_episode", "lab_result" -> "reviews"
        "place", "travel_map", "day_plan", "track", "connection", "diary", "checklist", "version", "run" -> "travel"
        "workout_plan", in healthKinds -> "health"
        "meal_plan", "shopping_list", "food_stock_lot", "recipe", "meal_plan_entry", "shopping_item" -> "kitchen"
        "trip", "visit", "reservation", "trip_segment" -> "travel"
        "activity_capture", "library_item" -> "library"
        "owned_item", "owned_item_event" -> "items"
        "project", "action_completion" -> "plans"
        else -> error("不支持的生活记录。")
    }
    return DayRecordTarget(domain, kind, id, parent).also { require(it.path != null) }
}

internal data class RefundSource(val id: String, val currency: String)
internal data class PurchasedLine(val name: String, val quantity: String?, val amount: String?, val id: String? = null)
internal data class HealthReading(val metric: String, val value: Double, val unit: String) {
    fun status(settings: HomeHealthSettings?) = settings?.status(metric, value, unit)
    fun display(settings: HomeHealthSettings?, fallback: String): String =
        if (status(settings) == null) fallback else value.toString().healthNumberText(metric, settings, unit) + " " + unit
}

private fun JSONObject.healthReading(): HealthReading? {
    val key = field("metric_key") ?: field("metric") ?: field("key") ?: return null
    val value = field("value")?.toDoubleOrNull() ?: return null
    return HealthReading(providerMetricKey(key, field("original_field")), value, field("unit") ?: return null)
}

internal data class RelatedReading(val id: String?, val label: String, val value: String, val automatic: Boolean,
    val reading: HealthReading? = null)
internal data class DayRecordDetail(
    val title: String, val fields: List<Pair<String, String>>, val mealDate: LocalDate? = null,
    val links: List<Pair<String, DayRecordTarget>> = emptyList(), val refundable: RefundSource? = null, val timeZone: String? = null,
    val goods: List<PurchasedLine> = emptyList(), val observations: List<RelatedReading> = emptyList(),
    val healthReadings: Map<String, HealthReading> = emptyMap(),
)

private fun JSONObject.field(key: String): String? = when (val value = opt(key)) {
    is String -> value.takeIf(String::isNotBlank)
    is Number, is Boolean -> value.toString()
    else -> null
}
private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)
private fun JSONObject.requireRow(key: String, id: String?) = getJSONArray(key).objects().singleOrNull { it.field("id") == id }
    ?: error("当前账号已无法查看这条记录。")

private val valueNames = mapOf(
    "expense" to "支出", "income" to "收入", "refund" to "退款", "weight" to "体重", "body_fat" to "体脂率", "body_fat_pct" to "体脂率",
    "steps" to "步数", "heart_rate" to "心率", "sleep_duration" to "睡眠时长", "temperature" to "体温",
    "owned" to "持有", "gifted" to "已赠送", "returned" to "已退货", "disposed" to "已处置", "lost" to "遗失",
    "active" to "进行中", "paused" to "已暂停", "planned" to "已计划", "completed" to "已完成", "cancelled" to "已取消",
    "open" to "待完成", "maintenance" to "维护", "repair" to "维修",
    "return" to "退货", "dispose" to "处置", "gift" to "赠送", "restore" to "恢复", "note" to "备注",
    "flight" to "航班", "rail" to "铁路", "hotel" to "住宿", "restaurant" to "餐厅", "activity" to "活动",
    "walk" to "步行", "bike" to "骑行", "taxi" to "出租车", "car" to "汽车", "bus" to "公交", "metro" to "地铁", "ferry" to "渡轮",
    "confirmed" to "已确认", "pending" to "待确认", "changed" to "已变更", "refunded" to "已退款", "waitlisted" to "候补",
    "app_usage" to "应用使用", "screen_text" to "屏幕文字", "stay" to "停留", "scale" to "体脂秤", "manual" to "手动记录", "recording" to "录音",
)
internal fun lifeRecordLabel(value: String?) = value?.let { valueNames[it] ?: bodyMetrics[it] ?: it }

private fun timeOf(value: String?, zone: ZoneId): String? = localTimestampLabel(value, zone)
private fun JSONObject.zone() = recordZone(field("time_zone"))
private fun JSONObject.numberWithUnit(value: String, unit: String): String? {
    val number = field(value)?.decimalText() ?: return null
    return field(unit)?.let { "$number $it" } ?: number
}

internal fun projectDueLabel(state: String, date: String?, today: LocalDate = LocalDate.now()): String? {
    if (date == null || state !in setOf("open", "planned")) return null
    val days = LocalDate.parse(date).toEpochDay() - today.toEpochDay()
    return when {
        days < 0 -> "已逾期 ${-days} 天"
        days == 0L -> "今天到期"
        else -> "还有 $days 天"
    }
}

internal fun DayRecordTarget.readDetail(json: JSONObject): DayRecordDetail {
    check(path != null)
    val fields = mutableListOf<Pair<String, String>>()
    val links = mutableListOf<Pair<String, DayRecordTarget>>()
    val goods = mutableListOf<PurchasedLine>()
    val observations = mutableListOf<RelatedReading>()
    val healthReadings = mutableMapOf<String, HealthReading>()
    var refundable: RefundSource? = null
    var timeZone: String? = null
    fun link(label: String, next: DayRecordTarget) { if (next.path != null && next != this) links += label to next }
    fun add(label: String, value: String?) { if (value != null) fields.add(label to value) }
    fun append(row: JSONObject, vararg columns: Pair<String, String>) {
        for ((label, field) in columns) {
            val value = row.field(field)
            add(label, when (field) {
                "distance_km", "calories_kcal", "effective_calories_kcal" -> value?.healthNumberText()
                "latitude", "longitude" -> value?.decimalText()
                else -> value
            })
        }
    }
    if (domain == "meals") {
        check(json.getString("meal_id") == id && json.getString("state") == "active") { "这餐已无法查看。" }
        return DayRecordDetail("餐食详情", emptyList(), LocalDate.parse(json.getString("occurred_on")))
    }
    val title = when (domain) {
        "parts" -> {
            val row=json.getJSONObject("record")
            check(json.getString("kind")==kind && json.getString("parent_id")==parentId && row.getString("id")==id) { "记录与来源不匹配。" }
            val parent=requireNotNull(parentId)
            when(kind) {
                "library_annotation" -> {
                    check(row.getString("item_id")==parent)
                    val anchor=row.optJSONObject("anchor")
                    add("资料修订",anchor?.field("item_revision"))
                    LibraryPdfPlace.read(anchor)?.let { add("原件页码",it.page.toString()) }
                    append(row,"批注" to "note")
                    add("写于", timeOf(row.field("created_at"), row.zone()))
                }
                "service_card_use" -> {
                    add("使用量",row.getInt("units").toString()+" "+json.getString("unit_label"))
                    add("状态",if(row.getString("state")=="voided") "已作废" else "有效")
                    append(row,"使用日期" to "occurred_on","备注" to "note")
                    link("打开次卡",dayRecordForCard("service_card",parent,null))
                }
                "interval_occurrence" -> {
                    append(row,"发生日期" to "occurred_on","距前次（天）" to "interval_days","备注" to "note")
                    add("时刻", timeOf(row.field("occurred_at"), row.zone()))
                    link("打开间隔事项",dayRecordForCard("interval_event",parent,null))
                }
                else -> error("不支持的记录。")
            }
            json.getString("parent_title")
        }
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
                goods += PurchasedLine(line.getString("raw_name"), quantity, amount, line.field("id"))
            }
            purchase.field("merchant") ?: "购买详情"
        } else {
            val entry = json.getJSONObject("money_entry")
            val recordId = json.getString("record_id")
            check(entry.getString("record_id") == recordId && id in setOf(recordId, entry.getString("id")))
            add("金额", lifeMoneyText(entry.getString("amount"), entry.getString("currency")))
            add("类型", lifeRecordLabel(entry.field("entry_type")))
            if (json.optString("state") == "confirmed" && entry.field("entry_type") == "expense") {
                refundable = RefundSource(entry.getString("id"), entry.getString("currency"))
            }
            append(entry, "交易日期" to "occurred_on", "分类" to "category", "支付方式" to "payment_method", "备注" to "note")
            add("交易时间", timeOf(entry.field("occurred_at"), entry.zone()))
            entry.field("counterparty") ?: "收支详情"
        }
        "health" -> {
            val fact = json.getJSONObject("fact")
            check(json.getString("kind") == kind && (fact.field("id") == id || kind == "observation" && fact.field("raw_id") == id))
            fun metricName(row: JSONObject): String? {
                val key = row.field("metric") ?: row.field("metric_key")
                return if (key in setOf("lab_value", "fitness_value")) row.field("original_field") ?: lifeRecordLabel(key)
                    else lifeRecordLabel(row.field("label") ?: key)
            }
            val label = metricName(fact)
            if (kind == "measurement" || kind == "observation") {
                fact.healthReading()?.let { healthReadings["测量值"] = it }
                val source = json.optJSONObject("raw")?.field("source_type") ?: json.optJSONObject("source")?.field("kind")
                add("数据来源", lifeRecordLabel(source?.let(::syncLabel)))
            }
            if (kind == "daily_activity") {
                fact.field("steps")?.toDoubleOrNull()?.let { healthReadings["步数"] = HealthReading("steps", it, "步") }
                fact.field("active_minutes")?.toDoubleOrNull()?.let { healthReadings["活动分钟数"] = HealthReading("active_minutes", it, "分钟") }
                fact.field("effective_calories_kcal")?.toDoubleOrNull()?.let { healthReadings["活动热量（千卡）"] = HealthReading("active_calories", it, "kcal") }
            }
            if (fact.optBoolean("autofilled")) add("数值来源", "自动填入")
            add("测量值", fact.healthReadingText())
            append(fact, "记录日期" to "occurred_on", "起床日期" to "wake_date", "总时长（分钟）" to "total_minutes",
                "步数" to "steps", "活动分钟数" to "active_minutes", "运动时长（分钟）" to "duration_minutes",
                "距离（公里）" to "distance_km", "活动热量（千卡）" to "effective_calories_kcal", "运动热量（千卡）" to "calories_kcal",
                "情绪评分" to "mood_score", "精力评分" to "energy_level", "睡眠质量" to "sleep_quality",
                "完成次数" to "done_count", "习惯" to "habit_key", "备注" to "note", "备注" to "notes")
            for ((caption, key) in listOf("记录时间" to "occurred_at", "开始" to "started_at", "结束" to "ended_at")) {
                val raw = fact.field(key)
                val date = fact.field("occurred_on")
                add(caption, if (key == "occurred_at" && date != null && raw != null)
                    measurementTime(LocalDate.parse(date), raw, fact.zone()) else timeOf(raw, fact.zone()))
            }
            fact.optJSONArray("related_observations")?.objects()?.filter { it.field("id") != fact.field("id") }?.forEach {
                val value = it.healthReadingText()
                if (value != null) observations += RelatedReading(it.field("id"), metricName(it) ?: "关联指标", value, it.optBoolean("autofilled"), it.healthReading())
            }
            label ?: when (kind) {
                "sleep_session" -> "睡眠记录"; "workout_session" -> fact.field("session_type")?.let(::trainingType) ?: "运动记录"
                "daily_activity" -> "每日活动"; "daily_wellbeing" -> "每日感受"; "habit_log" -> "习惯记录"
                else -> "健康详情"
            }
        }
        "travel" -> if (kind == "visit" && parentId == null) {
            check(json.getString("id") == id && json.has("trip_id") && json.isNull("trip_id")) { "到访记录已变更。" }
            append(json, "到访日期" to "occurred_on", "时区" to "time_zone", "纬度" to "latitude", "经度" to "longitude", "备注" to "note")
            add("到访时间", timeOf(json.field("occurred_at"), json.zone()))
            json.getString("place_name")
        } else {
            val trip = json.getJSONObject("trip")
            check(trip.getString("id") == (if (kind == "trip") id else parentId))
            if (kind == "trip") {
                append(trip, "开始日期" to "starts_on", "结束日期" to "ends_on", "时区" to "time_zone", "备注" to "note")
                timeZone = trip.field("time_zone")
                json.getJSONArray("visits").objects().forEach {
                    link(listOfNotNull(it.field("occurred_on"), it.field("place_name")).joinToString(" · "), DayRecordTarget("travel", "visit", it.getString("id"), id))
                }
                json.getJSONArray("reservations").objects().forEach {
                    link("预订 · " + it.getString("title"), DayRecordTarget("travel", "reservation", it.getString("id"), id))
                }
                json.optJSONArray("segments")?.objects()?.forEach {
                    link(listOfNotNull(it.field("origin"), it.field("destination")).joinToString(" → "), DayRecordTarget("travel", "trip_segment", it.getString("id"), id))
                }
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
                item.getJSONArray("events").objects().forEach {
                    link(it.getString("occurred_on") + " · " + lifeRecordLabel(it.field("event_kind")), DayRecordTarget("items", "owned_item_event", it.getString("id"), id))
                }
                item.getString("name")
            } else {
                val event = item.requireRow("events", id)
                add("物品", item.getString("name"))
                append(event, "日期" to "occurred_on", "说明" to "note", "关联资料" to "document_title")
                add("费用", event.field("cost_amount")?.let { recordAmountText(it, event.field("cost_currency")) })
                lifeRecordLabel(event.getString("event_kind")) ?: "物品记录"
            }
        }
        "plans" -> if (kind == "project") {
            val project = json.requireRow("items", id)
            append(project, "目标" to "goal", "开始日期" to "starts_on", "结束日期" to "ends_on")
            add("状态", lifeRecordLabel(project.field("state")))
            for ((label, section) in listOf("里程碑" to "milestones", "行动" to "actions")) {
                for (item in project.getJSONArray(section).objects()) {
                    val caption = listOfNotNull(item.getString("title"), lifeRecordLabel(item.field("state")), item.field("due_on"),
                        projectDueLabel(item.optString("state"), item.field("due_on"))).joinToString(" · ")
                    if (section == "actions") link(caption, DayRecordTarget("plans", "action_completion", item.getString("id"), id))
                    else add(label, caption)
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
    if (domain == "money") json.optJSONArray("related_records")?.objects()?.forEach {
        link(it.getString("title"), DayRecordTarget(it.getString("domain"), it.getString("kind"), it.getString("id"), null))
    }
    return DayRecordDetail(title, fields, links = links, refundable = refundable, timeZone = timeZone, goods = goods,
        observations = observations, healthReadings = healthReadings)
}


// Opening a saved meal must work even when its separate day list has never been loaded.
internal fun cachedMealDetail(record: JSONObject, date: LocalDate): DayRecordDetail {
    val fields = buildList {
        add("日期" to date.toString())
        record.optJSONArray("items")?.objects()?.forEach { food ->
            val name = food.field("name") ?: food.field("free_text") ?: "食物"
            val quantity = food.numberWithUnit("quantity", "unit")
            add("菜品" to listOfNotNull(name, quantity).joinToString(" · "))
            nutrientFields.forEach { (key, label) -> food.field(key)?.let { add(label to it.decimalText()) } }
        }
        record.field("note")?.let { add("备注" to it) }
    }
    return DayRecordDetail(mealLabels[record.field("meal_type")] ?: "餐食详情", fields)
}
