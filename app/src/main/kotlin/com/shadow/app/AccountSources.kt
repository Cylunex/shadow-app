package com.shadow.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import com.shadow.app.life.LifeWorkspacePage
import com.shadow.app.life.rememberLifeLauncher
import kotlinx.coroutines.CancellationException
import com.shadow.life.ShadowApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable internal fun AccountSources(state: ScreenState, vm: BotViewModel) {
    val context = LocalContext.current
    val life = rememberLifeLauncher(vm, state)
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    var lifeStatus by remember { mutableStateOf("正在读取") }
    var foliantStatus by remember { mutableStateOf("正在读取") }
    var foliantConnected by remember { mutableStateOf(false) }
    LaunchedEffect(lifecycle) {
        if (!lifecycle.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
        val account = withContext(Dispatchers.IO) { runCatching { (context.applicationContext as? ShadowApp)?.sessions?.active() } }
        lifeStatus = account.fold({ if (it != null) "已连接" else if (shadowAccountConfigured) "待登录" else "服务未配置" }, { "暂不可用" })
        foliantConnected = false
        foliantStatus = try {
            when {
                !FoliantClient.configured -> "服务未配置"
                FoliantClient.activeGrant(context) != null -> {
                    foliantConnected = true
                    "已连接"
                }
                else -> "待登录"
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (error: com.shadow.bot.ApiFailure) { if (error.status == 403) "未开通" else "暂不可用" }
        catch (_: Exception) { "暂不可用" }
    }
    val bot = state.bot
    val directory = bot.projectDirectory?.takeIf { bot.connected && !state.connecting && !bot.offline && !bot.needsLogin && bot.syncIssue == null }
    val gateway = directory?.projects?.find { it.id == "foliant" && (it.preview != null || directory.projectActivity) }
        ?.takeUnless { FoliantClient.configured }
    var confirming by remember { mutableStateOf(false) }
    Column(Modifier.shadowExpansion()) {
        ShadowRow(Mark.Life, "生活", note = "Life", status = lifeStatus, statusActive = lifeStatus == "已连接", open = { life(LifeWorkspacePage.Today) })
        ShadowRowDivider()
        ShadowRow(Mark.Investment, "投资", note = "Foliant", status = if (gateway != null) "通过助手连接" else foliantStatus,
            statusActive = gateway != null || foliantConnected, open = {
            vm.navigate(gateway?.let { Destination.Project(it.id, origin = Destination.Profile) } ?: Destination.Investments)
        })
        ShadowRowDivider()
        ShadowRow(Mark.Assistant, "助手服务", note = "Losna", status = when {
            state.bot.needsLogin -> "授权已失效"
            state.connecting -> "正在连接"
            state.bot.offline || state.bot.syncIssue != null -> "离线"
            state.bot.connected -> "已连接"
            state.baseUrl.isBlank() -> "服务未配置"
            else -> "待连接"
        }, statusActive = bot.connected && !bot.needsLogin && !bot.offline && bot.syncIssue == null && !state.connecting,
            open = { if (shadowAccountConfigured) vm.enterAssistant() else vm.navigate(Destination.Settings) })
        if (state.baseUrl.isNotEmpty() || lifeStatus == "已连接" || foliantConnected) {
            if (confirming) {
                Text("退出此手机上的三个来源？原账号的待发记录将在重新登录后恢复。")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { confirming = false; vm.signOutAll() }) {
                        Text("确认退出本机账号", color = MaterialTheme.colorScheme.error)
                    }
                    TextButton(onClick = { confirming = false }) { Text("取消") }
                }
            } else TextButton(onClick = { confirming = true }) { Text("退出统一账号") }
        }
    }
}
