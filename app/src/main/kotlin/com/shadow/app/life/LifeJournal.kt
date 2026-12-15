package com.shadow.app.life

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

internal data class JournalFood(val name: String, val quantity: String?, val unit: String?, val nutrients: List<Pair<String, String>> = emptyList(),
                                val estimated: Boolean = false, val evidence: String? = null)
internal data class JournalMeal(
    val id: String, val mealType: String, val foods: List<JournalFood>, val note: String?, val snapshot: MealSnapshot? = null,
    val photos: List<MealSource> = emptyList(),
)
internal data class JournalWeight(val id: String, val date: LocalDate, val kilograms: Double, val occurredAt: String? = null, val source: String? = null)
internal data class WeightHistory(
    val days: List<JournalWeight>, val measurements: List<JournalWeight>, val truncated: Boolean, val otherUnits: Int,
)
internal enum class JournalStatus { QUEUED, COMMITTED, FAILED }
internal data class JournalSubmission(
    val commandId: String, val status: JournalStatus, val message: String, val canCorrect: Boolean = false, val conflict: Boolean = false,
    val capability: String = "",
) {
    val voided get() = status == JournalStatus.COMMITTED && capability in setOf("health.void_measurement", "travel.void_visit")
    val visitChange get() = capability in setOf("travel.correct_visit", "travel.void_visit")
    val measurementChange get() = capability in setOf("health.correct_measurement", "health.void_measurement")
}

internal const val DEFAULT_WEIGHT_DAYS = 30
internal val bodyTrendPeriods = listOf(7, DEFAULT_WEIGHT_DAYS, 90)

internal data class LifeJournalState(
    val date: LocalDate = LocalDate.now(),
    val accountId: String? = null,
    val accountName: String? = null,
    val subjectId: String? = null,
    val loading: Boolean = true,
    val verifyingOwner: Boolean = false,
    val sessionGeneration: Long? = null,
    val meals: List<JournalMeal> = emptyList(),
    val weights: List<JournalWeight> = emptyList(),
    val measurements: List<JournalWeight> = emptyList(),
    val weightsTruncated: Boolean = false,
    val weightOtherUnits: Int = 0,
    val mealsCachedAt: Long? = null,
    val weightsCachedAt: Long? = null,
    val mealError: String? = null,
    val weightError: String? = null,
    val storageError: String? = null,
    val saving: Boolean = false,
    val formError: String? = null,
    val submissions: List<JournalSubmission> = emptyList(),
    val journalRevision: Int = 0,
    val weightDays: Int = DEFAULT_WEIGHT_DAYS,
) {
    val submission: JournalSubmission? get() = submissions.firstOrNull()
}

private const val COMMAND_PREFIX = "cmd_shadow_journal_"

internal fun journalCommandId(draftId: String): String {
    val uuid = UUID.fromString(draftId)
    require(uuid.toString() == draftId) { "记录编号无效，请重新打开表单。" }
    return COMMAND_PREFIX + draftId.replace("-", "")
}

internal data class JournalCommand(val capability: String, val input: JSONObject) {
    fun envelope(commandId: String) = JSONObject()
        .put("protocol", "shadow.command")
        .put("command_id", commandId)
        .put("capability", capability)
        .put("input", input)

