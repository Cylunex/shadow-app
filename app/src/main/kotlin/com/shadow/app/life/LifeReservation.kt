package com.shadow.app.life

import org.json.JSONObject
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder

internal val reservationKinds = linkedMapOf("rail" to "铁路", "flight" to "航班", "hotel" to "住宿", "restaurant" to "餐厅", "activity" to "活动", "other" to "其他")
internal val reservationStates = linkedMapOf("pending" to "待确认", "waitlisted" to "候补", "confirmed" to "已确认", "changed" to "已改签", "cancelled" to "已取消", "refunded" to "已退款")
internal val reservationFields = linkedMapOf("origin" to "出发地", "destination" to "目的地", "service_number" to "班次或航班号",
    "confirmation_code" to "确认码", "seat" to "座位")
private val localTime = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")
private val utcMicros = DateTimeFormatterBuilder().appendInstant(6).toFormatter()
internal const val VOID_RESERVATION = "travel.void_reservation"

internal fun reservationSupportsForeignFare(capability: JSONObject): Boolean =
    capability.optJSONObject("input_schema")?.optJSONObject("properties")?.optJSONObject("fare")
        ?.optJSONArray("anyOf")?.mealRows()?.any { it.optJSONObject("properties")?.has("source_scale") == true } == true

internal data class ReservationRecord(val tripId: String, val tripTitle: String, val zone: ZoneId, val row: JSONObject?, val writableTrip: Boolean) {
    val canEdit get() = writableTrip && (row == null || row.has("confirmation_code") && row.has("seat"))
    fun localStamp(instant: String?): String = instant?.let { Instant.parse(it).atZone(zone).format(localTime) }.orEmpty()
    fun form(): JSONObject {
        val draft = JSONObject().put("reservation_type",row?.getString("reservation_type") ?: "rail")
            .put("title",row?.getString("title").orEmpty()).put("state",row?.getString("state") ?: "confirmed")
            .put("visibility",row?.getString("visibility") ?: "private").put("starts_at",localStamp(row?.mealText("starts_at")))
            .put("ends_at",localStamp(row?.mealText("ends_at"))).put("fareDate",LocalDate.now(zone).toString())
        for (key in reservationFields.keys) row?.mealText(key)?.let { draft.put(key,it) }
        return draft
    }
    private fun instant(text: String?, before: String?): Instant? {
        val value = text?.trim().orEmpty()
        if (value.isBlank()) return null
        if (before != null && value == localStamp(before)) return Instant.parse(before)
        val withOffset = runCatching { OffsetDateTime.parse(value) }.getOrNull()
        if (withOffset != null) {
            require(withOffset.offset in zone.rules.getValidOffsets(withOffset.toLocalDateTime())) { "时间偏移量与旅程时区不符。" }
            require(withOffset.nano % 1000 == 0) { "时间最多保留六位小数秒。" }
            return withOffset.toInstant()
        }
        val wall = runCatching { LocalDateTime.parse(value.replace(' ', 'T')) }.getOrNull()
            ?: throw IllegalArgumentException("时间请按 年-月-日 时:分 填写。")
        require(wall.nano % 1000 == 0) { "时间最多保留六位小数秒。" }
        val offsets = zone.rules.getValidOffsets(wall)
        require(offsets.isNotEmpty()) { "这个时刻处于夏令时跳时，请选择有效时间。" }
        require(offsets.size == 1) { "该时刻重复，请带上偏移量，例如 ${wall}${offsets.first()}。" }
        return wall.toInstant(offsets.single())
    }
    fun command(form: JSONObject): JournalCommand {
        require(canEdit) { "该预订的私密字段对当前账号不可见。" }
        val kind = form.getString("reservation_type")
        val state = form.getString("state")
        val visibility = form.getString("visibility")
        require(kind in reservationKinds && state in reservationStates && visibility in setOf("private","shared"))
        val title = form.mealText("title")
        require(title != null && title.length <= 200) { "请填写预订名称，最多 200 字。" }
        val input = JSONObject().put("title",title).put("reservation_type",kind).put("state",state).put("visibility",visibility)
        val start = instant(form.mealText("starts_at"),row?.mealText("starts_at"))
        val end = instant(form.mealText("ends_at"),row?.mealText("ends_at"))
        require(start == null || end == null || end >= start) { "结束时间不能早于开始时间。" }
        start?.let { input.put("starts_at",utcMicros.format(it)) }
        end?.let { input.put("ends_at",utcMicros.format(it)) }
        for ((key,label) in reservationFields) {
            form.mealText(key)?.let {
                require(it.length <= if (key in setOf("origin","destination")) 200 else 100) { "$label 过长。" }
                input.put(key,it)
            }
        }
        if (row != null) {
            input.put("reservation_id",row.getString("id")).put("expected_revision",row.getInt("revision")).put("reason","在 Shadow 更正旅程预订登记")
            return JournalCommand("travel.correct_reservation",input)
        }
        if (form.optBoolean("hasFare")) {
            val paid = LocalDate.parse(form.getString("fareDate"))
            val money = LifeMoneyInput(paid, "expense", form.optString("fare"), form.optString("fareCurrency", "CNY")).command(zone).input
            money.remove("entry_type")
            input.put("fare", money)
        }
        return JournalCommand("travel.add_reservation",input.put("trip_id",tripId))
    }
    fun voidCommand(reason: String): JournalCommand {
        require(canEdit && row != null) { "当前预订不可作废。" }
        val explanation = reason.trim()
        require(explanation.length in 1..500) { "请填写作废原因，最多 500 字。" }
        return JournalCommand(VOID_RESERVATION, JSONObject().put("reservation_id", row.getString("id"))
            .put("expected_revision", row.getInt("revision")).put("reason", explanation))
    }
    fun json() = JSONObject().put("tripId",tripId).put("tripTitle",tripTitle).put("zone",zone.id).put("row",row ?: JSONObject.NULL).put("writableTrip",writableTrip)
    companion object {
        fun restore(data: String): ReservationRecord = JSONObject(data).let { ReservationRecord(it.getString("tripId"),it.getString("tripTitle"),ZoneId.of(it.getString("zone")),it.optJSONObject("row"), it.optBoolean("writableTrip")) }
        fun read(tripId: String, reservationId: String?, json: JSONObject, subjectId: String): ReservationRecord {
            val trip = json.getJSONObject("trip")
            check(trip.getString("id") == tripId) { "返回的旅程与来源不符。" }
            val row = reservationId?.let { id ->
                json.getJSONArray("reservations").mealRows().singleOrNull { it.getString("id") == id && it.getString("trip_id") == tripId }
                    ?: error("此预订已不存在或当前账号不可见。")
            }
            val writable = json.optJSONArray("members")?.mealRows()?.any {
                it.mealText("member_id") == subjectId && it.mealText("role") in setOf("owner", "editor")
            } == true
            return ReservationRecord(tripId,trip.getString("title"),ZoneId.of(trip.getString("time_zone")),row,writable)
        }
    }
}
