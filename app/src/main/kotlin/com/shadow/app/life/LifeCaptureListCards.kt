package com.shadow.app.life

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val captureTime = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")

@Composable internal fun CaptureIntervalCard(row: JSONObject, zone: ZoneId, type: String?, open: () -> Unit) {
    val start = Instant.parse(row.getString("started_at"))
    val end = Instant.parse(row.getString("ended_at"))
    val seconds = Duration.between(start, end).seconds
    Surface(onClick = open, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            DataCaption(listOfNotNull(type, if (seconds >= 0) captureDuration(seconds) else null).joinToString(" · "))
            Text(row.getString("title"), style = MaterialTheme.typography.titleMedium)
            Text("${start.atZone(zone).format(captureTime)} — ${end.atZone(zone).format(captureTime)}", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable internal fun CaptureOrderCard(row: JSONObject, open: () -> Unit) {
    val fields = row.optJSONObject("fields") ?: row.travelText("fields")?.let { runCatching { JSONObject(it) }.getOrNull() }
    val title = fields?.travelText("merchant") ?: fields?.travelText("product") ?: row.getString("external_id")
    val paid = fields?.travelText("paid_amount")
    val meta = listOfNotNull(capturePlatforms[row.getString("platform")] ?: row.getString("platform"),
        captureState[row.getString("status")] ?: row.getString("status")).joinToString(" · ")
    Surface(onClick = open, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            DataCaption(meta)
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (paid != null) Text("实付 $paid" + fields.travelText("currency")?.let { " $it" }.orEmpty(), style = MaterialTheme.typography.titleLarge)
            if (row.optBoolean("conflict")) Text("来源有冲突", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelLarge)
        }
    }
}
