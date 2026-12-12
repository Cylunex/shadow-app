package com.shadow.app.life

import com.shadow.app.ShadowTopAppBar

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import com.shadow.app.Mark
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowRow
import com.shadow.app.shadowExpansion
import com.shadow.app.shadowAccent
import com.shadow.app.shadowDark
import com.shadow.app.dayLabel
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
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
    reading: ScaleReadingDetails?,
    profileConfigured: Boolean?,
    openQueue: () -> Unit,
    healthHistory: () -> Unit,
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
    val settings = rememberHealthSettings(owner, Triple(profileConfigured, showSetup, latest?.scaleLastCommandId))
    val needsBluetooth = !active && (status.scaleState == "bluetooth_off" ||
        status.scaleState == "error" && status.scaleMessage == "蓝牙未开启")
    val topBarScroll = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(Modifier.nestedScroll(topBarScroll.nestedScrollConnection), topBar = {
        ShadowTopAppBar(
            title = { Text("小米体脂秤") },
            navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") } },
            scrollBehavior = topBarScroll,
        )
    }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val liveWeight = progress?.weight
            val weight = liveWeight ?: latest?.scaleLastWeight
            val savedSync = scaleUploadLabel(reading?.queueState)?.takeIf { latest != null && status.scaleState in setOf("queued", "committed") }
            val idle = status.scaleState in setOf("idle", "queued", "committed")
            val showStatus = weight == null || active || notice != null || status.scaleActive || !idle
            ShadowCard(color = when {
                shadowDark -> com.shadow.app.heroSurface
                active && weight == null -> Mark.Scale.wash
                else -> MaterialTheme.colorScheme.surface
            }, highlight = if (!shadowDark && weight != null) Mark.Scale else null) {
                if (weight != null) {
                    val assessment = if (liveWeight == null) settings?.status("weight", weight.toDoubleOrNull(), "kg") else null
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (liveWeight != null) "本次测量" else "最近一次本机读数", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        if (assessment != null) HealthStatusTag(assessment)
                    }
                    Text(buildAnnotatedString {
                        append(weight.healthNumberText("weight", settings, "kg"))
                        withStyle(SpanStyle(fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)) { append(" kg") }
                    }, style = MaterialTheme.typography.displaySmall, color = assessment?.ink ?: MaterialTheme.colorScheme.onSurface)
                    if (assessment != null) settings?.reference("weight")?.let { DataCaption(it.description()) }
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
                        if (savedSync != null) DataCaption(savedSync)
                    } else latest?.scaleLastWeight?.let { DataCaption("上次称重 · ${it.healthNumberText()} kg") }
                }
                if (showStatus) {
                    if (weight != null) HorizontalDivider(thickness = .5.dp)
                    val heading = when (progress?.stage) {
                        "scanning" -> "请上秤并站稳"
                        "detected" -> "等待稳定读数"
                        "collecting" -> "正在读取体成分"
                        "reading" -> "正在保存读数"
                        "needs_config", "key_mismatch" -> "检查 S400 配对"
                        else -> when {
                            starting -> "正在启动测量"
                            else -> "称重"
                        }
                    }
                    Text(heading, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleMedium)
                    when {
                        starting && progress == null -> LinearProgressIndicator(Modifier.fillMaxWidth(), color = Mark.Scale.ink, trackColor = MaterialTheme.colorScheme.surface)
                        progress != null -> Text(progress.message)
                        notice != null -> Text(notice)
                        status.scaleActive -> Text("上次测量已中断，可重新开始。")
                        idle -> DataCaption("还没有本次读数")
                        else -> Text(status.scaleMessage)
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (active) OutlinedButton(onClick = stop, enabled = progress != null && progress.stage != "reading",
                        colors = ButtonDefaults.outlinedButtonColors(disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) { Text("停止扫描") }
                    else Button(onClick = start, colors = if (shadowDark) ButtonDefaults.buttonColors(
                        containerColor = shadowAccent(9), contentColor = androidx.compose.ui.graphics.Color.Black)
                        else ButtonDefaults.buttonColors()) { Text("开始称重") }
                    if (needsBluetooth) TextButton(onClick = bluetoothSettings) { Text("打开蓝牙设置") }
                    if (!active && reading?.queueState in setOf("failed", "blocked", "unknown")) {
                        TextButton(onClick = openQueue) { Text("查看同步队列") }
                    }
                }
            }
            ShadowCard(padding = 12.dp) {
                ShadowRow(Mark.Scale, if (showSetup) "收起秤设置" else "体脂秤与身体档案",
                    note = if (!showSetup && profileConfigured == false) "尚未设置本账号档案，补全后可按阻抗估算体成分。" else "",
                    titleMaxLines = 2, expanded = showSetup, open = { showSetup = !showSetup })
            }
            Column(Modifier.shadowExpansion()) { if (showSetup) scaleSetup() }
            if (liveWeight == null && latest?.scaleLastWeight != null) {
                ShadowCard {
                    Text("同次测量", style = MaterialTheme.typography.titleMedium)
                    val metrics = reading?.metrics
                    if (reading == null && latest.scaleLastCommandId != null) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    } else if (metrics == null) {
                        DataCaption("本机没有保留这次测量的指标明细。")
                    } else {
                        val raw = metrics.filter { !it.estimated && it.key != "weight" }
                        val estimated = metrics.filter { it.estimated }
                        val measurements = raw + estimated
                        val statuses = measurements.map { settings?.status(it.key, it.value.toDoubleOrNull(), it.unit) }
                        LifeMetricGrid(measurements.mapIndexed { index, measurement ->
                            val (label, value) = scaleMetricReading(measurement, settings)
                            listOfNotNull(label, statuses[index]?.label).joinToString(" · ") to value
                        }, itemColors = statuses.map { it?.ink })
                        if (estimated.isEmpty()) DataCaption(if (raw.isEmpty()) "这次只记录了体重。" else "这次记录没有体成分估算。")
                    }
                    TextButton(onClick = healthHistory) { Text("查看健康指标历史") }
                }
            }
        }
    }
}

private fun scaleMetricReading(item: ScaleMetric, settings: HomeHealthSettings?): Pair<String, String> {
    val unit = when (item.unit) {
        "ohm" -> "Ω"
        "level" -> "级"
        "kcal/day" -> "kcal/天"
        else -> item.unit
    }
    val label = bodyMetrics[item.key] ?: item.key
    return (if (item.estimated) "$label · 估算" else label) to "${item.value.healthNumberText(item.key, settings, item.unit)} $unit"
}
