package com.shadow.life

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import android.app.*
import androidx.core.app.NotificationCompat
import android.content.pm.ServiceInfo
import android.hardware.*
import android.os.Build
import android.os.PowerManager
import android.widget.Toast
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

internal object PaymentAutoStatus{
 var accountId:String? by mutableStateOf(null)
 var message:String by mutableStateOf("付款后识别未开启")
}

internal object BillShakeStatus{
 var sampling:Boolean by mutableStateOf(false)
 var message:String by mutableStateOf("等待启用屏幕内容服务")
}

/** Explicitly allowed apps; takeout scrolling and screenshots require an intentional shake. */
class LifeScreenCaptureService:AccessibilityService(), SensorEventListener {
 companion object {var active:LifeScreenCaptureService? by mutableStateOf(null);private set}
 private val reminder by lazy { TakeoutController(this,scope,::unlocked) }
 private var stopOwnerWatch:(()->Unit)?=null
 private var sessionPackage:String?=null
 private var sessionToken:String?=null
 private fun breakSession(){
   reminder.leave()
   orderAccess.close()
   sessionToken=null
   sessionPackage=null
   pending?.cancel()
 }
 private val screenState=object:BroadcastReceiver(){
   override fun onReceive(context:Context,intent:Intent){
     if(intent.action==Intent.ACTION_SCREEN_OFF){
       autoCycle.invalidate();automatic?.cancel();breakSession()
     }
     refreshShake()
     refreshShakeWatch()
   }
 }
 private val preferenceWatch=android.content.SharedPreferences.OnSharedPreferenceChangeListener{_,key->
   if(key==null||key.startsWith("capture_app:")||key.startsWith("screen_packages_")){
     reminder.leave();orderAccess.close()
   }
   if(key?.startsWith("payment_auto:")==true){autoCycle.invalidate();automatic?.cancel();automatic=null}
   if(key?.startsWith("bill_shake:")==true || key?.startsWith("capture_app:")==true || key?.startsWith("investment_shake:")==true)refreshShake()
 }
 override fun onCreate(){
   super.onCreate()
   registerReceiver(screenState,IntentFilter(Intent.ACTION_SCREEN_OFF).apply{addAction(Intent.ACTION_SCREEN_ON);addAction(Intent.ACTION_USER_PRESENT)})
 }
 override fun onServiceConnected(){
   super.onServiceConnected();active=this;orderAccess.close()
   listen(null)
   settings.registerOnSharedPreferenceChangeListener(preferenceWatch)
   val app=application as ShadowApp
   stopOwnerWatch?.invoke()
   // Storage may still be locked when Android reconnects the service at boot.
   stopOwnerWatch=runCatching { app.sessions.onSessionChange {
     scope.launch(Dispatchers.Main) { orderAccess.close();reminder.changed(app.activeCaptureSession()) }
   } }.getOrNull()
   refreshShake()
   refreshShakeWatch()
 }

 private fun refreshShakeWatch() {
   if (!unlocked()) {
     shakeWatch?.cancel()
     shakeWatch = null
   } else if (shakeWatch?.isActive != true) {
     shakeWatch = scope.launch(Dispatchers.Main) {
       while (isActive && unlocked()) {
         delay(5000)
         if (unlocked()) refreshShake()
       }
     }
   }
 }

