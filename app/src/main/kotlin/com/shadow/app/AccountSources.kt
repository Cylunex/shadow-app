package com.shadow.app

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import com.shadow.app.life.LifeWorkspacePage
import com.shadow.app.life.rememberLifeLauncher
import com.shadow.life.ShadowApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable internal fun AccountSources(state: ScreenState, vm: BotViewModel) {
    val context = LocalContext.current
    val life = rememberLifeLauncher(vm, state)
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    var lifeStatus by remember { mutableStateOf("正在读取") }
    var foliantStatus by remember { mutableStateOf("正在读取") }
    LaunchedEffect(lifecycle) {
        if (!lifecycle.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            val account = runCatching { (context.applicationContext as? ShadowApp)?.sessions?.active() }
            val investment = runCatching { FoliantClient.identity(SecureStateStore(context)) }
            Pair(account.fold({ if (it != null) "已连接" else if (com.shadow.life.BuildConfig.SHADOW_OIDC_ISSUER.isBlank()) "服务未配置" else "待授权" }, { "暂不可用" }),
                investment.fold({ if (it != null) "已保存授权" else if (FoliantClient.configured) "待授权" else "服务未配置" }, { "暂不可用" }))
        }.also { lifeStatus = it.first; foliantStatus = it.second }
    }
    var confirming by remember { mutableStateOf(false) }
    Column {
        TextButton(onClick = { life(LifeWorkspacePage.Today) }) { Text("Life · $lifeStatus") }
        TextButton(onClick = { vm.navigate(Destination.Investments) }) { Text("Foliant · $foliantStatus") }
        Text("Losna · " + when {
            state.bot.needsLogin -> "授权已失效"
            state.bot.connected -> state.loginName ?: "已连接"
            state.baseUrl.isBlank() -> "服务未配置"
            else -> "待连接"
        })
        if (state.baseUrl.isNotEmpty() || lifeStatus == "已连接" || foliantStatus == "已保存授权") {
            if (confirming) {
                Text("退出此手机上的三个来源？原账号的待发记录将在重新登录后恢复。")
                TextButton(onClick = { confirming = false; vm.signOutAll() }) { Text("确认退出本机账号") }
                TextButton(onClick = { confirming = false }) { Text("取消") }
            } else TextButton(onClick = { confirming = true }) { Text("退出统一账号") }
        }
    }
}
