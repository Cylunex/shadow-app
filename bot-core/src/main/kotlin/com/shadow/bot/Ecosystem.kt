package com.shadow.bot

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

private val projectIdPattern = Regex("[a-z][a-z0-9_-]{0,39}")

data class EcosystemProject(
    val id: String,
    val name: String,
    val title: String,
    val description: String,
    val category: String,
    val preview: String?,
    val weightTrend: Boolean = false,
) {
    init { require(projectIdPattern.matches(id)) }
}

data class ProjectDirectory(val generation: String, val epoch: Long, val projects: List<EcosystemProject>, val connectionId: String = "", val nativeResources: Boolean = false, val resourceLists: Boolean = false, val projectActivity: Boolean = false)
data class ProjectRecord(val title: String, val detail: String, val ref: ResourceRef? = null)
data class ProjectPreview(val projectId: String, val title: String, val items: List<ProjectRecord>)

private fun JSONObject.label(key: String, max: Int = 240): String? =
    (opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() && it.length <= max }

internal fun parseProjects(rows: JSONArray?): List<EcosystemProject>? {
    if (rows == null) return null
    val seen = mutableSetOf<String>()
    return buildList {
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val id = row.label("id")?.takeIf(projectIdPattern::matches) ?: continue
            val name = row.label("name") ?: continue
            if (seen.add(id)) add(EcosystemProject(id, name, row.label("title").orEmpty(), row.label("description").orEmpty(),
                row.label("category").orEmpty(), row.label("preview"), id == "life" && row.opt("weightTrend") == true))
        }
    }
}

internal fun parseProjectPreview(project: EcosystemProject, response: JSONObject): ProjectPreview {
    val title = requireNotNull(project.preview)
    require(response.label("projectId") == project.id && response.label("title") == title) { "项目已变更，请重新读取。" }
    return ProjectPreview(project.id, title, parseProjectRows(project, response, limit = 6))
}

data class ResourceListPage(val projectId: String, val title: String, val items: List<ProjectRecord>, val nextCursor: String?)

internal fun requireResourceCursor(cursor: String) {
    require(cursor.isNotBlank() && cursor.length <= 2048 && cursor.none(Char::isISOControl)) { "记录列表游标无效。" }
}

internal fun parseResourceList(project: EcosystemProject, response: JSONObject): ResourceListPage {
    val title = requireNotNull(project.preview)
    require(response.label("projectId") == project.id && response.label("title") == title) { "返回的记录列表与项目不一致。" }
    require(response.has("nextCursor")) { "记录列表缺少游标。" }
    val next = if (response.isNull("nextCursor")) null else {
        requireNotNull(response.opt("nextCursor") as? String) { "记录列表游标无效。" }.also(::requireResourceCursor)
    }
    return ResourceListPage(project.id, title, parseProjectRows(project, response, limit = 20), next)
}

private fun parseProjectRows(project: EcosystemProject, response: JSONObject, limit: Int): List<ProjectRecord> {
    val rows = response.getJSONArray("items")
    require(rows.length() <= limit) { "项目记录数量超出单页上限。" }
    return rows.objects().map { row ->
        val itemTitle = requireNotNull(row.label("title")) { "项目记录缺少标题。" }
        val detail = when (val value = row.opt("detail")) {
            null, JSONObject.NULL -> ""
            is String -> value.trim().also { require(it.length <= 240) { "项目记录详情超过长度上限。" } }
            else -> throw IllegalArgumentException("项目记录格式无效。")
        }
        val ref = parseResourceRef(row.optJSONObject("ref"))?.takeIf { it.projectId == project.id && !it.isWeightTrend }
        ProjectRecord(itemTitle, detail, ref)
    }
}

private val mealId = Regex("[a-z][a-z0-9_]{7,127}")
private val libraryId = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")
private val tradeId = Regex("[1-9][0-9]{0,15}")

