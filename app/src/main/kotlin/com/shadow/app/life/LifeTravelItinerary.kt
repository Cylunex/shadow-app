package com.shadow.app.life

import com.shadow.app.Mark
import com.shadow.app.ShadowCard

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import org.json.JSONObject

internal data class ItineraryEvent(val day: LocalDate?, val time: LocalTime?, val kind: String, val id: String?,
    val title: String, val detail: String?, val category: String)

internal fun travelItinerary(data: TravelData): List<ItineraryEvent> = buildList {
    fun localStamp(value: String?) = value?.let { runCatching { Instant.parse(it).atZone(data.zone) }.getOrNull() }
    fun endCaption(row: JSONObject, label: String): String? {
        val start = localStamp(row.travelText("starts_at"))
        val end = localStamp(row.travelText("ends_at")) ?: return null
        val time = end.format(itineraryTime)
        return "$label ${if (start?.toLocalDate() == end.toLocalDate()) time else "${end.toLocalDate()} $time"}"
    }
    fun addEvent(kind: String, id: String?, title: String, detail: String?, category: String, at: String?, date: String? = null) {
        val local = localStamp(at)
        val day = local?.toLocalDate() ?: date?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        add(ItineraryEvent(day, local?.toLocalTime(), kind, id, title, detail, category))
    }
    for (plan in data.rows("day_plans")) {
        val stops = plan.travelRows("items")
        val id = plan.getString("id")
        val day = plan.getString("plan_date")
        if (stops.isEmpty()) addEvent("day_plan", id, "当日日程", "尚未安排停留", "日程", null, day)
        stops.forEachIndexed { index, stop ->
            addEvent("day_plan", id, stop.getString("title"), stop.travelText("note"), "停留 ${index + 1}", stop.travelText("starts_at"), day)
        }
    }
    for (r in data.rows("reservations")) {
        val state = r.travelText("state")
        val type = r.travelText("reservation_type")
        val hotel = type == "hotel"
        val route = listOfNotNull(r.travelText("origin"), r.travelText("destination")).joinToString(" → ")
        val end = endCaption(r, when (type) { "hotel" -> "退房"; "rail", "flight" -> "到达"; else -> "结束" })
        val detail = listOfNotNull(state?.let { reservationStates[it] ?: it }, r.travelText("service_number"), route.ifBlank { null }, end)
            .joinToString(" · ")
        val id = r.getString("id")
        val title = r.getString("title")
        addEvent("reservation", id, title, detail, if (hotel) "入住" else "预订", r.travelText("starts_at"))
        val checkout = r.travelText("ends_at")?.takeIf { hotel && state in setOf("confirmed", "pending", "changed") }
        val checkinDay = localStamp(r.travelText("starts_at"))?.toLocalDate()
        val checkoutDay = localStamp(checkout)?.toLocalDate()
        if (checkinDay != null && checkoutDay != null && checkinDay < checkoutDay) {
            addEvent("reservation", id, title, reservationStates[state], "退房", checkout)
        }
    }
    for (r in data.rows("segments").filter { it.isNull("voided_at") }) {
        val detail = listOfNotNull(endCaption(r, "到达"), r.travelText("note")).joinToString(" · ")
        addEvent("trip_segment", r.getString("id"), travelTitle("trip_segment", r), detail, "交通", r.travelText("starts_at"))
    }
    for (r in data.rows("connections"))
        addEvent("connection", r.getString("id"), travelTitle("connection",r), r.travelText("travel_minutes")?.let { "预计 $it 分钟" },
            "衔接", r.travelText("departure_at"), r.travelText("plan_date"))
    for (r in data.rows("destinations")) r.travelText("name")?.let {
        addEvent("destination", null, it, listOfNotNull(r.travelText("address"), r.travelText("entrance")).joinToString(" · "),
            "目的地", null, r.travelText("on_date"))
    }
    for (r in data.rows("visits")) addEvent("visit", r.getString("id"), r.getString("place_name"), r.travelText("note"),
        "实际到访", r.travelText("occurred_at"), r.travelText("occurred_on"))
}.sortedWith(compareBy<ItineraryEvent>({ it.day == null }, { it.day }, { it.time == null }, { it.time }))

@Composable internal fun ItineraryLine(time: String?, category: String, title: String, detail: String?, open: (() -> Unit)? = null) {
    ShadowCard(onClick = open, padding = 12.dp) {
        ItineraryLineContent(time, category, title, detail)
    }
}

@Composable internal fun ItineraryLineContent(time: String?, category: String, title: String, detail: String?) {
    val mark = when (category) {
        "交通", "衔接" -> Mark.Travel
        "预订", "入住", "退房" -> Mark.Investment
        "实际到访", "目的地" -> Mark.Health
        else -> Mark.Life
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val timeColumn = (64.dp * androidx.compose.ui.platform.LocalDensity.current.fontScale).coerceIn(64.dp, 88.dp)
        Column(Modifier.width(timeColumn), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            time?.let { Text(it, style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum")) }
            Surface(color = mark.accent, contentColor = mark.onAccent, shape = MaterialTheme.shapes.small) {
                Text(category, Modifier.padding(horizontal = 7.dp, vertical = 2.dp), style = MaterialTheme.typography.labelMedium)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            detail?.takeIf(String::isNotBlank)?.let { DataCaption(it) }
        }
    }
}

internal val itineraryTime: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

@Composable internal fun BagProgress(items: List<JSONObject>) {
    if (items.isEmpty()) return
    val packed = items.count { it.optString("state") == "packed" }
    val needed = items.count { it.optString("state") == "needed" }
    val skipped = items.count { it.optString("state") == "skipped" }
    ShadowCard(padding = 14.dp) {
        Text("已备好 $packed · 待准备 $needed · 跳过 $skipped", style = MaterialTheme.typography.titleSmall)
        if (packed + needed > 0) LinearProgressIndicator(progress = { packed.toFloat() / (packed + needed) }, modifier = Modifier.fillMaxWidth(),
            color = if (needed == 0) Mark.Health.accent else Mark.Travel.accent,
            trackColor = MaterialTheme.colorScheme.outlineVariant, drawStopIndicator = {})
    }
}