 private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
 private var pending:Job?=null
 internal val orderAccess by lazy { TakeoutAccess(this,scope) }
 private var pendingWindow=-1
 private var pendingPackage:String?=null
 private var automatic:Job?=null
 private var shakeWatch:Job?=null
 private var takeoutWork:Job?=null
 private val paymentReader=Executors.newSingleThreadExecutor()
 internal val orderReader=OrderNativeTextReader()
 internal fun orderActivity(pkg:String,window:Int)=activityByWindow[window]?.takeIf{it.first==pkg}?.second.orEmpty()
 internal fun canReadTakeout(owner:ProductSession,pkg:String,window:Int,shake:Boolean):Boolean {
   if(!unlocked() || !(application as ShadowApp).activeCaptureSession().sameCaptureOwner(owner) ||
      isTakeoutPaymentWindow(orderActivity(pkg,window)))return false
   if(shake){
     if(!CaptureAppPermissions.shake(this,owner,pkg))return false
   }else if(!reminder.wants(owner,pkg,window)||!CaptureAppPermissions.screen(this,owner,pkg))return false
   val root=rootInActiveWindow?:return false
   return try{
     if(root.windowId!=window || root.packageName?.toString()!=pkg || root.isPassword ||
        (Build.VERSION.SDK_INT>=34 && root.isAccessibilityDataSensitive))return false
     if(Build.VERSION.SDK_INT<30)return false
     val w=root.window?:return false
     try{w.displayId==android.view.Display.DEFAULT_DISPLAY && w.isFocused &&
         w.type==android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION}
     finally{w.recycle()}
   }finally{root.releaseNode()}
 }
 private val paymentReading=AtomicBoolean(false)
 private suspend fun readPaymentFrame(pkg:String,window:Int):String?=withTimeoutOrNull(650){
   suspendCancellableCoroutine { continuation ->
     if(!paymentReading.compareAndSet(false,true)){continuation.resume(null);return@suspendCancellableCoroutine}
     try{paymentReader.execute{
       val text=try{
         val root=rootInActiveWindow
         if(root==null)null else if(root.packageName?.toString()!=pkg||root.windowId!=window){root.releaseNode();null}
         else readCapturePage(root,billOnly=true)
       }catch(_:Exception){null}finally{paymentReading.set(false)}
       // A late Binder response must not authorize capture of the old window.
       if(continuation.isActive)continuation.resume(text)
     }}catch(_:java.util.concurrent.RejectedExecutionException){paymentReading.set(false);continuation.resume(null)}
   }
 }
 private val autoCycle=PaymentReadCycle()
 private var automaticTarget:String?=null
 private val activityByWindow=linkedMapOf<Int,Pair<String,String>>()
 private fun autoRule(account:String,pkg:String):PaymentAutoRule?=runCatching{
   val value=JSONObject(settings.getString(paymentAutoKey(account,pkg),null)?:return null)
   val owner=(application as ShadowApp).activeCaptureSession()?.takeIf { it.accountId==account } ?:return null
   if(value.has("life_subject") && (value.optString("life_subject")!=owner.subjectId || value.optString("life_api")!=owner.apiBase))return null
   PaymentAutoRule(value.getString("platform"),value.getString("source_account")).takeIf{it.platform in setOf("wechat","alipay")&&it.sourceAccount.isNotBlank()}
 }.getOrNull()
 private fun unlocked()=getSystemService(PowerManager::class.java).isInteractive&&!getSystemService(KeyguardManager::class.java).isKeyguardLocked
 private fun autoStatus(account:String,message:String){PaymentAutoStatus.accountId=account;PaymentAutoStatus.message=message}
 private fun schedulePaymentRead(account:String,pkg:String,window:Int,entered:Boolean){
   val owner=(application as ShadowApp).activeCaptureSession()?.takeIf { it.accountId==account }?:return
   val rule=autoRule(account,pkg)?:return
   val location="$account:$pkg:$window"
   val activity=orderActivity(pkg,window)
   val target="$location:${owner.subjectId}:${owner.apiBase}:${owner.generation}:$rule:$activity"
   // An activity may reuse its window on the next payment. Only a fresh entry can rearm
   // an exhausted visit. A content refresh, even after the fourth read, cannot do so.
   val token=autoCycle.start(target,reentered=entered && automatic?.isActive!=true)?:return
   automatic?.cancel();automaticTarget=location
   fun current() = autoCycle.current(target,token) && unlocked() &&
       (application as ShadowApp).activeCaptureSession().sameCaptureOwner(owner) && autoRule(account,pkg)==rule
   automatic=scope.launch(Dispatchers.Main){
     var collected=false
     var previousTransaction:String?=null
     val seen=mutableSetOf<String>()
     // Read a finite number of frames even under a constant burst of content events.
     for(wait in listOf(120L,250L,550L,1000L)){
       delay(wait)
       if(!current())return@launch
       val text=readPaymentFrame(pkg,window)?:continue
       if(!current())return@launch
       val result=paymentResultPage(pkg,activity,text,rule,previousTransaction)?:continue
       val marker="payment_seen:$account:"+paymentCaptureHash("${owner.subjectId}:${owner.apiBase}:$pkg:${result.identity}")
       // Without a platform transaction number, matching evidence on a later visit may be a second purchase.
       if(marker in seen || result.hasTransaction && settings.contains(marker)){
         collected=true;previousTransaction=result.transactionMarker;continue
       }
       try{
         // The captured frame is immutable once it is in the encrypted queue.
         savePage(application as ShadowApp,owner,pkg,text,false,rule,::current)
         if(!current())return@launch
         collected=true
         previousTransaction=result.transactionMarker
         seen.add(marker)
         if(result.hasTransaction){
           val editor=settings.edit().putLong(marker,System.currentTimeMillis())
           settings.all.filterKeys{it.startsWith("payment_seen:$account:")}.entries.sortedBy{(it.value as? Long)?:0}.dropLast(255).forEach{editor.remove(it.key)}
           editor.apply()
         }
         autoStatus(account,"付款材料已存手机，待同步。请在首页最近记录查看处理结果")
       }catch(e:CancellationException){throw e}catch(_:Exception){autoStatus(account,"付款材料未保存，请检查登录与同步队列")}
     }
     if(!collected&&autoCycle.current(target,token))autoStatus(account,"未读到完整支付结果；可打开账单详情摇一摇补录")
   }
 }
 private val enqueueLock=Mutex()
 private val last=linkedMapOf<String,Pair<String,Long>>()
 private val sensors by lazy { getSystemService(SensorManager::class.java) }
 private val settings by lazy { getSharedPreferences("activity_capture",MODE_PRIVATE) }
 private var listeningAccount:String?=null
 private var foreground=false
 private val shakeMonitor=BillShakeMonitor()