private val sourceDigest = Regex("[a-f0-9]{64}")
private val workflowCardLabels = mapOf(
    "life.library_annotation" to ("资料批注" to "lifeRecordPartCards"),
    "life.service_card_use" to ("次卡使用" to "lifeRecordPartCards"),
    "life.interval_occurrence" to ("间隔事项发生记录" to "lifeRecordPartCards"),
    "life.assistant_thread" to ("助手会话" to "lifeAssistantCards"),
    "life.assistant_message" to ("助手消息" to "lifeAssistantCards"),
    "life.assistant_task" to ("助手任务" to "lifeAssistantCards"),
    "life.assistant_intention" to ("个人意向" to "lifeAssistantCards"),
    "life.assistant_learning" to ("助手经验" to "lifeAssistantCards"),
    "life.amount_evidence" to ("金额依据" to "lifeEvidenceCards"),
    "life.dish_preference" to ("饮食偏好" to "lifeDishPreferenceCards"),
    "life.recording" to ("录音" to "lifeCaptureCards"),
    "life.capture_order" to ("采集订单" to "lifeCaptureCards"),
    "life.saved_filter" to ("资料筛选" to "lifeFilterCards"),
    "life.container" to ("收纳位置" to "lifeContainerCards"),
    "life.recording_clip" to ("精选录音" to "lifeClipCards"),
    "life.merchant_dish" to ("门店菜品" to "lifeDishCards"),
    "life.service_card" to ("次卡" to "lifeServiceCards"),
    "life.budget" to ("预算" to "lifeFinanceRecordCards"),
    "life.recurring_plan" to ("周期计划" to "lifeFinanceRecordCards"),
    "life.recurring_occurrence" to ("周期账期" to "lifeFinanceRecordCards"),
    "life.spending_intent" to ("消费心愿" to "lifeFinanceRecordCards"),
    "life.use_cycle" to ("耗材" to "lifeFinanceRecordCards"),
    "life.import_batch" to ("账单批次" to "lifeImportBatchCards"),
    "life.import_candidate" to ("账单行" to "lifeImportBatchCards"),
    "life.import_file" to ("账单文件" to "lifeImportFileCards"),
    "life.review" to ("生活复盘" to "lifeReviewCards"),
    "life.interval_event" to ("间隔事项" to "lifeIntervalCards"),
    "life.health_episode" to ("不适记录" to "lifeEpisodeCards"),
    "life.lab_result" to ("体检指标" to "lifeLabCards"),
    "life.place" to ("候选地点" to "lifeTravelRecordCards"),
    "life.travel_map" to ("地图" to "lifeTravelRecordCards"),
    "life.day_plan" to ("行程日程" to "lifeTravelRecordCards"),
    "life.track" to ("轨迹" to "lifeTravelRecordCards"),
    "life.connection" to ("交通衔接" to "lifeTravelRecordCards"),
    "life.diary" to ("旅途小记" to "lifeTravelRecordCards"),
    "life.checklist" to ("出行清单" to "lifeTravelRecordCards"),
    "life.version" to ("行程版本" to "lifeTravelRecordCards"),
    "life.run" to ("行程执行" to "lifeTravelRecordCards"),
    "life.workout_plan" to ("训练计划" to "lifeTrainingCards"),
    "life.return_case" to ("售后单" to "lifeReturnCards"),
    "life.meal_plan_entry" to ("计划餐次" to "lifeKitchenCards"),
    "life.shopping_item" to ("购物项" to "lifeKitchenCards"),
    "life.meal_plan" to ("餐单" to "lifeKitchenCards"),
    "life.shopping_list" to ("购物清单" to "lifeKitchenCards"),
    "life.food_stock_lot" to ("食材批次" to "lifeKitchenCards"),
    "life.recipe" to ("食谱" to "lifeKitchenCards"),
)
private val lifeRecordLabels = mapOf(
    "money_entry" to "收支记录", "purchase" to "购买记录", "measurement" to "健康测量", "observation" to "健康观测",
    "daily_wellbeing" to "身心记录", "sleep_session" to "睡眠记录", "workout_session" to "训练记录",
    "daily_activity" to "每日活动", "habit_log" to "习惯记录", "trip" to "行程", "visit" to "到访记录",
    "standalone_visit" to "独立到访",
    "reservation" to "预订", "trip_segment" to "行程路段", "owned_item" to "物品", "owned_item_event" to "物品记录",
    "project" to "生活项目", "action_completion" to "项目行动", "library_item" to "生活资料", "activity_capture" to "采集记录",
).mapKeys { "life.${it.key}" } + workflowCardLabels.mapValues { it.value.first }
private val parentedLifeRecords = setOf("life.library_annotation","life.service_card_use","life.interval_occurrence","life.assistant_message","life.amount_evidence", "life.import_candidate", "life.day_plan", "life.track", "life.connection", "life.diary", "life.checklist", "life.version", "life.run",
    "life.meal_plan_entry", "life.shopping_item", "life.visit", "life.reservation", "life.trip_segment", "life.owned_item_event", "life.action_completion")

