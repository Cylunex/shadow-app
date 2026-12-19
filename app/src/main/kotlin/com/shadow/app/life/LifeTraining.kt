package com.shadow.app.life

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

internal val trainingFocus = linkedMapOf("chest" to "胸", "core" to "核心", "back_shoulders" to "背肩", "arms" to "手臂", "legs" to "腿")
internal val trainingStates = linkedMapOf("active" to "进行中", "paused" to "暂停", "ended" to "已结束")
internal val trainingWeek = listOf("一","二","三","四","五","六","日")
internal fun JSONArray.trainingStrings() = List(length()) { getString(it) }
internal fun trainingId(id: String): String = id.also { require(Regex("[a-z][a-z0-9_]{7,127}").matches(it)) { "训练记录编号无效。" } }
internal fun trainingCommandId() = journalCommandId(UUID.randomUUID().toString())
internal fun JSONObject.trainingCopy() = JSONObject(toString())

internal fun trainingType(value: String): String {
    val name = value.trim()
    return when (name.lowercase().replace(' ', '_').replace('-', '_')) {
        "walk", "walking", "brisk_walking" -> "健走"
        "run", "running" -> "跑步"
        "track_running" -> "田径跑"
        "jogging" -> "慢跑"
        "treadmill" -> "跑步机"
        "treadmill_running", "running_treadmill" -> "跑步机跑步"
        "walking_treadmill" -> "跑步机健走"
        "cycling", "biking" -> "自行车"
        "stationary_biking", "indoor_cycling" -> "室内自行车"
        "mountain_biking" -> "山地自行车"
        "hiking" -> "徒步"
        "backpacking" -> "旅行徒步"
        "swimming", "pool_swimming" -> "游泳"
        "open_water_swimming" -> "户外游泳"
        "strength_training", "weight_training" -> "力量训练"
        "circuit_training" -> "循环训练"
        "weightlifting" -> "举重"
        "weight_machine" -> "器械训练"
        "hiit" -> "高强度间歇训练"
        "elliptical" -> "椭圆机"
        "rowing" -> "划船"
        "rowing_machine" -> "划船机"
        "stair_climbing" -> "爬楼梯"
        "stair_climbing_machine" -> "登阶机"
        "step_machine" -> "踏步机"
        "yoga" -> "瑜伽"
        "pilates" -> "普拉提"
        "stretching" -> "拉伸"
        "dance", "dancing" -> "舞蹈"
        "aerobics" -> "有氧操"
        "jump_rope" -> "跳绳"
        "soccer", "football" -> "足球"
        "basketball" -> "篮球"
        "badminton" -> "羽毛球"
        "tennis" -> "网球"
        "table_tennis" -> "乒乓球"
        "other" -> "其他运动"
        else -> name.replace('_', ' ').ifBlank { "运动记录" }
    }
}

internal data class TrainingPlan(val source: JSONObject) {
    val id = trainingId(source.getString("id"))
    val title = source.getString("title")
    val state = source.getString("state")
    val revision = source.getInt("revision")
    private val payload = source.getJSONObject("workout_plan")
    val schedule: Any = payload.get("schedule")
    val detail: Any = payload.opt("detail") ?: JSONObject.NULL
    val menu = (detail as? JSONObject)?.optJSONObject("workout_menu")?.takeIf { it.optInt("version") == 1 }
    val editableMenu = detail == JSONObject.NULL || detail is JSONObject && (!detail.has("workout_menu") || menu != null)
    val note = (detail as? JSONObject)?.mealText("note") ?: (detail as? String)
    init { check(source.getString("kind") == "workout_plan" && revision > 0) }
}

internal fun trainingMenuExercises(menu: JSONObject): List<JSONObject> = menu.getJSONArray("exercises").mealRows()
internal fun trainingPreferred(menu: JSONObject) = menu.optJSONArray("preferred_exercises")?.trainingStrings().orEmpty()

