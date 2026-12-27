package com.shadow.app.life

import com.shadow.app.ShadowCard

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import com.shadow.app.Mark
import java.time.Instant
import java.time.ZoneId

@Composable internal fun CaptureIntervalCard(row: JSONObject, zone: ZoneId, type: String?, open: () -> Unit) {
    val start = Instant.parse(row.getString("started_at"))
    val end = Instant.parse(row.getString("ended_at"))
    ShadowCard(onClick = open, padding = 0.dp) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            if (type != null) DataCaption(type)
            Text(row.getString("title"), style = MaterialTheme.typography.titleMedium)
            LifeTimeBand(start, end, zone, Mark.Library)
        }
    }
}

@Composable internal fun CaptureOrderCard(row: JSONObject, open: () -> Unit) {
    val fields = row.optJSONObject("fields") ?: row.travelText("fields")?.let { runCatching { JSONObject(it) }.getOrNull() }
    val title = fields?.travelText("merchant") ?: fields?.travelText("product") ?: row.getString("external_id")
    val paid = fields?.travelText("paid_amount")
    val meta = listOfNotNull(capturePlatforms[row.getString("platform")] ?: row.getString("platform"),
        row.getString("status").let { if(it=="completed") "已完成" else captureState[it] } ?: row.getString("status")).joinToString(" · ")
    ShadowCard(onClick = open, padding = 0.dp) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            DataCaption(meta)
            Text(title, style = MaterialTheme.typography.titleMedium)
            val result = row.currentPayment()
            if (result != null) {
                PaymentFacts(result)
                fields?.travelText("payment_method_label")?.let { DataCaption("页面扣款方式 · $it") }
            }
            else {
                if (paid != null) Text("实付 $paid" + fields.travelText("currency")?.let { " $it" }.orEmpty(), style = MaterialTheme.typography.titleLarge)
                if (row.optBoolean("conflict")) Text("来源有冲突", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelLarge)
                else if (row.matchesOrderFilter("待核对")) Text("待核对，请打开详情查看原文")
            }
        }
    }
}
