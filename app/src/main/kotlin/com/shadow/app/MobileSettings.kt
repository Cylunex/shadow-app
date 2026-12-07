package com.shadow.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable internal fun MobileSettings(state: ScreenState, vm: BotViewModel) {
    val context = LocalContext.current
    val revision by RealtimePush.revision.collectAsState()
    val display by produceState(false to "off", state.baseUrl, state.deviceManaged, revision) {
        value = withContext(Dispatchers.IO) { RealtimePush.displayState(context) }
    }
    val (enabled, pushState) = display
    val enable = { context.activity()?.let(vm::enableRealtimePush); Unit }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) enable() else vm.shareError("通知权限未开启，可在系统设置中开启。") }
    ShadowCard(padding = 16.dp) {
        Text("设备与实时通知", style = MaterialTheme.typography.titleLarge)
        if (!state.deviceManaged && !state.directGateway) Text("重新登录或用口令连接后，可启用本机设备会话。", style = MaterialTheme.typography.bodyMedium)
        if ("realtimePush" in state.bot.capabilities && state.deviceManaged) {
            val canToggle = !state.connecting && !state.bot.needsLogin
            val toggle: (Boolean) -> Unit = { checked ->
                if (!checked) RealtimePush.disable(context)
                else if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                else enable()
            }
            Row(Modifier.fillMaxWidth().toggleable(enabled, enabled = canToggle, role = Role.Switch, onValueChange = toggle),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("实时通知", style = MaterialTheme.typography.titleSmall)
                    val pushLabel = when (pushState) {
                        "ready" -> "已连接推送服务"
                        "registering" -> "正在登记推送服务…"
                        "unavailable", "error" -> "连接不可用，可关闭后重新连接"
                        else -> "通过手机上的 UnifiedPush 服务接收提醒"
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        if (pushState == "registering") BusyMark(Mark.Settings, 16.dp)
                        Text(pushLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Switch(enabled, onCheckedChange = null, enabled = canToggle)
            }
            Text("推送服务只收到加密唤醒；消息内容由手机登录后读取。可同时保留定期检查作为补充。", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text("已连接设备", style = MaterialTheme.typography.titleMedium)
        var confirmingDevice by remember(state.baseUrl, state.devices) { mutableStateOf<String?>(null) }
        state.devices.forEach { device ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(device.name + if (device.current) " · 本机" else "", style = MaterialTheme.typography.titleSmall)
                    Text(if (device.active) listOfNotNull(
                        localTimestampLabel(device.lastSeenAt)?.let { "最近使用 $it" },
                        localTimestampLabel(device.expiresAt)?.let { "到期 $it" },
                    ).joinToString(" · ").ifBlank { "暂无会话时间" } else "已失效",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (device.active) when (device.push) {
                        "ready" -> Text("实时通知已连接", style = MaterialTheme.typography.labelSmall)
                        "retrying" -> Text("实时通知正在重试", style = MaterialTheme.typography.labelSmall)
                        "expired" -> Text("实时通知已过期", style = MaterialTheme.typography.labelSmall)
                    }
                }
                if (device.active && confirmingDevice != device.id) TextButton(onClick = { confirmingDevice = device.id },
                    enabled = !state.deviceBusy && !state.deviceLoading && !state.connecting) { Text("撤销", color = MaterialTheme.colorScheme.error) }
            }
            if (device.active && confirmingDevice == device.id) {
                Text("撤销后，此设备的 Bot 凭证、通知和伙伴语音将失效。统一账号及浏览器登录分别管理。", style = MaterialTheme.typography.bodyMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { confirmingDevice = null }) { Text("取消") }
                    Button(onClick = { confirmingDevice = null; vm.revokeDevice(device) },
                        enabled = !state.deviceBusy && !state.deviceLoading && !state.connecting,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError)) { Text("确认撤销") }
                }
            }
        }
    }
}

private fun Context.activity(): Activity? = when (this) { is Activity -> this; is ContextWrapper -> baseContext.activity(); else -> null }