internal fun trainingPlanDraft(source: TrainingPlan?, catalog: JSONObject): JSONObject {
    val menu = source?.menu ?: catalog
    // A new plan starts with an explicit selection. Existing menus can have no preferred list at all.
    val preferred = if (source == null) emptyList() else trainingPreferred(menu)
    return JSONObject().put("command",trainingCommandId()).put("kind","plan")
        .put("base",source?.source ?: JSONObject.NULL).put("title",source?.title.orEmpty()).put("state",source?.state ?: "active")
        .put("preferred",JSONArray(preferred)).put("menuChanged",false)
        .put("weekdays",JSONArray(menu.getJSONArray("days").mealRows().map { it.getInt("weekday") })).put("daysChanged",false)
}
internal fun trainingPlanCommand(draft: JSONObject, catalog: JSONObject): JournalCommand {
    val original = draft.optJSONObject("base")?.let(::TrainingPlan)
    val title = draft.getString("title").trim()
    require(title.isNotEmpty() && title.length <= 200) { "计划名称须为 1 到 200 字。" }
    val state = draft.getString("state")
    require(state in trainingStates)
    val input = JSONObject().put("kind","workout").put("name",title).put("state",state)
    if (original != null) input.put("plan_id",original.id).put("expected_revision",original.revision)
    val changed = draft.optBoolean("menuChanged") || draft.optBoolean("daysChanged")
    val detail = if (original == null || changed) {
        require(original?.editableMenu != false) { "已有计划的扩展格式仅支持更改名称和状态。" }
        val preferences = draft.getJSONArray("preferred").trainingStrings()
        val menu = trainingWithExtras(original?.menu ?: catalog,draft)
        require(preferences.size <= 30 && (original != null || preferences.isNotEmpty())) { "新计划请选择 1 至 30 个动作。" }
        require(preferences.distinct().size == preferences.size && preferences.all { id -> trainingMenuExercises(menu).any { it.getString("id") == id } })
        if (draft.optBoolean("daysChanged")) {
            val chosen = draft.getJSONArray("weekdays").let { days -> List(days.length()) { days.getInt(it) } }
            require(chosen.isNotEmpty() && chosen.distinct().size == chosen.size && chosen.all { it in 1..7 }) { "请至少选一个训练日。" }
            val existing = menu.getJSONArray("days").mealRows().associateBy { it.getInt("weekday") }
            menu.put("days",JSONArray(chosen.sorted().map { day -> existing[day] ?: JSONObject().put("weekday",day)
                .put("focus",menu.getJSONArray("priorities").getString(0)).put("secondary",JSONArray()) }))
        }
        if (preferences.isEmpty()) menu.remove("preferred_exercises") else menu.put("preferred_exercises",JSONArray(preferences))
        ((original?.detail as? JSONObject)?.trainingCopy() ?: JSONObject()).put("workout_menu",menu)
    } else original.detail
    val schedule = if (original == null || draft.optBoolean("daysChanged")) {
        check(original == null || original.schedule is JSONObject) { "这个旧计划的日期格式仅支持保留原样。" }
        ((original?.schedule as? JSONObject)?.trainingCopy() ?: JSONObject()).put("days",draft.getJSONArray("weekdays"))
    } else original.schedule
    input.put("schedule",schedule)
    if (detail != JSONObject.NULL) input.put("detail",detail)
    require(original == null || title != original.title || state != original.state || detail.toString() != original.detail.toString() || schedule.toString() != original.schedule.toString()) { "计划内容没有变化。" }
    return JournalCommand("health.set_plan",input)
}
internal fun trainingSessionDraft(plan: TrainingPlan?, catalog: JSONObject, date: LocalDate, zone: ZoneId): JSONObject {
    require(plan == null || plan.state == "active") { "只有进行中的计划可以开始训练。" }
    val menu = plan?.menu ?: catalog
    val day = menu.getJSONArray("days").mealRows().firstOrNull { it.getInt("weekday") == date.dayOfWeek.value }
    val focus = day?.getString("focus") ?: menu.getJSONArray("priorities").getString(0)
    val rows = JSONArray()
    // Free training starts empty. A plan preselects only its saved favorites, all sets remain unchecked.
    if (plan != null) for (id in trainingPreferred(menu)) {
        trainingMenuExercises(menu).firstOrNull { it.getString("id") == id }?.let { rows.put(trainingExerciseDraft(it)) }
    }
    return JSONObject().put("command",trainingCommandId()).put("kind","actual").put("plan",plan?.id ?: JSONObject.NULL)
        .put("date",date.toString()).put("zone",zone.id).put("focus",focus).put("rows",rows)
        .also { if (date == LocalDate.now(zone)) it.put("started",Instant.now().toString()) }
}
internal fun trainingExerciseDraft(exercise: JSONObject) = JSONObject().put("exercise",exercise.trainingCopy())
    .put("sets",JSONArray().put(JSONObject().put("value","").put("load","").put("done",false)))