const val DATED_WEIGHT_TREND = "lifeDatedWeightTrend"
private val earliestWeightThrough = LocalDate.of(1,1,30)
private val weightDatePattern = Regex("30d-[0-9]{4}-[0-9]{2}-[0-9]{2}")

private fun weightEndDate(id: String): LocalDate? {
    if (!weightDatePattern.matches(id)) return null
    return runCatching { LocalDate.parse(id.removePrefix("30d-")) }.getOrNull()?.takeIf { it >= earliestWeightThrough }
}

data class ResourceRef(val kind: String, val id: String, val lifeSourceScope: String? = null, val parentId: String? = null) {
    init {
        require(lifeSourceScope == null || kind.startsWith("life.") && sourceDigest.matches(lifeSourceScope)) { "生活卡片来源无效。" }
        require(if (kind in parentedLifeRecords) parentId != null && mealId.matches(parentId) && parentId != id else parentId == null) {
            "记录所属对象无效。"
        }
        require(when (kind) {
            in lifeRecordLabels -> mealId.matches(id)
            "life.meal" -> mealId.matches(id)
            "life.weightTrend" -> id == "30d" || weightEndDate(id) != null
            "novel.book", "mdc.work" -> libraryId.matches(id)
            "foliant.trade" -> id.substringBefore('_').let { number ->
                tradeId.matches(number) && number.toLong() <= 9007199254740991L &&
                    ('_' !in id || sourceDigest.matches(id.substringAfter('_')))
            }
            else -> false
        }) { "资源引用无效。" }
    }
    val isLifeRecordCard get() = kind in lifeRecordLabels
    val workflowCapability get() = workflowCardLabels[kind]?.second
    val weightThrough: LocalDate? get() = if (isWeightTrend) weightEndDate(id) else null
    fun supportsLifeCard(capabilities: Set<String>): Boolean = when {
        weightThrough != null -> lifeSourceScope != null && DATED_WEIGHT_TREND in capabilities && "lifeSource" in capabilities
        isLifeRecordCard -> lifeSourceScope != null && "lifeRecordCards" in capabilities && (workflowCapability?.let(capabilities::contains) != false)
        else -> true
    }
    val isWeightTrend get() = kind == "life.weightTrend"
    val projectId get() = kind.substringBefore('.')
    val label get() = lifeRecordLabels[kind] ?: when (kind) {
        "life.meal" -> "餐食记录"
        "life.weightTrend" -> "体重趋势"
        "novel.book" -> "书架藏书"
        "mdc.work" -> "片库作品"
        else -> "成交记录"
    }
    companion object {
        val weightTrend = ResourceRef("life.weightTrend", "30d")
        fun weightTrendEnding(day: LocalDate) = ResourceRef("life.weightTrend", "30d-"+day.toString())
    }
}

