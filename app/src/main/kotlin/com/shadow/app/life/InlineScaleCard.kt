package com.shadow.app.life

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shadow.app.BusyMark
import com.shadow.app.Mark
import com.shadow.app.MarkTile
import com.shadow.app.ShadowCard
import com.shadow.app.dayLabel
import com.shadow.app.localTimestampLabel
import com.shadow.app.shadowAccent
import com.shadow.app.darkCaption
import com.shadow.app.darkText
import com.shadow.app.heroSurface
import com.shadow.life.DeviceSyncStatus
import com.shadow.life.ScaleScanService
import com.shadow.life.ShadowApp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch

@Composable private fun ScaleCardRow(caption: String, label: String, action: (() -> Unit)?,
    openDetails: () -> Unit, measuring: Boolean, details: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    ShadowCard(padding = 0.dp, onClick = openDetails, onClickLabel = "读数与设置") {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 54.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (measuring) BusyMark(Mark.Scale, 34.dp) else MarkTile(Mark.Scale, 34.dp)
                Column(Modifier.weight(1f)) {
                    Text("小米体脂秤", style = MaterialTheme.typography.titleMedium)
                    DataCaption(caption)
                }
                FilledTonalButton(onClick = { action?.invoke() }, enabled = action != null, shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 13.dp, vertical = 4.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = colors.primaryContainer,
                        contentColor = colors.onPrimaryContainer)) {
                    Text(label, style = MaterialTheme.typography.labelLarge)
                }
            }
            details()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun FeaturedScaleCard(
    overview: ScaleOverview, weight: String?, caption: String, grade: HealthStatus?, measuredAt: Long?, sync: String?,
    label: String, action: (() -> Unit)?, openDetails: () -> Unit, measuring: Boolean,
    details: @Composable ColumnScope.() -> Unit,
) {
    val accent = shadowAccent(9)
    val largeText = LocalDensity.current.fontScale > 1.3f
    ShadowCard(color = heroSurface, onClick = openDetails, onClickLabel = "读数与设置", padding = 0.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("体重", color = darkText, style = MaterialTheme.typography.titleMedium)
                        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(18.dp), tint = darkCaption)
                    }
                    Text(buildAnnotatedString {
                        append(weight ?: "—")
                        withStyle(SpanStyle(fontSize = 16.sp, color = darkCaption, letterSpacing = 0.sp)) { append(" kg") }
                    }, color = darkText, style = MaterialTheme.typography.displayMedium.copy(
                        fontFeatureSettings = "tnum", fontWeight = FontWeight.Bold, letterSpacing = (-1).sp),
                        maxLines = 1, autoSize = TextAutoSize.StepBased(19.sp, 48.sp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(caption, color = darkCaption, style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(vertical = 3.dp))
                        if (grade != null) HealthStatusTag(grade)
                    }
                }
                ScaleHistoryLink(overview, accent, Modifier.fillMaxWidth(if (largeText) .36f else .46f))
            }
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { action?.invoke() }, enabled = action != null, shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 9.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.Black,
                        disabledContainerColor = Color(0xFF363636), disabledContentColor = Color.White)) {
                    if (measuring) {
                        CircularProgressIndicator(Modifier.size(16.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(label, fontWeight = FontWeight.Bold)
                }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                    Text("小米体脂秤", color = darkText, style = MaterialTheme.typography.labelLarge)
                    measuredAt?.let { at -> localTimestampLabel(at)?.let { time ->
                        Text(dayLabel(at) + " " + time.substringAfter(' '), color = darkCaption,
                            style = MaterialTheme.typography.labelMedium)
                    } }
                    if (sync != null) Text(sync, color = accent, style = MaterialTheme.typography.labelMedium)
                }
            }
            details()
        }
    }
}

@Composable internal fun InlineScaleCard(app: ShadowApp, owner: DeviceOwner, overview: ScaleOverview? = null) = key(owner.id, owner.subject, owner.generation) {
    val featured = overview != null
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
        else -> if (featured) "开始称重" else "称重"
    }
    val action: (() -> Unit)? = when {
        live != null && live.stage != "reading" -> ({ control(true) })
        live == null && !starting && !awaitingPermission -> ::start
        else -> null
    }
    val openDetails: () -> Unit = {
        if (currentOwner()) context.startActivity(DeviceSettingsActivity.scaleDetailsIntent(context, owner))
    }
    val measuring = starting || live?.stage in setOf("scanning", "detected", "collecting", "reading")
    val details: @Composable ColumnScope.() -> Unit = {
        val link = if (featured) shadowAccent(9) else MaterialTheme.colorScheme.primary
        if (message != null) Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }.padding(bottom = 6.dp),
            style = MaterialTheme.typography.bodySmall, color = if (featured) Color.White else MaterialTheme.colorScheme.onSurfaceVariant)
        if (live?.stage in setOf("needs_config", "key_mismatch")) TextButton(onClick = {
            if (currentOwner()) context.startActivity(Intent(context, DeviceSettingsActivity::class.java))
        }) { Text("设置设备密钥", color = link) }
        if (thisAttempt && status.scaleState == "bluetooth_off" && live == null) TextButton(onClick = {
            runCatching { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                .onFailure { notice = "请在系统设置中开启蓝牙。" }
        }) { Text("打开蓝牙设置", color = link) }
    }
    if (overview != null) {
        val settings = overview.settings
        val hidden = settings != null && "weight" in settings.hidden
        val journal = overview.days.lastOrNull()?.takeIf { saved == null && !hidden && settings != null }
        val weight = live?.weight ?: saved?.takeIf { settings != null && !hidden } ?: journal?.kilograms?.toString()
        val caption = when {
            live?.weight != null -> "本次读数"
            hidden -> "已隐藏读数"
            journal != null -> (if (overview.offline) "离线记录" else "生活记录") + " · ${journal.date.monthValue}/${journal.date.dayOfMonth}"
            weight != null -> "上次称重"
            saved != null -> "点按查看读数"
            else -> "等待首次称重"
        }
        val stable = weight != null && live?.weight == null
        val grade = if (stable) settings?.status("weight", weight?.toDoubleOrNull(), "kg") else null
        FeaturedScaleCard(overview, weight?.healthNumberText("weight", settings, "kg"), caption, grade,
            status.scaleMeasuredAt.takeIf { stable && saved != null },
            uploadState.takeIf { live?.weight == null }, button, action, openDetails, measuring, details)
    } else {
        val caption = live?.weight?.let { "本次读数 · ${it.healthNumberText()} kg" }
            ?: saved?.let { listOfNotNull("上次称重 · ${it.healthNumberText()} kg", uploadState).joinToString(" · ") } ?: "蓝牙称重"
        ScaleCardRow(caption, button, action, openDetails, measuring, details)
    }
}