internal fun trainingSet(exercise: JSONObject, set: JSONObject): JSONObject {
    val unit = exercise.getString("unit")
    val count = set.optString("value").trim().toIntOrNull()
    require(unit in setOf("reps","seconds") && count != null && count in 1..(if (unit == "reps") 1000 else 7200)) {
        if (unit == "reps") "请填写 1 至 1000 次。" else "请填写 1 至 7200 秒。"
    }
    val result = JSONObject().put(unit,count)
    val load = set.optString("load").trim()
    if (load.isNotEmpty()) {
        require(exercise.getString("equipment") == "dumbbell" && Regex("(?:0|[1-9][0-9]{0,2})(?:\\.[0-9]{1,3})?").matches(load)) {
            "每只哑铃重量支持 0 至 999.999 公斤，最多三位小数。"
        }
        result.put("load_kg",load)
    }
    return result
}
internal fun trainingActualCommand(draft: JSONObject): JournalCommand {
    val selected = JSONArray()
    val ids = mutableSetOf<String>()
    for (row in draft.getJSONArray("rows").mealRows()) {
        val exercise = row.getJSONObject("exercise")
        check(ids.add(exercise.getString("id"))) { "同一动作重复。" }
        val completed = row.getJSONArray("sets").mealRows().filter { it.optBoolean("done") }.map { trainingSet(exercise,it) }
        require(completed.size <= 30)
        if (completed.isNotEmpty()) selected.put(JSONObject().put("exercise",exercise).put("sets",JSONArray(completed)))
    }
    require(selected.length() in 1..30) { "请先完成并勾选至少一组动作。" }
    val strength = JSONObject().put("version",1).put("focus",draft.getString("focus")).put("exercises",selected)
    require(strength.getString("focus") in trainingFocus)
    val date = LocalDate.parse(draft.getString("date"))
    val zone = ZoneId.of(draft.getString("zone"))
    val input = JSONObject().put("session_type","strength_training").put("occurred_on",date.toString()).put("time_zone",zone.id)
        .put("detail",JSONObject().put("strength_session",strength))
    draft.mealText("started")?.takeIf { Instant.parse(it).atZone(zone).toLocalDate() == date }?.let { input.put("started_at",it) }
    draft.mealText("plan")?.let { input.put("plan_id",trainingId(it)) }
    return JournalCommand("health.record_workout",input)
}
internal fun trainingFact(id: String, response: JSONObject): JSONObject {
    val fact = response.getJSONObject("fact")
    check(response.getString("kind") == "workout_session" && fact.getString("id") == id && fact.optBoolean("effective",true)) { "未找到这次有效训练。" }
    return fact
}

internal fun trainingWithExtras(base: JSONObject, draft: JSONObject): JSONObject {
    val extras = draft.optJSONArray("extra")?.mealRows().orEmpty()
    if (extras.isEmpty()) return base.trainingCopy()
    val result = base.trainingCopy()
    val exercises = result.getJSONArray("exercises")
    require(exercises.length() + extras.size <= 100) { "每个动作库最多 100 个动作。" }
    extras.forEach { exercises.put(it) }
    return result
}
internal fun trainingCustom(name: String, focus: String, dumbbell: Boolean, timed: Boolean, difficulty: String, guidance: String, caution: String, source: String): JSONObject {
    require(name.trim().length in 1..100) { "动作名称须为 1 到 100 字。" }
    require(guidance.trim().length in 1..500 && caution.trim().length in 1..500) { "请填写动作说明和注意事项，各最多 500 字。" }
    val link = runCatching { java.net.URI(source.trim()) }.getOrNull()
    require(link?.scheme == "https" && !link.host.isNullOrBlank()) { "请填写完整的 HTTPS 教学来源网址。" }
    require(focus in trainingFocus && difficulty in setOf("easy","moderate","challenging"))
    return JSONObject().put("id","custom_" + UUID.randomUUID().toString().replace("-","")).put("name",name.trim())
        .put("focus",focus).put("equipment",if (dumbbell) "dumbbell" else "bodyweight").put("unit",if (timed) "seconds" else "reps")
        .put("difficulty",difficulty).put("guidance",guidance.trim()).put("caution",caution.trim()).put("source_url",source.trim())
}

internal data class TrainingTotals(val exercises: Int, val sets: Int, val reps: Int, val seconds: Int, val unconfirmed: Int)

internal fun trainingTotals(rows: List<JSONObject>): TrainingTotals {
    var exercises = 0
    var sets = 0
    var reps = 0
    var seconds = 0
    var unconfirmed = 0
    for (row in rows) {
        val exercise = row.getJSONObject("exercise")
        val before = sets
        for (set in row.getJSONArray("sets").mealRows()) {
            val actual = if (set.optBoolean("done")) runCatching { trainingSet(exercise, set) }.getOrNull() else null
            if (actual == null) {
                if (set.optString("value").isNotBlank()) unconfirmed++
                continue
            }
            sets++
            reps += actual.optInt("reps")
            seconds += actual.optInt("seconds")
        }
        if (sets > before) exercises++
    }
    return TrainingTotals(exercises,sets,reps,seconds,unconfirmed)
}