    companion object {
        fun meal(date: LocalDate, zone: ZoneId, mealType: String, foods: List<String>, note: String): JournalCommand {
            require(mealType in setOf("breakfast", "lunch", "dinner", "snack", "other")) { "请选择餐别。" }
            val names = foods.map(String::trim).filter(String::isNotEmpty)
            require(names.isNotEmpty()) { "请至少填写一种食物。" }
            require(names.size <= 100 && names.all { it.length <= 200 }) { "每餐最多 100 种食物，每个名称最多 200 字。" }
            val trimmedNote = note.trim()
            require(trimmedNote.length <= 2000) { "备注最多 2000 字。" }
            val input = JSONObject().put("occurred_on", date.toString()).put("time_zone", zone.id)
                .put("meal_type", mealType).put("items", JSONArray(names.map { JSONObject().put("name", it) }))
            if (trimmedNote.isNotEmpty()) input.put("note", trimmedNote)
            return JournalCommand("life.record_meal", input)
        }

        fun weight(date: LocalDate, zone: ZoneId, kilograms: String, note: String = ""): JournalCommand {
            val text = normalizeLifeAmountInput(kilograms).trim()
            require(text.matches(Regex("[0-9]{1,18}(?:\\.[0-9]{1,6})?"))) { "请填写公斤数，最多 6 位小数。" }
            val value = text.toBigDecimal()
            require(value.signum() > 0) { "体重须大于零。" }
            require(note.length <= 2000) { "备注最多 2000 字。" }
            return JournalCommand("health.record_measurement", JSONObject()
                .put("occurred_on", date.toString()).put("time_zone", zone.id)
                .put("metric", "weight").put("value", value.stripTrailingZeros().toPlainString()).put("unit", "kg").put("note", note.trim().ifEmpty { null }))
        }
    }
}

internal suspend fun readJournalMeals(date: LocalDate, get: suspend (String) -> JSONObject): List<JournalMeal> {
    val meals = linkedMapOf<String, JournalMeal>()
    val visited = mutableSetOf<String>()
    var cursor: String? = null
    do {
        val page = get("/api/meals?occurred_on=$date&limit=100" + (cursor?.let { "&cursor=${Uri.encode(it)}" } ?: ""))
        val rows = page.getJSONArray("items")
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            if (row.getString("occurred_on") != date.toString()) continue
            val id = row.getString("id")
            val items = row.getJSONArray("items")
            meals[id] = JournalMeal(id, row.getString("meal_type"), List(items.length()) { position ->
                items.getJSONObject(position).mealFoodForDisplay()
            }, row.nullableText("note"), runCatching { MealSnapshot.from(row) }.getOrNull(),
                row.mealSources().filter { it.imageId != null }.sortedByDescending { it.isMealPhoto }.distinctBy { it.imageId })
        }
        cursor = page.nullableText("next_cursor")
        check(cursor == null || cursor.isNotBlank() && cursor.length <= 1000 && visited.add(cursor)) { "餐食分页未能继续，请重试。" }
    } while (cursor != null)
    return meals.values.toList()
}

internal suspend fun readJournalWeights(
    to: LocalDate, period: Int = DEFAULT_WEIGHT_DAYS, get: suspend (String) -> JSONObject,
): WeightHistory {
    require(period in bodyTrendPeriods)
    val from = to.minusDays(period - 1L)
    val page = get("/api/health/trend?metric_key=weight&from=$from&to=$to&limit=1000")
    check(page.getString("metric_key") == "weight") { "服务返回了不同的指标。" }
    val rows = page.getJSONArray("points")
    val days = sortedMapOf<LocalDate, JournalWeight>()
    val measurements = mutableListOf<JournalWeight>()
    var otherUnits = 0
    // The Life trend endpoint returns oldest first, including its ordering of date-only readings.
    for (i in 0 until rows.length()) {
        val row = rows.getJSONObject(i)
        val day = LocalDate.parse(row.getString("occurred_on"))
        if (day < from || day > to) continue
        val value = row.getString("value").toDouble()
        val kg = when (row.getString("unit").trim().lowercase(Locale.ROOT)) {
            "kg", "公斤", "千克" -> value
            "g", "克" -> value / 1000
            "lb", "lbs", "磅" -> value * 0.45359237
            else -> { otherUnits++; continue }
        }
        check(kg.isFinite()) { "体重数值无法读取。" }
        val measurement = JournalWeight(row.getString("id"), day, kg, row.nullableText("occurred_at"), row.nullableText("source_kind"))
        days[day] = measurement
        measurements += measurement
    }
    return WeightHistory(days.values.toList(), measurements, page.getJSONObject("coverage").getBoolean("truncated"), otherUnits)
}

private fun JSONObject.nullableText(key: String): String? = if (isNull(key)) null else getString(key)
