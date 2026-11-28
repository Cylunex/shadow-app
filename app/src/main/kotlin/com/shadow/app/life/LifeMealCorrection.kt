package com.shadow.app.life

import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

internal data class MealSnapshot(
    val id: String, val revision: Int, val date: LocalDate, val occurredAt: String?, val zone: String,
    val type: String, val note: String?,
) {
    fun json() = JSONObject().put("id", id).put("revision", revision).put("occurred_on", date.toString())
        .put("occurred_at", occurredAt ?: JSONObject.NULL).put("time_zone", zone).put("meal_type", type)
        .put("note", note ?: JSONObject.NULL)

    fun correct(type: String, note: String): JournalCommand {
        val clean = note.trim().ifEmpty { null }
        require(clean.orEmpty().length <= 2000) { "备注最多 2000 字。" }
        require(type in listOf("breakfast", "lunch", "dinner", "snack", "other")) { "请选择餐别。" }
        require(type != this.type || clean != this.note) { "餐别和备注与原记录相同。" }
        val input = JSONObject().put("meal_id", id).put("expected_revision", revision)
            .put("occurred_on", date.toString()).put("time_zone", zone).put("meal_type", type)
            .put("reason", "在 Shadow 餐食详情中更正餐别或备注")
        if (occurredAt != null) input.put("occurred_at", occurredAt)
        if (clean != null) input.put("note", clean)
        return JournalCommand("life.correct_meal", input)
    }

    companion object {
        fun from(row: JSONObject, idKey: String = "id"): MealSnapshot {
            // Absent properties may mean the server omitted a section. Do not interpret that
            // as an intentional blank, since correct_meal replaces both note and occurred_at.
            require(row.has("occurred_at") && row.has("note"))
            val id = row.getString(idKey)
            require(Regex("[a-z][a-z0-9_]{7,127}").matches(id))
            val revision = row.getInt("revision")
            require(revision > 0)
            val zone = row.getString("time_zone")
            ZoneId.of(zone)
            return MealSnapshot(id, revision, LocalDate.parse(row.getString("occurred_on")),
                if (row.isNull("occurred_at")) null else row.getString("occurred_at"), zone, row.getString("meal_type"),
                if (row.isNull("note")) null else row.getString("note"))
        }
    }
}
