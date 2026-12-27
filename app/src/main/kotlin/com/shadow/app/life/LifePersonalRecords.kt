package com.shadow.app.life

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId

internal data class PersonalField(val key: String, val title: String, val type: String, val initial: String, val choices: Map<String,String>) {
    fun default(day: LocalDate, zone: ZoneId): String = when (initial) {
        "today" -> day.toString()
        "week" -> day.minusDays(6).toString()
        "zone" -> zone.id
        else -> initial
    }

    fun value(text: String, zone: ZoneId): Any = when (type) {
        "int" -> text.toInt()
        "seconds" -> text.toBigDecimal().movePointRight(3).intValueExact()
        "bool" -> text.toBooleanStrict()
        "id" -> text.also { require(Regex("[a-z][a-z0-9_]{7,127}").matches(it)) }
        "date" -> LocalDate.parse(text).toString()
        "zone" -> ZoneId.of(text).id
        "instant" -> personalTime(text, zone)
        "decimal" -> text.toBigDecimal().toPlainString()
        "choice" -> text.also { require(it in choices) }
        "evidence" -> {
            val parts = text.split(Regex("\\s+"))
            when(parts[0]) {
                "menu_photo" -> JSONObject().put("kind","menu_photo").put("library_item_id",parts.singleId(1))
                "meal_intake" -> JSONObject().put("kind","meal_intake").put("meal_id",parts.singleId(1)).put("intake_id",parts.singleId(2))
                else -> JSONObject().put("kind","note").put("note",text)
            }
        }
        "refs", "allocations", "points" -> JSONArray().apply {
            text.lineSequence().filter(String::isNotBlank).forEach { line ->
                val parts = line.trim().split(Regex("\\s+"),limit = 3)
                put(when (type) {
                    "refs" -> JSONObject().put("kind", parts[0]).put("id",parts.singleId(1))
                    "allocations" -> JSONObject().put("refund_entry_id",parts.singleId(0)).put("amount",parts[1].toBigDecimal().toPlainString())
                    else -> JSONObject().put("at",personalTime(parts[0],zone)).apply {
                        val severity = parts.getOrNull(1)?.toIntOrNull()
                        if (severity != null) put("severity",severity)
                        val note = if (severity != null) parts.getOrNull(2) else parts.drop(1).joinToString(" ")
                        if (!note.isNullOrBlank()) put("note",note)
                    }
                })
            }
        }
        else -> text
    }
}

private fun List<String>.singleId(index: Int) = get(index).also { require(Regex("[a-z][a-z0-9_]{7,127}").matches(it)) }

internal fun personalTime(text: String, zone: ZoneId): String {
    try {
        return OffsetDateTime.parse(text).toInstant().toString()
    } catch (_: java.time.format.DateTimeParseException) {
        // Without an explicit offset the local time must identify a unique instant.
    }
    val local = LocalDateTime.parse(text.replace(' ', 'T'))
    val offsets = zone.rules.getValidOffsets(local)
    require(offsets.size == 1) { "此当地时刻有时区歧义或不存在，请提供带时差的时刻。" }
    return local.toInstant(offsets.single()).toString()
}

internal data class PersonalAction(
    val title: String, val capability: String, val fields: List<PersonalField>, val path: String?,
    val rows: String, val nextKey: String, val pick: Map<String,String>, val edit: String?,
) {
    fun input(values: Map<String,String>, zone: ZoneId): JSONObject {
        val localZone = values["time_zone"]?.ifBlank { null }?.let { ZoneId.of(it) } ?: zone
        return JSONObject().apply {
            for (field in fields) {
                val text = values[field.key].orEmpty().trim()
                if (text.isNotEmpty()) put(field.key, try { field.value(text,localZone) }
                    catch (_: Exception) { error("请检查「${field.title}」的格式。") })
            }
            if (capability == "life.place_item" && !has("container_id")) put("container_id",JSONObject.NULL)
            if (capability == "life.record_meal") {
                val item = JSONObject().put("name",remove("dish")).put("food_ref_id",remove("food_ref_id"))
                remove("amount_g")?.let { item.put("amount_g",it).put("estimate",true).put("evidence_note","本次估重") }
                put("items",JSONArray().put(item))
            }
        }
    }
    fun uri(input: JSONObject, paging: Map<String,String>): String {
        val base = requireNotNull(path)
        require(base.matches(Regex("/api/[a-z/-]+")))
        val params = JSONObject(input.toString())
        paging.forEach(params::put)
        val keys = params.keys().asSequence().toList()
        return if (keys.isEmpty()) base else base + keys.joinToString("&", prefix = "?") {
            Uri.encode(it) + "=" + Uri.encode(params.get(it).toString())
        }
    }
}

internal data class PersonalGroup(val title: String, val actions: List<PersonalAction>)
private fun JSONObject.strings() = keys().asSequence().associateWith { get(it).toString() }
private fun JSONArray.records() = List(length(), ::getJSONObject)
internal fun personalGroups(file: String): List<PersonalGroup> = JSONArray(file).records().map { group ->
    PersonalGroup(group.getString("title"),group.getJSONArray("actions").records().map { action ->
        PersonalAction(action.getString("title"),action.getString("cap"),action.getJSONArray("fields").records().map { field ->
            PersonalField(field.getString("key"),field.getString("label"),field.getString("type"),field.optString("initial"),
                field.optJSONObject("choices")?.strings().orEmpty())
        },action.optString("path").ifEmpty { null },action.optString("rows"),action.optString("nextParam","after_id"),
            action.optJSONObject("pick")?.strings().orEmpty(),action.optJSONObject("edit")?.getString("cap"))
    })
}

