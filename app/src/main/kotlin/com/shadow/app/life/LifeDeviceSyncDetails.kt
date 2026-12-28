package com.shadow.app.life

import com.shadow.app.ShadowEmptyState
import com.shadow.app.Mark

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.shadow.life.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.json.JSONObject

internal fun DeviceOwner.hasRecording() = LifeRecordingState.accountId == id &&
    LifeRecordingState.subjectId == subject && LifeRecordingState.generation == generation

internal fun DeviceOwner.hasLocation() = LifeLocationState.accountId == id &&
    LifeLocationState.subjectId == subject && LifeLocationState.generation == generation

private fun DeviceOwner.session(app: ShadowApp): ProductSession {
    val active = app.sessions.active()
    check(active != null && active.accountId == id && active.subjectId == subject && active.generation == generation) {
        "生活账号已变化，请重新打开设备页。"
    }
    app.checkLifeAccount(active)
    return active
}

internal fun changeRecordingPause(context: Context, owner: DeviceOwner, pause: Boolean) {
    owner.session(context.applicationContext as ShadowApp)
    check(owner.hasRecording() && LifeRecordingState.status == (if (pause) "recording" else "paused"))
    context.startService(DeviceCapture.Recording.serviceIntent(context, owner, false).setAction(if (pause) "pause" else "resume"))
}

@Composable internal fun LifeActiveCaptureBar(owner: DeviceOwner, open: () -> Unit) {
    val recording = LifeRecordingState.status.takeIf { owner.hasRecording() && it in setOf("recording", "paused", "finishing") }
    val location = owner.hasLocation() && LifeLocationState.running
    if (recording == null && !location) return
    val context = LocalContext.current
    var error by remember(owner) { mutableStateOf<String?>(null) }
    fun stop(capture: DeviceCapture) {
        try {
            owner.session(context.applicationContext as ShadowApp)
            context.startService(capture.serviceIntent(context, owner, true))
        } catch (_: RuntimeException) { error = "采集状态已变化，请打开设备页核对。" }
    }
    Surface(color = MaterialTheme.colorScheme.primaryContainer) {
        val controls = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onPrimaryContainer)
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            if (recording != null) Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = open, modifier = Modifier.weight(1f), colors = controls) {
                    Text(when (recording) { "paused" -> "录音已暂停"; "finishing" -> "正在保存录音"; else -> "正在录音" })
                }
                TextButton(onClick = { stop(DeviceCapture.Recording) }, enabled = recording != "finishing", colors = controls) { Text("结束录音") }
            }
            if (location) Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = open, modifier = Modifier.weight(1f), colors = controls) { Text("正在记录停留地点") }
                TextButton(onClick = { stop(DeviceCapture.Location) }, colors = controls) { Text("结束地点记录") }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

internal data class DeviceCheckpoint(val type: String, val device: String, val state: String, val position: String, val epoch: Long, val updated: String)
internal data class DeviceSource(val id: String, val title: String, val state: String, val checkpoints: List<DeviceCheckpoint>)

internal fun syncLabel(value: String) = when (value) {
    "health_connect" -> "Health Connect"; "samsung", "samsung_health" -> "Samsung Health"
    "scale", "xiaomi_scale" -> "体脂秤"; "money" -> "账本"; "capture" -> "采集"
    "attachment" -> "附件"; "record" -> "记录"; "granted" -> "已授权"; "denied" -> "未授权"
    "steps", "steps_interval" -> "步数"; "heart_rate" -> "心率"; "body", "body_composition" -> "体成分"
    "sleep" -> "睡眠"; "exercise", "workout" -> "运动"; "weight" -> "体重"; "distance" -> "距离"
    "file_import" -> "文件导入"; "legacy_health" -> "历史健康记录"; "rescan_required" -> "需要重新扫描"
    "revoked" -> "授权已撤销"; "active" -> "有效"; "expired" -> "已过期"; "pending" -> "等待同步"
    "permission" -> "权限不足"; "conflict" -> "版本冲突"; "file_missing" -> "本机文件缺失"
    "key_unavailable" -> "密钥不可用"; "too_large" -> "内容过大"; "validation" -> "数据未通过验证"
    "committed" -> "已完成"; "failed" -> "失败"; "reconciling" -> "核对中"
    "unverified" -> "回执未确认"; "transport" -> "传输中断"; "service_unavailable" -> "服务暂不可用"
    else -> value
}