fun parseResourceRef(row: JSONObject?, scope: Any? = null): ResourceRef? {
    if (row == null || row.length() != (if (row.has("parentId")) 3 else 2)) return null
    val kind = row.opt("kind") as? String ?: return null
    val id = row.opt("id") as? String ?: return null
    if (scope != null && scope !is String) return null
    val parentId = if (row.has("parentId")) row.opt("parentId") as? String ?: return null else null
    return try {
        ResourceRef(kind, id, scope, parentId).takeUnless { (it.isLifeRecordCard || it.weightThrough != null) && scope == null }
    } catch (_: IllegalArgumentException) { null }
}

data class ResourceField(val label: String, val value: String)
data class ResourceFood(val name: String, val detail: String)
data class ResourcePoint(val date: LocalDate, val value: Double)
data class ResourcePage(val ref: ResourceRef, val title: String, val subtitle: String,
    val fields: List<ResourceField>, val points: List<ResourcePoint> = emptyList(), val foods: List<ResourceFood> = emptyList())

fun EcosystemProject.provides(ref: ResourceRef) =
    id == ref.projectId && (if (ref.isWeightTrend) weightTrend else preview != null)

internal fun parseResourcePage(ref: ResourceRef, row: JSONObject): ResourcePage {
    require(parseResourceRef(row.optJSONObject("ref"), row.opt("lifeSourceScope")) == ref) { "返回的记录与引用不一致。" }
    val title = requireNotNull(row.label("title")) { "记录缺少标题。" }
    val subtitle = if (row.isNull("subtitle")) "" else (row.opt("subtitle") as? String)?.trim()
    require(subtitle != null && subtitle.length <= 240) { "记录副标题无效。" }
    val fields = row.getJSONArray("fields")
    require(fields.length() <= 20) { "记录字段超过上限。" }
    val details = fields.objects().map {
        ResourceField(requireNotNull(it.label("label", 80)) { "记录字段缺少名称。" },
            requireNotNull(it.label("value", 600)) { "记录字段缺少内容。" })
    }
    val series = if (row.has("points")) row.getJSONArray("points") else JSONArray()
    require(series.length() <= 30 && (series.length() == 0 || ref.isWeightTrend)) { "趋势数据格式无效。" }
    var previous: LocalDate? = null
    val points = series.objects().map {
        val stamp = requireNotNull(it.label("date", 10)) { "测量日期缺失。" }
        val date = try { LocalDate.parse(stamp) } catch (_: java.time.DateTimeException) { throw IllegalArgumentException("测量日期无效。") }
        val kg = (it.opt("value") as? Number)?.toDouble()
        require(date.toString() == stamp && previous?.let(date::isAfter) != false && kg != null && kg.isFinite() && kg > 0) { "体重测量数据无效。" }
        previous = date
        ResourcePoint(date, kg)
    }
    require(points.isEmpty() || points.last().date.toEpochDay() - points.first().date.toEpochDay() < 30) { "测量超出了 30 天时间范围。" }
    ref.weightThrough?.let { end ->
        val start=end.minusDays(29)
        require(points.all { it.date in start..end }) { "测量日期不在这张卡片指定的 30 天内。" }
    }
    val dishes = if (row.has("foods")) row.getJSONArray("foods") else JSONArray()
    require(dishes.length() <= 100 && (dishes.length() == 0 || ref.kind == "life.meal")) { "餐食明细超出范围。" }
    val foods = dishes.objects().map { dish ->
        val name = requireNotNull(dish.label("name", 240)) { "食物缺少名称。" }
        val detail = dish.opt("detail") as? String
        require(detail != null && detail.length <= 600) { "食物明细无效。" }
        ResourceFood(name, detail)
    }
    return ResourcePage(ref, title, subtitle, details, points, foods)
}