internal data class PersonalResults(val rows: List<JSONObject>, val next: Map<String,String>, val summary: List<Pair<String,String>> = emptyList())

internal fun PersonalAction.page(body: JSONObject, offset: Int): PersonalResults {
    val list = if (rows == "ticket") listOf(body) else body.getJSONArray(rows).records()
    val next = when {
        !body.isNull("next_cursor") -> mapOf("cursor" to body.getString("next_cursor"))
        !body.isNull("next_offset") -> mapOf("offset" to body.getInt("next_offset").toString())
        body.opt("next") is JSONObject -> body.getJSONObject("next").strings()
        body.opt("next") is String -> mapOf(nextKey to body.getString("next"))
        body.optBoolean("more_$rows") && list.isNotEmpty() -> mapOf("offset" to (offset+list.size).toString())
        else -> emptyMap()
    }
    val summary = when (capability) {
        "money.reconcile_expenses" -> listOfNotNull(
            body.reviewText("gross_amount")?.let { "正式支出" to listOfNotNull(it.decimalText(), body.reviewText("currency")).joinToString(" ") },
            body.reviewText("confirmed_expenses")?.let { "已确认" to "$it 笔" },
            body.reviewText("candidate_groups")?.let { "待核对同额记录" to "$it 组" })
        "health.evening_sleep" -> listOf("evening" to "晚间训练后", "rest" to "休息日后").mapNotNull { (key, label) ->
            val group = body.optJSONObject(key) ?: return@mapNotNull null
            val value = durationLabel(group.reviewText("average_minutes"))?.let { "次晨平均 $it" } ?: "没有已知睡眠时长"
            label to listOfNotNull(value, group.reviewText("samples")?.let { "$it 个样本" }, group.reviewText("missing")?.let { "缺 $it 天" }).joinToString(" · ")
        }
        else -> emptyList()
    }
    return PersonalResults(list, next, summary)
}

internal fun personalPicked(row: JSONObject, key: String, source: String): String {
    if (row.isNull(source)) return ""
    val data = row.optJSONArray(source)?.records().orEmpty()
    return when (key) {
        "start_ms", "end_ms" -> row.getLong(source).toBigDecimal().movePointLeft(3).stripTrailingZeros().toPlainString()
        "allocations" -> data.filter { it.optString("allocated").toBigDecimalOrNull()?.signum() == 1 }
            .joinToString("\n") { it.getString("refund_entry_id")+" "+it.getString("allocated") }
        "points" -> data.joinToString("\n") { p -> listOf("at","severity","note").mapNotNull { if (p.isNull(it)) null else p.get(it).toString() }.joinToString(" ") }
        "refs" -> data.joinToString("\n") { it.getString("kind")+" "+it.getString("id") }
        else -> row.get(source).toString()
    }
}

internal fun PersonalAction.target(row: JSONObject, context: Map<String,String>): DayRecordTarget? {
    fun id(key:String) = if (row.isNull(key)) "" else row.getString(key)
    val target = when (capability) {
        "library.records" -> Triple("library_item",id("id"),null)
        "library.saved_filters" -> Triple("saved_filter",id("id"),null)
        "life.merchant_menu" -> Triple("merchant_dish",id("id"),null)
        "life.clips" -> Triple("recording_clip",id("id"),null)
        "health.records" -> Triple(id("kind"),id("id"),null)
        "health.route_comparison" -> Triple("workout_session",id("id"),null)
        "health.lab_results" -> Triple("lab_result",id("id"),null)
        "health.episodes" -> Triple("health_episode",id("id"),null)
        "travel.records" -> Triple("trip",id("id"),null)
        "travel.diary" -> Triple("diary",id("id"),context["trip_id"])
        "life.purchase_prices" -> Triple("purchase",id("record_id"),null)
        "money.return_cases" -> Triple("return_case",id("id"),null)
        "life.containers" -> if (rows == "items") Triple("owned_item",id("id"),null) else Triple("container",id("id"),null)
        "life.offline_day" -> Triple("activity_capture",id("id"),null)
        else -> return null
    }
    return runCatching { dayRecordForCard(target.first,target.second,target.third) }.getOrNull()
}

internal enum class PersonalSource(val kind:String, val capability:String, val rows:String, val key:String, val endpoint:String) {
    Filter("saved_filter","library.saved_filters","items","id","/api/library/saved-filters"),
    Dish("merchant_dish","life.merchant_menu","items","food_id","/api/life/merchant-menu"),
    Clip("recording_clip","life.clips","items","id","/api/life/clips"),
    Container("container","life.containers","containers","id","/api/life/containers");

    fun path(id:String):String {
        require(Regex("[a-z][a-z0-9_]{7,127}").matches(id))
        return "$endpoint?$key=$id&limit=1"
    }
    fun record(body:JSONObject,id:String):JSONObject =
        requireNotNull(body.getJSONArray(rows).records().singleOrNull()?.takeIf { it.optString("id") == id }) { "这条记录已不可用。" }
    companion object { fun find(kind:String?) = entries.firstOrNull { it.kind == kind } }
}