internal fun QueueSummary.healthSubmissions(): List<String> = listOf(
    Triple("体脂秤", latestScaleState, latestScaleAt),
    Triple("Samsung Health", latestSamsungState, latestSamsungAt),
    Triple("Health Connect", latestHealthConnectState, latestHealthConnectAt),
).mapNotNull { (source, state, at) ->
    state ?: return@mapNotNull null
    val status = if (state == "committed") "服务端已接收" else syncLabel(state)
    val queued = at?.let { com.shadow.app.localTimestampLabel(it) }?.let { "$it 入队" }
    listOfNotNull(source, queued, status).joinToString(" · ")
}

internal fun deviceSources(data: JSONObject, zone: ZoneId = ZoneId.systemDefault()): List<DeviceSource> {
    val format = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(zone)
    return data.getJSONArray("items").mealRows().map { source ->
        val checkpoints = source.getJSONArray("cursors").mealRows().map { cursor ->
            val state = syncLabel(cursor.getString("state"))
            val updated = format.format(Instant.parse(cursor.getString("updated_at")))
            val type = cursor.getString("record_type")
            val device = cursor.getString("device_id")
            val position = if (cursor.isNull("cursor")) "无同步位置" else "已有同步位置"
            DeviceCheckpoint(type,device,state,position,cursor.getLong("sync_epoch"),updated)
        }
        DeviceSource(source.getString("id"), syncLabel(source.getString("source_type")) + " · " + source.getString("instance_key"),
            syncLabel(source.getString("permission_state")) + " · 第 ${source.getLong("sync_epoch")} 轮", checkpoints)
    }
}

