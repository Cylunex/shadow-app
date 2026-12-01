package com.shadow.app.life

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.os.Process
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.shadow.life.ActivityCaptureScheduler
import com.shadow.life.LifeScreenCaptureService
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp

private fun usageGranted(context:Context)=context.getSystemService(AppOpsManager::class.java)
    .unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,Process.myUid(),context.packageName)==AppOpsManager.MODE_ALLOWED

@Composable internal fun LifeCaptureDeviceControls(expected:DeviceOwner,app:ShadowApp,onNotice:(String)->Unit,open:(ProductSession)->Unit){
    val context=LocalContext.current;val lifecycle=LocalLifecycleOwner.current.lifecycle
    fun current():ProductSession?=runCatching{app.sessions.active()}.getOrNull()?.takeIf{
        it.accountId==expected.id && it.subjectId==expected.subject && it.generation==expected.generation
    }
    var grant by remember{mutableStateOf(false)}
    var enabled by remember{mutableStateOf(false)}
    var accessible by remember{mutableStateOf(false)}
    fun refresh(){
        grant=runCatching{usageGranted(context)}.getOrDefault(false)
        enabled=current()!=null&&ActivityCaptureScheduler.enabled(context,expected.id)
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
    Text(if(enabled && grant)"本账号正在采集应用使用时段" else if(enabled)"应用使用采集等待系统授权" else "应用使用时段采集已关闭")
    if(!grant)TextButton(onClick={settings(Settings.ACTION_USAGE_ACCESS_SETTINGS)}){Text("授予使用情况访问权限")}
    OutlinedButton(onClick={
        if(current()==null)onNotice("生活账号已切换。")else runCatching{ActivityCaptureScheduler.setEnabled(context,expected.id,!enabled);refresh()}
            .onFailure{onNotice("本机无法更新使用时段采集。")}
    },enabled=grant||enabled){Text(if(enabled)"关闭使用时段采集" else "启用使用时段采集")}
    Text(if(accessible)"屏幕采集服务已获系统授权" else "付款结果识别需启用 Shadow 屏幕采集服务")
    TextButton(onClick={settings(Settings.ACTION_ACCESSIBILITY_SETTINGS)}){Text("系统无障碍设置")}
}
