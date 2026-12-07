package com.shadow.app.life

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.app.ShadowCard
import com.shadow.life.PendingAttachment
import com.shadow.life.PendingCommand
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal data class OrderCaptureProgress(
    val batchId: String,
    val savedAt: Instant,
    val expected: Int,
    val received: Int,
    val recognized: Int,
    val stage: String,
    val receivedAt: Instant?,
    val recognizedAt: Instant?,
    val savedLocally: Boolean,
) {
    val pending get() = stage in setOf("pending", "uploading", "received", "queued", "running")
}

private data class QueuedOrderPart(val batchId:String,val commandId:String,val at:Instant,val count:Int,val state:String)
private val commandBatch = Regex("^cmd_(order_[a-f0-9]{32})(?:_([0-9]+))?$")
private val segmentCount = Regex("第\\s*\\d+/(\\d+)\\s*[段屏]")
private fun JSONObject.orderTime(key: String): Instant? = travelText(key)?.let { runCatching { Instant.parse(it) }.getOrNull() }

internal fun orderCaptureProgress(
    attachments: List<PendingAttachment>, commands: List<PendingCommand>, originals: List<JSONObject>,
    day: LocalDate, zone: ZoneId,
): List<OrderCaptureProgress> {
    val queued = attachments.mapNotNull { attachment ->
        val id = commandBatch.matchEntire(attachment.commandId)?.groupValues?.get(1) ?: return@mapNotNull null
        if (attachment.capturedOn != day.toString()) return@mapNotNull null
        val count = segmentCount.find(attachment.displayName)?.groupValues?.get(1)?.toIntOrNull() ?: 1
        QueuedOrderPart(id, attachment.commandId, Instant.ofEpochMilli(attachment.createdAt), count, attachment.state)
    }.groupBy { it.batchId }
    val registered = commands.filter {
        commandBatch.matches(it.commandId) && Instant.ofEpochMilli(it.createdAt).atZone(zone).toLocalDate() >= day
    }.groupBy { commandBatch.matchEntire(it.commandId)!!.groupValues[1] }
    val server = originals.mapNotNull { original ->
        val progress = original.optJSONObject("order_screenshot") ?: return@mapNotNull null
        val batch = progress.travelText("batch_id") ?: progress.travelText("order_id") ?: return@mapNotNull null
        batch to (original to progress)
    }.groupBy({ it.first }, { it.second })
    val batches = queued.keys + server.keys + registered.filter { (_, rows) ->
        rows.any { Instant.ofEpochMilli(it.createdAt).atZone(zone).toLocalDate() == day && it.state != "committed" }
    }.keys
    return batches.mapNotNull { batch ->
        val local = queued[batch].orEmpty()
        val writes = registered[batch].orEmpty()
        val remote = server[batch].orEmpty()
        val states = local.map { it.state } + writes.map { it.state }
        val remoteStates = remote.map { it.second.optString("recognition") }
        val received = maxOf(remote.size, writes.count { it.state == "committed" })
        val expected = maxOf(local.maxOfOrNull { it.count } ?: 0,
            remote.maxOfOrNull { it.second.optInt("parts", 1) } ?: 0,
            (writes.map { it.commandId } + local.map { it.commandId }).distinct().size, received, 1)
        val recognized = remoteStates.count { it == "completed" }
        val stage = when {
            recognized >= expected -> "completed"
            states.any { it == "failed" || it == "blocked" } -> "upload_failed"
            received < expected && "uploading" in states -> "uploading"
            received < expected -> "pending"
            "running" in remoteStates -> "running"
            "queued" in remoteStates -> "queued"
            "failed" in remoteStates -> "recognition_failed"
            remote.size == expected && remoteStates.all { it == "saved" } -> "saved"
            remote.size == expected && remoteStates.all { it in setOf("saved", "completed") } -> "partly_saved"
            "unavailable" in remoteStates -> "unavailable"
            else -> "received"
        }
        val localAt = (local.map { it.at } + writes.map { Instant.ofEpochMilli(it.createdAt) }).minOrNull()
        val receivedAt = remote.mapNotNull { it.second.orderTime("received_at") }
        val recognizedAt = remote.mapNotNull { it.second.orderTime("recognized_at") }
        val savedAt = localAt ?: remote.mapNotNull { it.first.orderTime("captured_at") }.minOrNull()
            ?: receivedAt.minOrNull() ?: recognizedAt.minOrNull() ?: return@mapNotNull null
        OrderCaptureProgress(batch, savedAt, expected, received, recognized, stage,
            receivedAt.maxOrNull(), recognizedAt.maxOrNull(), localAt != null)
    }.sortedByDescending { it.savedAt }
}

@Composable internal fun OrderCaptureProgressCard(progress: OrderCaptureProgress, model: LifeCaptureModel, syncEnabled: Boolean,
    openQueue: () -> Unit) {
    val stage = when (progress.stage) {
        "pending" -> if(syncEnabled) "本地已保存，等待上传" else "本地已保存，采集同步已暂停"
        "uploading" -> "正在上传"
        "upload_failed" -> "上传遇到问题"
        "running" -> "正在识别"
        "queued" -> "服务端已排队识别"
        "recognition_failed" -> "部分截图识别失败"
        "completed" -> "识别完成"
        "saved" -> "服务端已收到，仅保存原件"
        "partly_saved" -> "部分截图已识别，其余仅保存原件"
        "unavailable" -> "服务端已收到，暂未能安排识别"
        else -> "服务端已收到，等待识别"
    }
    ShadowCard(padding = 12.dp) {
        Text(stage)
        val count = if (progress.received < progress.expected || progress.stage in setOf("saved", "partly_saved"))
            progress.received else progress.recognized
        LinearProgressIndicator(progress = { (count.toFloat() / progress.expected).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
        DataCaption("已收到 ${progress.received}/${progress.expected} 段 · 已识别 ${progress.recognized}/${progress.expected} 段")
        val saved = (if(progress.savedLocally) "本地入队 " else "采集 ") + captureClock(model, progress.savedAt.toString())
        val received = progress.receivedAt?.let { "收到 " + captureClock(model, it.toString()) }
        val recognized = progress.recognizedAt?.let { "识别 " + captureClock(model, it.toString()) }
        DataCaption(listOfNotNull(saved, received, recognized).joinToString(" · "))
        if (progress.stage == "upload_failed" || progress.stage == "pending" && !syncEnabled) {
            TextButton(onClick = openQueue) { Text("查看同步队列") }
        } else if (progress.stage in setOf("recognition_failed", "unavailable")) {
            TextButton(onClick = model::resume, enabled = !model.refreshing) { Text("刷新识别状态") }
        }
    }
}