@Composable internal fun DeviceSyncDetails(app: ShadowApp, owner: DeviceOwner, onOwnerChanged: () -> Unit, back: () -> Unit) {
    val ownerChanged by rememberUpdatedState(onOwnerChanged)
    DisposableEffect(app, owner) {
        val checkOwner = { if (runCatching { owner.session(app) }.isFailure) ownerChanged() }
        val unregister = app.sessions.onSessionChange(checkOwner)
        checkOwner()
        onDispose(unregister)
    }
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    var queueError by remember(revision) { mutableStateOf<String?>(null) }
    val queueFlow = remember(owner, revision) {
        kotlinx.coroutines.flow.flow {
            val session = owner.session(app)
            app.queue.observeStatus(session).onEach { app.checkLifeAccount(session) }.collect { emit(it) }
        }.catch { queueError = "无法读取本账号的离线队列，请重新读取。" }
    }
    val summary by queueFlow.collectAsStateWithLifecycle(initialValue = null)
    val workFlow = remember(app, owner) { WorkManager.getInstance(app).getWorkInfosForUniqueWorkFlow(SyncScheduler.workName(owner.id)) }
    val scheduledWork by workFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val syncing = scheduledWork.any { it.state == WorkInfo.State.RUNNING }
    val retryScheduled = scheduledWork.any { it.state == WorkInfo.State.ENQUEUED && it.runAttemptCount > 0 }
    var sourceError by remember(revision) { mutableStateOf<String?>(null) }
    var sources by remember(revision) { mutableStateOf<List<DeviceSource>?>(null) }
    LaunchedEffect(owner, revision) {
        try {
            val session = owner.session(app)
            sources = readLifeApi(app, session, "/api/health/sources") { deviceSources(it.readLifeJson()) }
        } catch (cancel: CancellationException) { throw cancel }
        catch (e: Exception) { sourceError = e.message ?: "无法读取健康来源。" }
    }
    var notice by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    fun update(clear: Boolean) {
        if (busy) return
        busy = true
        notice = null
        scope.launch {
            try {
                val count = withContext(Dispatchers.IO) {
                    val session = owner.session(app)
                    if (clear) LifeQueueReceipts.duringCleanup { watched ->
                        val retained = watched + MealPhotoVault(app).activeCommands(session)
                        app.queue.clearTerminal(session, retained) { app.checkLifeAccount(session) }
                    }
                    else app.queue.retry(session) { app.checkLifeAccount(session) }.also { app.checkLifeAccount(session); SyncScheduler.retryNow(app, owner.id) }
                }
                owner.session(app)
                notice = if (clear) "已清理 $count 项本机记录。" else "已安排同步，其中 $count 项失败记录重新入队。"
            } catch (cancel: CancellationException) { throw cancel }
            catch (e: Exception) { notice = e.message ?: "队列操作未完成，请重试。" }
            finally { busy = false }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("清理已结束的本机记录？") },
        text = { Text("将移除已完成和失败的队列记录及其本机附件。清理后，失败项无法再从此队列重试。待传、核对中和仍被任务使用的记录会保留。") },
        confirmButton = { TextButton(onClick = { confirm = false; update(true) }) { Text("确认清理", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } })

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        LifePageHeading("同步状态与离线队列", back, "返回设备")
        LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                DeviceSection("本机队列") {
                    val status = summary
                    when {
                        queueError != null -> JournalError(queueError.orEmpty()) { revision++ }
                        status == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        else -> {
                            if (syncing || status.waiting + status.reconciling + status.attachments + status.failed > 0)
                                OutlinedButton(onClick = { update(false) }, enabled = !busy && !syncing) { Text(if (syncing) "正在同步…" else "重试同步") }
                            if (!syncing && retryScheduled) Text("暂未同步完成，系统会自动重试。")
                            if (status.terminal > 0) TextButton(onClick = { confirm = true }, enabled = !busy) { Text("清理已结束记录") }
                            notice?.let { Text(it) }
                            LifeMetricGrid(listOf("待发送" to "${status.waiting} 项","回执核对" to "${status.reconciling} 项",
                                "待处理附件" to "${status.attachments} 项","已完成" to "${status.completed} 项","失败" to "${status.failed} 项"))
                            val submissions = status.healthSubmissions()
                            if (submissions.isNotEmpty()) {
                                Text("健康数据最近提交", style = MaterialTheme.typography.titleSmall)
                                submissions.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                                DataCaption("服务端接收后还需处理，健康记录可能稍后更新。")
                            }
                            for (failure in status.failures) Text(listOf(syncLabel(failure.source), syncLabel(failure.reason),
                                "${failure.count} 项").filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.bodySmall)

                        }
                    }
                }
            }
            item { DeviceSection("分项采集状态") {
                val active=remember(app,owner){runCatching { owner.session(app) }.getOrNull()}
                if(active!=null){
                    for ((source,name) in listOf("samsung" to "Samsung Health","health_connect" to "Health Connect")) {
                        Text(name,style=MaterialTheme.typography.titleSmall)
                        for((type,label) in listOf("sleep" to "睡眠","workout" to "运动","body" to "体重"))
                            CaptureStatusLine(app,active,"$source:$type",label)
                    }
                    DataCaption("回执只表示 Life 已接收对应样本。没有样本时，先核对原设备、数据类型授权与离线队列。")
                }
            } }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("健康数据来源", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = { revision++ }) { Text("刷新") }
                }
                when {
                    sourceError != null -> JournalError(sourceError.orEmpty()) { revision++ }
                    sources == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    sources!!.isEmpty() -> ShadowEmptyState(Mark.Health, "尚无已登记的健康来源。")
                }
            }
            items(sources.orEmpty(), key = { it.id }) { source ->
                DeviceSection(source.title) {
                    Text(source.state)
                    if (source.checkpoints.isEmpty()) Text("此来源暂无分项同步进度。", style = MaterialTheme.typography.bodySmall)
                    source.checkpoints.forEach { checkpoint ->
                        HorizontalDivider()
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(recordKindTitle(checkpoint.type) ?: syncLabel(checkpoint.type), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            Text(checkpoint.state, style = MaterialTheme.typography.labelLarge)
                        }
                        Text("${checkpoint.position} · 第 ${checkpoint.epoch} 轮", style = MaterialTheme.typography.bodyMedium)
                        Text(checkpoint.updated, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
