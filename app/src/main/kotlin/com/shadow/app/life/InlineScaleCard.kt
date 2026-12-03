package com.shadow.app.life

import com.shadow.app.MarkIcon

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shadow.app.Mark
import com.shadow.app.MarkTile
import com.shadow.app.ShadowCard
import com.shadow.life.DeviceSyncStatus
import com.shadow.life.ScaleScanService
import com.shadow.life.ShadowApp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch

@Composable internal fun ScaleCardRow(caption: String, label: String? = null, action: (() -> Unit)? = null,
    measuring: Boolean = false, details: @Composable ColumnScope.() -> Unit = {}) {
    ShadowCard(padding = 0.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
            val tap = if (action == null) Modifier else Modifier.clickable(role = Role.Button, onClickLabel = label, onClick = action)
            Row(Modifier.fillMaxWidth().then(tap).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (measuring) Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.fillMaxSize(), strokeWidth = 2.dp, color = Mark.Scale.ink, trackColor = Mark.Scale.wash)
                    MarkIcon(Mark.Scale, Modifier.size(19.dp))
                } else MarkTile(Mark.Scale, 34.dp)
                Column(Modifier.weight(1f)) {
                    Text("小米体脂秤", style = MaterialTheme.typography.titleMedium)
                    DataCaption(caption)
                }
                if (label != null) Surface(shape = CircleShape, color = Mark.Scale.wash,
                    contentColor = Mark.Scale.ink) {
                    Text(label, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.labelLarge)
                }
            }
            details()
        }
    }
}

@Composable internal fun InlineScaleCard(app: ShadowApp, owner: DeviceOwner) = key(owner.id, owner.subject, owner.generation) {
    val context = LocalContext.current
    val capture = DeviceCapture.Scale
    val status by remember(app, owner) { app.deviceSync.observe(owner.id).catch { emit(DeviceSyncStatus()) } }
        .collectAsStateWithLifecycle(initialValue = DeviceSyncStatus())
    val running by ScaleScanService.progress.collectAsStateWithLifecycle()
    val live = running?.takeIf { it.accountId == owner.id && it.subjectId == owner.subject && it.generation == owner.generation }
    val revision = status.scaleUpdatedAt to status.scaleState
    var previousRevision by rememberSaveable { mutableStateOf<Pair<Long, String>?>(null) }
    var starting by rememberSaveable { mutableStateOf(false) }
    var awaitingPermission by rememberSaveable { mutableStateOf(false) }
    var notice by rememberSaveable { mutableStateOf<String?>(null) }
    fun currentOwner(): Boolean {
        val s = runCatching { app.sessions.active() }.getOrNull()
        return (s?.accountId == owner.id && s.subjectId == owner.subject && s.generation == owner.generation).also {
            if (!it) notice = "生活账号已变化，请重新称重。"
        }
    }
    fun granted(permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    fun control(stop: Boolean) {
        if (!currentOwner()) return
        notice = null
        try {
            val intent = capture.serviceIntent(context, owner, stop)
            if (stop) context.startService(intent) else {
                previousRevision = revision
                starting = true
                ContextCompat.startForegroundService(context, intent)
            }
        } catch (_: RuntimeException) {
            starting = false
            notice = "系统未能启动或停止扫描，请检查权限后重试。"
        }
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (awaitingPermission) {
            awaitingPermission = false
            if (capture.allowed(Build.VERSION.SDK_INT, ::granted)) control(false)
            else notice = "请允许蓝牙扫描权限后再称重。"
        }
    }
    fun start() {
        if (!currentOwner() || awaitingPermission || starting || live != null) return
        if (capture.allowed(Build.VERSION.SDK_INT, ::granted)) control(false) else {
            awaitingPermission = true
            try { permissions.launch(capture.permissions(Build.VERSION.SDK_INT).toTypedArray()) }
            catch (_: RuntimeException) { awaitingPermission = false; notice = "无法请求权限，请检查应用设置。" }
        }
    }
    LaunchedEffect(live != null) {
        if (live != null) {
            notice = null
            if (previousRevision == null) previousRevision = revision
        }
    }
    val thisAttempt = previousRevision != null && revision != previousRevision
    val finished = thisAttempt && !status.scaleActive
    LaunchedEffect(starting, live != null, finished) {
        if (starting) {
            if (live == null && !finished) {
                delay(4000)
                notice = "暂未收到扫描状态，可以重新称重。"
            }
            starting = false
        }
    }
    val saved = status.scaleLastWeight?.takeIf { status.scaleMeasurementSubject == owner.subject }
    val commandId = status.scaleLastCommandId?.takeIf { saved != null }
    val uploadState = if (commandId != null) key(owner, commandId) {
        val state by remember { app.database.commands().observeCommandState(owner.id, owner.subject, commandId).catch { emit(null) } }
            .collectAsStateWithLifecycle(initialValue = null)
        scaleUploadLabel(state)
    } else null
    val caption = live?.weight?.let { "本次读数 · ${it.decimalText()} kg" }
        ?: saved?.let { listOfNotNull("上次称重 · ${it.decimalText()} kg", uploadState).joinToString(" · ") } ?: "蓝牙称重"
    val message = when {
        live != null -> live.message
        starting -> "正在启动扫描…"
        notice != null -> notice
        finished && status.scaleState == "queued" && uploadState != null -> null
        finished -> status.scaleMessage
        else -> null
    }
    val button = when {
        live != null -> if (live.stage == "reading") "保存中" else "取消"
        starting -> "启动中"
        awaitingPermission -> "等待授权"
        else -> "称重"
    }
    ScaleCardRow(caption, button, when {
        live != null && live.stage != "reading" -> ({ control(true) })
        live == null && !starting && !awaitingPermission -> ::start
        else -> null
    }, measuring = starting || live?.stage in setOf("scanning", "detected", "collecting", "reading")) {
        TextButton(onClick = {
            if (currentOwner()) context.startActivity(DeviceSettingsActivity.scaleDetailsIntent(context, owner))
        }) { Text("读数与设置") }
        if (message != null) Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }.padding(bottom = 6.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (live?.stage in setOf("needs_config", "key_mismatch")) TextButton(onClick = {
            if (currentOwner()) context.startActivity(Intent(context, DeviceSettingsActivity::class.java))
        }) { Text("设置设备密钥") }
        if (thisAttempt && status.scaleState == "bluetooth_off" && live == null) TextButton(onClick = {
            runCatching { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                .onFailure { notice = "请在系统设置中开启蓝牙。" }
        }) { Text("打开蓝牙设置") }
    }
}
