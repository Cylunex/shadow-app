package com.shadow.app.life

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import org.json.JSONObject

internal data class ItineraryEvent(val day: LocalDate?, val time: LocalTime?, val kind: String, val id: String?,
    val title: String, val detail: String?, val category: String)

internal fun travelItinerary(data: TravelData): List<ItineraryEvent> = buildList {
    fun addEvent(kind: String, id: String?, title: String, detail: String?, category: String, at: String?, date: String? = null) {
        val local = at?.let { runCatching { Instant.parse(it).atZone(data.zone) }.getOrNull() }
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
        val route = listOfNotNull(r.travelText("origin"), r.travelText("destination")).joinToString(" → ")
        val detail = listOfNotNull(state?.let { reservationStates[it] ?: it }, r.travelText("service_number"), route.ifBlank { null }).joinToString(" · ")
        addEvent("reservation", r.getString("id"), r.getString("title"), detail, "预订", r.travelText("starts_at"))
    }
    for (r in data.rows("segments").filter { it.isNull("voided_at") })
        addEvent("trip_segment", r.getString("id"), travelTitle("trip_segment",r), r.travelText("note"), "交通", r.travelText("starts_at"))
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
    val action = if (open == null) Modifier else Modifier.clickable(role = Role.Button, onClick = open)
    Row(Modifier.fillMaxWidth().then(action).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.widthIn(min = 64.dp, max = 94.dp)) {
            time?.let { Text(it, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary) }
            Text(category, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Box(Modifier.width(3.dp).height(24.dp).background(MaterialTheme.colorScheme.secondaryContainer))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            detail?.takeIf(String::isNotBlank)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

internal val itineraryTime: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

@Composable internal fun BagProgress(items: List<JSONObject>) {
    if (items.isEmpty()) return
    val packed = items.count { it.optString("state") == "packed" }
    val needed = items.count { it.optString("state") == "needed" }
    val skipped = items.count { it.optString("state") == "skipped" }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("已备好 $packed · 待准备 $needed · 跳过 $skipped", style = MaterialTheme.typography.titleSmall)
        if (packed + needed > 0) LinearProgressIndicator(progress = { packed.toFloat() / (packed + needed) }, modifier = Modifier.fillMaxWidth())
    }
}
