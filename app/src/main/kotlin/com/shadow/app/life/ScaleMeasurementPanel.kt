package com.shadow.app.life

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import com.shadow.app.Mark
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowRow
import com.shadow.app.dayLabel
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.ui.Alignment
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.shadow.life.DeviceSyncStatus
import com.shadow.life.ScaleScanProgress
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ScaleMeasurementPanel(
    owner: DeviceOwner,
    status: DeviceSyncStatus,
    progress: ScaleScanProgress?,
    starting: Boolean,
    notice: String?,
    back: () -> Unit,
    start: () -> Unit,
    stop: () -> Unit,
    bluetoothSettings: () -> Unit,
    scaleSetup: @Composable () -> Unit,
) {
    var showSetup by rememberSaveable { mutableStateOf(false) }
    val needsKey = progress?.stage in setOf("needs_config", "key_mismatch")
    LaunchedEffect(needsKey) { if (needsKey) showSetup = true }
    val active = starting || progress != null
    val latest = status.takeIf { it.scaleMeasurementSubject == owner.subject }
    val needsBluetooth = !active && (status.scaleState == "bluetooth_off" ||
        status.scaleState == "error" && status.scaleMessage == "蓝牙未开启")
    Scaffold(topBar = {
        TopAppBar(
            title = { Text("小米体脂秤") },
            navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") } },
        )
    }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val liveWeight = progress?.weight
            val weight = liveWeight ?: latest?.scaleLastWeight
            if (weight != null) ShadowCard {
                Text(if (liveWeight != null) "本次测量" else "最近一次本机读数", style = MaterialTheme.typography.labelLarge)
                Text(buildAnnotatedString {
                    append(weight)
                    withStyle(SpanStyle(fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)) { append(" kg") }
                }, style = MaterialTheme.typography.headlineLarge.copy(fontSize = 36.sp, lineHeight = 42.sp,
                    letterSpacing = (-.6).sp, fontFeatureSettings = "tnum"))
                if (liveWeight == null && latest != null) {
                    val device = when (latest.scaleLastModel) {
                        "XMTZC05HM" -> "小米体脂秤 2"
                        "MJTZC01YM/S400" -> "小米体脂秤 S400"
                        else -> latest.scaleLastModel
                    }
                    val time = latest.scaleMeasuredAt.takeIf { it > 0 }?.let {
                        dayLabel(it) + " " + Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm"))
                    }
                    if (!device.isNullOrBlank() || time != null) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (!device.isNullOrBlank()) DataCaption(device)
                            if (time != null) DataCaption(time)
                        }
                    }
                } else latest?.scaleLastWeight?.let { DataCaption("上次称重 · $it kg") }
            }
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.primaryContainer) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val heading = when (progress?.stage) {
                        "scanning" -> "请上秤并站稳"
                        "detected" -> "等待稳定读数"
                        "collecting" -> "正在读取体成分"
                        "reading" -> "正在保存读数"
                        "needs_config", "key_mismatch" -> "检查 S400 配对"
                        else -> when {
                            starting -> "正在启动测量"
                            status.scaleState == "committed" && latest?.scaleLastWeight != null -> "称重已同步"
                            status.scaleState == "queued" && latest?.scaleLastWeight != null -> "读数已保存"
                            else -> "称重"
                        }
                    }
                    Text(heading, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.headlineSmall)
                    when {
                        starting && progress == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        progress != null -> Text(progress.message)
                        notice != null -> Text(notice)
                        latest == null && status.scaleState in setOf("queued", "committed") -> Unit
                        status.scaleActive -> Text("上次测量已中断，可重新开始。")
                        else -> Text(status.scaleMessage)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (active) OutlinedButton(onClick = stop, enabled = progress != null && progress.stage != "reading",
                            colors = ButtonDefaults.outlinedButtonColors(disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) { Text("停止扫描") }
                        else Button(onClick = start) { Text("开始称重") }
                        if (needsBluetooth) TextButton(onClick = bluetoothSettings) { Text("打开蓝牙设置") }
                    }
                }
            }
            ShadowCard(padding = 12.dp) {
                ShadowRow(Mark.Scale, if (showSetup) "收起秤设置" else "秤设置与体成分档案", titleMaxLines = 2, open = { showSetup = !showSetup })
            }
            if (showSetup) scaleSetup()
        }
    }
}


@Composable internal fun ScaleMeasurementShortcut(onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.primaryContainer) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("小米体脂秤", style = MaterialTheme.typography.labelMedium)
                Text("直接称重", style = MaterialTheme.typography.titleMedium)
            }
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null)
        }
    }
}