 private fun refreshShake(){
   if(active!==this)return
   val owner=(application as ShadowApp).activeCaptureSession();val account=owner?.accountId
   val enabled=owner!=null && (CaptureAppPermissions.shakePackages.any{CaptureAppPermissions.shake(this,owner,it)} ||
     InvestmentScene.entries.any { InvestmentShake.enabled(this,owner,it) })
   if(!enabled){
     listen(null);if(foreground){stopForeground(STOP_FOREGROUND_REMOVE);foreground=false}
     BillShakeStatus.message="摇一摇未开启";return
   }
   if(!foreground)try{
     getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("life_bill_shake","生活摇一摇采集",NotificationManager.IMPORTANCE_LOW))
     val open=PendingIntent.getActivity(this,5204,lifeWorkspaceIntent(this),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
     val notification=NotificationCompat.Builder(this,"life_bill_shake").setSmallIcon(android.R.drawable.ic_menu_edit)
       .setContentTitle("生活摇一摇采集已开启").setContentText("在已开启的订单或投资页面摇动手机").setContentIntent(open).setOngoing(true).build()
     if(Build.VERSION.SDK_INT>=34)startForeground(5204,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(5204,notification)
     foreground=true
   }catch(e:Exception){
     android.util.Log.w("LifeShake","Foreground listening unavailable",e)
     listen(null);BillShakeStatus.message="系统未允许后台监听，请解除 Life 电池与后台限制，服务会自动重试";return
   }
   val unlocked=getSystemService(PowerManager::class.java).isInteractive && !getSystemService(KeyguardManager::class.java).isKeyguardLocked
   val recovering=unlocked && listeningAccount==account && shakeMonitor.needsRestart(android.os.SystemClock.elapsedRealtime())
   if(recovering){
     android.util.Log.w("LifeShake","Sensor samples stalled; registering listener again")
     listen(null)
   }
   listen(account.takeIf{unlocked})
   if(!unlocked)BillShakeStatus.message="锁屏时暂停摇动检测"
   else if(recovering && listeningAccount!=null)BillShakeStatus.message="传感器数据中断，已重新监听；若持续出现，请解除 Life 后台限制"
 }
 private fun listen(account:String?){
   if(account==listeningAccount)return
   sensors.unregisterListener(this);listeningAccount=null;shakeMonitor.stop()
   BillShakeStatus.sampling=false
   if(account!=null){
     val registered=try{sensors.registerListener(this,sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER),SensorManager.SENSOR_DELAY_GAME)}
       catch(e:RuntimeException){android.util.Log.w("LifeShake","Sensor registration failed",e);false}
     if(registered){
       listeningAccount=account;shakeMonitor.start(android.os.SystemClock.elapsedRealtime());BillShakeStatus.message="等待传感器，可在这里摇动测试"
     }else BillShakeStatus.message="加速度传感器不可用"
   }
 }
 override fun onAccuracyChanged(sensor:Sensor?,accuracy:Int){}
 override fun onSensorChanged(event:SensorEvent){
   val account=listeningAccount?:return
   if(active!==this)return
   val shaken=shakeMonitor.sample(event.timestamp/1_000_000,android.os.SystemClock.elapsedRealtime(),event.values[0],event.values[1],event.values[2])?:return
   if(!BillShakeStatus.sampling){BillShakeStatus.sampling=true;BillShakeStatus.message="已收到传感器数据，可摇动测试"}
   if(!shaken || takeoutWork?.isActive==true)return
   val app=application as ShadowApp
   val owner=app.activeCaptureSession()
   if(owner==null || owner.accountId!=account || !unlocked()){refreshShake();return}
   val root=rootInActiveWindow
   val pkg=root?.packageName?.toString()
   android.util.Log.i("LifeShake","Gesture recognized; source=${pkg?:"unavailable"}")
   if(pkg==packageName){root.releaseNode();feedback("已识别摇动。打开已启用的账单、订单或投资列表后再摇动");return}
   if(pkg==null){root?.releaseNode();feedback("已识别摇动，但当前页面不可读取，请打开单笔账单详情");return}
   if(InvestmentScene.entries.any { it.pkg==pkg && InvestmentShake.enabled(this,owner,it) }) {
     val window=root.windowId
     root.releaseNode()
     if(takeoutWork?.isActive==true)return
     pending?.cancel();automatic?.cancel();autoCycle.invalidate()
     takeoutWork=scope.launch(Dispatchers.Main) {
       try { captureInvestmentOrBill(app,owner,pkg,window) }
       catch(c:CancellationException){throw c}
       catch(_:Exception){feedback("无法读取该列表，请回到来源应用重试。")}
     }
     return
   }
   if(pkg !in billPlatforms){
     val originalWindow=root.windowId
     root.releaseNode();if(takeoutWork?.isActive==true)return
     if(!CaptureAppPermissions.shake(this,owner,pkg)){
       if(pkg in takeoutPackages)feedback("此应用的摇一摇尚未开启，请到 Life「订单 → 摇一摇与自动记账设置」选择此应用并打开开关")
       return
     }
     reminder.leave()
     pending?.cancel();automatic?.cancel();autoCycle.invalidate()
     if(pkg !in takeoutApps)feedback("已识别摇动，打开订单采集浮条，点完成保存或取消")
     takeoutWork=scope.launch(Dispatchers.Main){try{
       if(pkg !in takeoutApps)delay(2200)
       collectTakeoutOrder(owner,pkg,originalWindow);feedback(BillShakeStatus.message)
     }catch(e:TimeoutCancellationException){feedback("订单采集超时，请重新打开详情后摇动")}
      catch(e:CancellationException){throw e}
      catch(e:Exception){feedback(e.message?:"订单采集未完成，请重试")}
      finally{orderAccess.close()}}
     return
   }
   if (!CaptureAppPermissions.shake(this, owner, pkg)) {
     root.releaseNode()
     return
   }
   val text=readCapturePage(root,billOnly=true)
   if(text==null || !resemblesBillDetail(text, billPlatforms[pkg])){
     feedback("已识别摇动，未读到单笔账单详情；请点进一笔账单并展开交易号");return
   }
   feedback("已识别摇动，正在收录账单")
   scope.launch(Dispatchers.Main){
     try{savePage(app,owner,pkg,text,true)}
     catch(e:CancellationException){throw e}catch(_:Exception){feedback("账单未保存，请回 Life 检查登录与存储")}
   }
 }
 private suspend fun captureInvestmentOrBill(app:ShadowApp,owner:ProductSession,pkg:String,window:Int) {
   fun sameWindow():Boolean {
     val root=rootInActiveWindow ?: return false
     return try { root.windowId==window && root.packageName?.toString()==pkg } finally { root.releaseNode() }
   }
   val metrics=resources.displayMetrics
   val boxes=orderReader.read {
     val root=rootInActiveWindow ?: return@read null
     if(root.windowId!=window || root.packageName?.toString()!=pkg){root.releaseNode();return@read null}
     readTakeoutNodeBoxes(root,metrics.widthPixels,metrics.heightPixels)
   }
   if(!app.activeCaptureSession().sameCaptureOwner(owner) || !unlocked() || !sameWindow())return
   val snapshot=boxes?.let{investmentSnapshot(pkg,it)}
   if(snapshot!=null) {
     if(!InvestmentShake.enabled(this,owner,snapshot.scene)){feedback("此投资列表的摇一摇尚未开启。");return}
     val zone = if (snapshot.scene == InvestmentScene.Trades) ZoneId.of("Asia/Shanghai") else ZoneId.systemDefault()
     val target = lifeWorkspaceIntent(this, "com.shadow.life.INVESTMENT_PREVIEW_ACTIVITY").bindCaptureOwner(owner)
       .putExtra("investment_snapshot", snapshot.json().toString())
       .putExtra("investment_date", java.time.LocalDate.now(zone).toString())
       .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
     startActivity(target)
     return
   }
   if (pkg in billPlatforms && CaptureAppPermissions.shake(this, owner, pkg)) {
     val text = readPaymentFrame(pkg, window)
     if (text != null && resemblesBillDetail(text, billPlatforms[pkg]) && sameWindow() && unlocked() &&
         app.activeCaptureSession().sameCaptureOwner(owner) && CaptureAppPermissions.shake(this, owner, pkg)) {
       feedback("已识别摇动，正在收录账单")
       savePage(app, owner, pkg, text, true)
       return
     }
     if (text?.lineSequence()?.any { it.trim() == "账单详情" } == true) {
       feedback("未读到完整账单，请展开订单号、金额和时间后再摇一次。")
       return
     }
   }
   feedback("未识别到完整行。请显示列表标题、列名和至少一行完整数据，再摇一次。")
 }
 private fun feedback(message:String){BillShakeStatus.message=message;android.util.Log.i("LifeShake",message);Toast.makeText(this,message,Toast.LENGTH_LONG).show()}
 override fun onAccessibilityEvent(event:AccessibilityEvent?){
   if(takeoutWork?.isActive==true){
     if(orderAccess.active && event?.eventType==AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
        event.packageName?.toString()!=packageName)orderAccess.window(event.packageName?.toString(),event.windowId)
     return
   }
   if(event==null||event.eventType !in setOf(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,AccessibilityEvent.TYPE_WINDOWS_CHANGED))return
   val app=application as ShadowApp;val session=app.activeCaptureSession()?:run{autoCycle.invalidate();automatic?.cancel();breakSession();return}
   if(!unlocked()){autoCycle.invalidate();automatic?.cancel();breakSession();return}
   var name=event.packageName?.toString();var window=event.windowId
   if(event.eventType==AccessibilityEvent.TYPE_WINDOWS_CHANGED){
     val root=rootInActiveWindow?:run{orderAccess.close();reminder.leave();return}
     name=root.packageName?.toString();window=root.windowId;root.releaseNode()
   }
   val pkg=name?:run{orderAccess.close();reminder.leave();return}
   if(pkg==packageName && event.eventType!=AccessibilityEvent.TYPE_WINDOWS_CHANGED &&
       event.className?.toString()?.startsWith(packageName)!=true)return
   // Status bar, keyboard and overlay updates are not foreground transitions.
   if(event.eventType==AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED){
     if(reminder.otherWindow(session,pkg,window))return
   }else{
     orderAccess.window(pkg,window)
     reminder.window(session,pkg,window)
   }
   if(event.eventType!=AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED&&automaticTarget!="${session.accountId}:$pkg:$window"){
     autoCycle.invalidate();automatic?.cancel();automatic=null
   }
   if(event.eventType==AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED){
     val activity=event.className?.toString().orEmpty()
     if(!activity.startsWith("android.")&&!activity.startsWith("androidx.") &&
        (pkg !in takeoutApps || activity.endsWith("Activity") || isTakeoutPaymentWindow(activity) || orderActivity(pkg,window).isBlank()))
       activityByWindow[window]=pkg to activity
     while(activityByWindow.size>20)activityByWindow.remove(activityByWindow.keys.first())
   }
   // Use a random token per foreground app. The source ID is also accepted by older servers.
   if(event.eventType==AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
      pkg!=sessionPackage && pkg!="com.android.systemui" && event.className?.toString()?.startsWith(pkg)==true){
     breakSession()
     sessionPackage=pkg
   }
   if(pkg==packageName)return
   if(autoRule(session.accountId,pkg)!=null){
     val entered=event.eventType==AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
         (event.contentChangeTypes and AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_APPEARED!=0 ||
          event.contentChangeTypes==0 && event.className?.toString()==orderActivity(pkg,window))
     schedulePaymentRead(session.accountId,pkg,window,entered)
     return
   }
   if(!CaptureAppPermissions.screen(this@LifeScreenCaptureService,session,pkg))return
   if(pkg in takeoutApps && (event.isPassword || isTakeoutPaymentWindow(orderActivity(pkg,window)))) {
     orderAccess.close();reminder.leave();pending?.cancel()
     return
   } else if(pkg in takeoutApps) {
     reminder.prepare(session,pkg,window)
     if(takeoutContainer(pkg,orderActivity(pkg,window)) &&
         reminder.skipUpdate(session,pkg,window,event.eventType==AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED))return
   }
   if(pending?.isActive==true) {
     if((pendingPackage==pkg && pendingWindow==window) || pkg !in takeoutApps ||
        event.eventType==AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)return
     pending?.cancel()
   }
   pendingPackage=pkg;pendingWindow=window
   pending=scope.launch(Dispatchers.Main){
     delay(700)
     if(!app.activeCaptureSession().sameCaptureOwner(session)||!unlocked())return@launch
     if(!CaptureAppPermissions.screen(this@LifeScreenCaptureService,session,pkg))return@launch
     var controls=reminder.controls(session,pkg,window)
     val enhanced=controls!=null && takeoutContainer(pkg,orderActivity(pkg,window))
     suspend fun readFrame(evidence:TakeoutControls?):String? {
       if(enhanced && !orderAccess.ensure(session,pkg,window,shake=false))return null
       val root=rootInActiveWindow ?: return null
       if(root.packageName?.toString()!=pkg || (pkg in takeoutApps && root.windowId!=window)){
         root.releaseNode();return null
       }
       return if(pkg in takeoutApps) withContext(Dispatchers.Default) {
         readCapturePage(root,controls=evidence)
       } else readCapturePage(root,controls=evidence)
     }
     var text=readFrame(controls)
     // First frame during navigation can be incomplete. Retry once with a new tree and no old facts.
     if(text==null && controls!=null && !controls.rejected && reminder.wants(session,pkg,window)){
       delay(400)
       if(!unlocked() || !app.activeCaptureSession().sameCaptureOwner(session) ||
          !CaptureAppPermissions.screen(this@LifeScreenCaptureService,session,pkg))return@launch
       controls=reminder.controls(session,pkg,window) ?: return@launch
       text=readFrame(controls)
     }
     if(controls!=null && reminder.wants(session,pkg,window)){
       if(enhanced && !orderAccess.fresh(pkg,window))text=null
       if(enhanced && (controls.rejected || controls.editing))orderAccess.close()
       reminder.page(text,controls)
     }
     if(text==null)return@launch
     // Once read, keep the write alive across app changes. Only the waiting read may be superseded.
     pending=null
     try{savePage(app,session,pkg,text,false)}catch(e:CancellationException){throw e}catch(_:Exception){/* A later page event can retry. */}
   }
 }

