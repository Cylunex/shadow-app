package com.shadow.app.life

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.distinctUntilChanged
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import com.shadow.life.ActivityCaptureScheduler
import com.shadow.life.LifeScreenCaptureService
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp

@Composable internal fun LifeCaptureDeviceControls(expected:DeviceOwner,app:ShadowApp,onNotice:(String)->Unit,open:(ProductSession)->Unit){
    val context=LocalContext.current;val lifecycle=LocalLifecycleOwner.current.lifecycle
    fun current():ProductSession?=runCatching{app.sessions.active()}.getOrNull()?.takeIf{
        it.accountId==expected.id && it.subjectId==expected.subject && it.generation==expected.generation
    }
    var grant by remember{mutableStateOf(false)}
    var enabled by remember{mutableStateOf(false)}
    var accessible by remember{mutableStateOf(false)}
    val lastConfirmed by remember(context, expected) {
        current()?.let { ActivityCaptureScheduler.lastConfirmed(context, it) } ?: flowOf(0L)
    }.collectAsStateWithLifecycle(initialValue = 0L)
    fun refresh(){
        val wasGranted = grant
        grant = ActivityCaptureScheduler.authorized(context)
        enabled = current() != null && ActivityCaptureScheduler.enabled(context, expected.id)
        if (enabled && grant && !wasGranted) ActivityCaptureScheduler.captureNow(context, expected.id)
        accessible=runCatching{context.getSystemService(AccessibilityManager::class.java)
            .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any{
                val service=it.resolveInfo.serviceInfo;service.packageName==context.packageName && service.name==LifeScreenCaptureService::class.java.name
            }}.getOrDefault(false)
    }
    DisposableEffect(lifecycle,expected){
        refresh();val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_RESUME)refresh()}
        lifecycle.addObserver(observer);onDispose{lifecycle.removeObserver(observer)}
    }
    fun settings(action:String){runCatching{context.startActivity(Intent(action))}.onFailure{onNotice("当前设备未提供对应的系统设置入口。")}}
    OutlinedButton(onClick={current()?.let(open)?:onNotice("生活账号已切换。")}){Text("打开采集工作区")}
    Text(if (enabled) "应用使用时段采集已开启" else "应用使用时段采集已关闭")
    Text(if (grant) "系统使用情况访问已授权" else "系统使用情况访问未授权")
    if (!grant) TextButton(onClick = { settings(Settings.ACTION_USAGE_ACCESS_SETTINGS) }) { Text("授予使用情况访问权限") }
    val confirmedAt = lastConfirmed.takeIf { it > 0 }?.let {
        DateTimeFormatter.ofPattern("MM-dd HH:mm").format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()))
    }
    Text(confirmedAt?.let { "最近收到 Life 入库回执 $it" } ?: "本机暂无可显示的入库时间")
    current()?.let { active ->
        CaptureStatusLine(app,active,"usage","使用时段")
        val queue by remember(expected) {
            app.database.commands().observeUsageQueue(expected.id,expected.subject).distinctUntilChanged()
        }.collectAsStateWithLifecycle(initialValue=null)
        queue?.let { DataCaption("使用时段批次 · 待传或待回执 ${it.pending} · 失败 ${it.failed}") }
    }
    if (enabled && grant) TextButton(onClick = {
        if (current() == null) onNotice("生活账号已切换。")
        else {
            ActivityCaptureScheduler.captureNow(context, expected.id, backfill = true)
            onNotice("已安排补采系统仍保留的使用时段。")
        }
    }) { Text("补采最近 7 天") }
    OutlinedButton(onClick={
        if(current()==null)onNotice("生活账号已切换。")else runCatching{ActivityCaptureScheduler.setEnabled(context, expected.id, !enabled)
            refresh()
            if (enabled && grant) ActivityCaptureScheduler.captureNow(context, expected.id)}
            .onFailure{onNotice("本机无法更新使用时段采集。")}
    },enabled=grant||enabled){Text(if(enabled)"关闭使用时段采集" else "启用使用时段采集")}
    Text(if(accessible)"屏幕采集服务已获系统授权" else "付款结果识别需启用 Shadow 屏幕采集服务")
    TextButton(onClick={settings(Settings.ACTION_ACCESSIBILITY_SETTINGS)}){Text("系统无障碍设置")}
    current()?.let { TakeoutReminderSettings(app, it) }
}
@Composable internal fun CaptureStatusLine(app: ShadowApp, owner: ProductSession, source: String, title: String) {
    val flow = remember(app, owner, source) {
        kotlinx.coroutines.flow.flow {
            emitAll(app.captureDiagnostics.observe(owner,source))
        }.catch { emit(com.shadow.life.CaptureReading(issue="无法读取本机采集状态")) }.flowOn(kotlinx.coroutines.Dispatchers.IO)
    }
    val state by flow.collectAsStateWithLifecycle(initialValue = com.shadow.life.CaptureReading())
    val format = remember { DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault()) }
    fun time(t: Long) = if (t > 0) format.format(Instant.ofEpochMilli(t)) else "暂无"
    val details = listOfNotNull(
        state.issue ?: state.count?.let { if (it > 0) "本次读到 $it 条" else "本次未读到新样本" },
        state.backfillDays?.let { "上次补采 ${time(state.backfillAt)} 读到 $it 天的时段" }
    )
    Text(title + if (details.isEmpty()) "" else " · " + details.joinToString(" · "), style = MaterialTheme.typography.labelLarge)
    DataCaption(listOfNotNull("尝试 ${time(state.attempted)}", "读到 ${time(state.read)}",
        if(source=="usage")null else "入库回执 ${time(state.received)}").joinToString("   "))
}
