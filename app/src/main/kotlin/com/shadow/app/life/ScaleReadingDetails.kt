package com.shadow.app.life

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shadow.life.DeviceSyncStatus
import com.shadow.life.ShadowApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import org.json.JSONObject

internal data class ScaleMetric(val key: String, val value: String, val unit: String, val estimated: Boolean)
internal data class ScaleReadingDetails(val queueState: String?, val metrics: List<ScaleMetric>?)

internal fun scaleUploadLabel(state: String?): String? = when (state) {
    "pending" -> "等待上传"
    "uploading" -> "正在上传"
    "unknown" -> "正在核对回执"
    "committed" -> "已同步"
    "failed" -> "上传失败"
    "blocked" -> "同步已阻止"
    else -> null
}

internal fun scaleCommandMetrics(body: String, id: String, measuredAt: Long): List<ScaleMetric>? {
    val command = JSONObject(body)
    if (command.optString("command_id") != id || command.optString("capability") != "health.ingest_raw") return null
    val input = command.getJSONObject("input")
    if (input.optString("source_type") != "scale" || input.optString("record_type") != "body" ||
        input.optLong("record_version") != measuredAt) return null
    val rows = input.getJSONObject("payload").getJSONArray("observations")
    return List(rows.length()) { index ->
        val metric = rows.getJSONObject(index)
        ScaleMetric(metric.getString("metric_key"), metric.getString("value"), metric.getString("unit"), metric.optBoolean("autofilled"))
    }
}

@Composable internal fun latestScaleReading(app: ShadowApp, owner: DeviceOwner, status: DeviceSyncStatus): ScaleReadingDetails? {
    val id = status.scaleLastCommandId?.takeIf { status.scaleMeasurementSubject == owner.subject } ?: return null
    return key(owner, id, status.scaleMeasuredAt) {
        val flow = remember {
            val dao = app.database.commands()
            dao.observeCommandState(owner.id, owner.subject, id).map { state ->
                val session = app.sessions.active()
                if (session?.accountId != owner.id || session.subjectId != owner.subject || session.generation != owner.generation) return@map null
                val command = dao.command(id)?.takeIf {
                    it.accountId == owner.id && it.subjectId == owner.subject && it.capability == "health.ingest_raw"
                } ?: return@map ScaleReadingDetails(null, null)
                val metrics = runCatching { scaleCommandMetrics(app.queue.commandBody(command), id, status.scaleMeasuredAt) }.getOrNull()
                app.checkLifeAccount(session)
                ScaleReadingDetails(state, metrics)
            }.catch { emit(ScaleReadingDetails(null, null)) }.flowOn(Dispatchers.IO)
        }
        val details by flow.collectAsStateWithLifecycle(initialValue = null)
        details
    }
}