 private suspend fun savePage(app:ShadowApp,owner:ProductSession,name:String,text:String,shaken:Boolean,paymentRule:PaymentAutoRule?=null,
     current:()->Boolean={true}):Unit=enqueueLock.withLock {
   if(!app.activeCaptureSession().sameCaptureOwner(owner)||!unlocked()||!current())return
   if(shaken && !CaptureAppPermissions.shake(this,owner,name))return
   if(!shaken && paymentRule==null && !CaptureAppPermissions.screen(this,owner,name))return
   val account=owner.accountId
   if(paymentRule!=null&&(autoRule(account,name)!=paymentRule||!unlocked()))throw CancellationException("付款识别已关闭")
   val now=Instant.now()
   if(sessionPackage!=name){ sessionPackage=name; sessionToken=null }
   val token=sessionToken ?: java.util.UUID.randomUUID().toString().replace("-","").also { sessionToken=it }
   val contentHash = sha256Hex(if(shaken||paymentRule!=null)text else token+text)
   val key = "${owner.subjectId}:${owner.apiBase}:$account:$name:${if(paymentRule!=null)"automatic" else if(shaken)"expense" else "observe"}"
   val previous=last[key]
   if(paymentRule==null&&previous!=null&&previous.first==contentHash&&now.epochSecond-previous.second<600){
     if(shaken)feedback("这页账单近期已保存，请在首页「最近记录」查看")
     return
   }
   val digest = sha256Hex("$key:${now.toEpochMilli()}:${java.util.UUID.randomUUID()}")
   val item=JSONObject().put("source_id","screen_${token}_$digest").put("kind","screen_text").put("title",if(paymentRule!=null)"付款自动识别 · "+(if(paymentRule.platform=="wechat")"微信" else "支付宝") else if(shaken)"摇一摇补记 · "+(if(billPlatforms[name]=="wechat")"微信" else "支付宝") else text.lineSequence().first().take(200)).put("text",text).put("app_package",name).put("started_at",now.toString()).put("ended_at",now.toString()).put("time_zone",ZoneId.systemDefault().id)
   if(paymentRule!=null)item.put("payment_context",JSONObject().put("platform",paymentRule.platform).put("source_account",paymentRule.sourceAccount).put("trigger","payment_success"))
   app.enqueueActivities(this,JSONArray().put(item),account,recordExpenses=shaken||paymentRule!=null,expectedOwner=owner,
       stableCommandId=if(shaken||paymentRule!=null)"cmd_payment_$digest" else null)
   last[key]=contentHash to now.epochSecond;if(last.size>50)last.remove(last.keys.first())
   if(shaken && app.activeCaptureSession().sameCaptureOwner(owner) && unlocked())feedback("账单已存手机，待同步。请在首页「最近记录」查看处理结果")
 }
 override fun onInterrupt(){orderAccess.close();reminder.leave();takeoutWork?.cancel();pending?.cancel();automatic?.cancel();autoCycle.invalidate()}
 private fun disconnect(){
   orderAccess.close()
   takeoutWork?.cancel();takeoutWork=null
   shakeWatch?.cancel();shakeWatch=null
   settings.unregisterOnSharedPreferenceChangeListener(preferenceWatch)
   stopOwnerWatch?.invoke();stopOwnerWatch=null
   listen(null);stopForeground(STOP_FOREGROUND_REMOVE);foreground=false
   if(active===this){active=null;BillShakeStatus.message="屏幕内容服务已断开，请检查系统后台限制与辅助服务开关"}
   autoCycle.invalidate();automatic?.cancel();breakSession()
 }
 override fun onUnbind(intent:Intent?):Boolean{disconnect();return super.onUnbind(intent)}
 override fun onDestroy(){disconnect();unregisterReceiver(screenState);paymentReader.shutdownNow();orderReader.close();scope.cancel();super.onDestroy()}
}

// AccessibilityNodeInfo was pooled only before Android 13.
@Suppress("DEPRECATION")
internal fun AccessibilityNodeInfo.releaseNode() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) recycle()
}

/** Takes ownership of the entire tree, including the root, even if reading fails. */
internal fun readCapturePage(root:AccessibilityNodeInfo,billOnly:Boolean=false,controls:TakeoutControls?=null):String? =
 readCompleteCaptureText(AndroidCaptureTextNode(root,controls?.let {
   android.graphics.Rect().also(root::getBoundsInScreen)
 }),billOnly,controls)
private class AndroidCaptureTextNode(private val node:AccessibilityNodeInfo,private val frame:android.graphics.Rect?,
                                     private val actionDepth:Int=0,
                                     private val disabledParent:Boolean=false):CaptureTextNode{
 override val enabled get()=node.isEnabled && !disabledParent
 @Suppress("DEPRECATION")
 override val selected get()=node.isSelected||node.isChecked
 override val focused get()=node.isFocused
 override val actionable get()=actionDepth>0||node.isClickable||node.className?.toString()?.endsWith("Button")==true
 override val visible get()=node.isVisibleToUser
 override val editable get()=node.isEditable
 override val secret get()=node.isPassword||(Build.VERSION.SDK_INT>=34&&node.isAccessibilityDataSensitive)
 override val text get()=node.text?.toString()
 override val description get()=node.contentDescription?.toString()
 override val childCount get()=node.childCount
 override fun footerBox(value:String):OrderTextBox? {
   if(frame==null || value.length>16 || (!actionable && value.first() !in "¥￥.0123456789"))return null
   val b=android.graphics.Rect().also(node::getBoundsInScreen)
   if(b.isEmpty || b.top<frame.bottom-frame.height()/5 || !frame.contains(b))return null
   return OrderTextBox(b.left,b.top,b.width(),b.height(),value)
 }
 // Inherit actions through at most two small groups. Never inherit from the whole list.
 override fun child(index:Int)=node.getChild(index)?.let{
   val depth=when{
     frame==null || !enabled || node.childCount>4 -> 0
     node.isClickable -> 2
     else -> (actionDepth-1).coerceAtLeast(0)
   }
   AndroidCaptureTextNode(it,frame,depth,frame!=null && !enabled)
 }
 override fun release() = node.releaseNode()
}
