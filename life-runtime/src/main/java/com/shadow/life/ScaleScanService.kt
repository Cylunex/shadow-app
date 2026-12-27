package com.shadow.life

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Build
import android.os.ParcelUuid
import android.os.SystemClock
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

@ConsistentCopyVisibility
data class ScaleScanProgress internal constructor(
  val accountId: String, val subjectId: String, val generation: Long,
  val stage: String, val message: String, val weight: String?,
)

class ScaleScanService:Service(){
  private val handler=Handler(Looper.getMainLooper());private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
  private val bodyUuid=ParcelUuid.fromString("0000181b-0000-1000-8000-00805f9b34fb");private val miBeaconUuid=ParcelUuid.fromString("0000fe95-0000-1000-8000-00805f9b34fb")
  private var scanner:BluetoothLeScanner?=null;private var callback:ScanCallback?=null;private var accountId:String?=null;private var sawAdvertisement=false
  private val pending=ScaleReadingWindow(handler,SETTLE_MS,::enqueue)
  private val s400=S400ReadingWindow(handler,SETTLE_MS,::measurement,::enqueue,::showWeight)
  private val scalePreferences by lazy { ScalePreferences(this) }
  private data class Owner(val id:String,val subject:String,val generation:Long,val api:String)
  private fun ProductSession.scaleOwner()=Owner(accountId,subjectId,generation,apiBase)
  private var scanOwner:Owner?=null
  private var scanStartedAt=0L
  private var lastBindkeyWarning:String?=null
  @Volatile private var accepting=false
  @Volatile private var scanGeneration=0
  private val finish=Runnable {
    if (!savePending("scan_timeout")) {
      Log.i(TAG,"BLE scan timed out saw_advertisement=$sawAdvertisement")
      endScan("timeout","三分钟内未收到稳定读数")
    }
  }

  override fun onBind(intent:Intent?):IBinder?=null
  override fun onCreate(){super.onCreate();getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL,"体脂秤称重",NotificationManager.IMPORTANCE_LOW))}
  override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
    if (!intent.matchesCaptureOwner(application as ShadowApp)) {
      if (accountId == null) stopSelfResult(startId)
      return START_NOT_STICKY
    }
    if(intent?.action==ACTION_CANCEL){
      if(accountId==null||accountId==intent.getStringExtra(EXTRA_ACCOUNT_ID)){
        accepting=false;val generation=++scanGeneration
        handler.removeCallbacksAndMessages(null);stopScan();pending.clear();s400.clear()
        updateStatus("cancelled","已取消接收，已保存的读数会继续同步")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopAfterWrites(generation)
      }
      return START_NOT_STICKY
    }
    val requestedOwner = (application as ShadowApp).activeCaptureSession()
      ?.takeIf { it.accountId == intent?.getStringExtra(EXTRA_ACCOUNT_ID) }?.scaleOwner()
    if (requestedOwner == null) {
      if (scanOwner == null) stopSelfResult(startId)
      return START_NOT_STICKY
    }
    if (scanOwner == requestedOwner && liveProgress.value != null) return START_NOT_STICKY
    scanGeneration++
    handler.removeCallbacksAndMessages(null)
    pending.clear()
    s400.clear()
    accepting=true
    accountId = requestedOwner.id
    scanOwner = requestedOwner
    sawAdvertisement=false
    scanStartedAt=SystemClock.elapsedRealtime()
    lastBindkeyWarning=null
    updateStatus("scanning","正在扫描，三分钟内上秤即可")
    startForeground(NOTIFICATION_ID,notification("三分钟内上秤即可记录"))
    handler.postDelayed(finish,TIMEOUT_MS)
    restartScan()
    return START_NOT_STICKY
  }
  override fun onDestroy(){
    accepting=false
    liveProgress.value = null
    handler.removeCallbacksAndMessages(null)
    stopScan()
    scope.cancel()
    super.onDestroy()
  }

  @SuppressLint("MissingPermission")
  private fun restartScan(){
    stopScan()
    if(!hasBluetoothScanPermission()){
      endScan("needs_permission","请授权附近设备后重试")
      return
    }
    val adapter=getSystemService(BluetoothManager::class.java)?.adapter
    if(adapter?.isEnabled!=true){
      endScan("bluetooth_off","蓝牙未开启")
      return
    }
    val bleScanner=adapter.bluetoothLeScanner
    if(bleScanner==null){
      endScan("error","蓝牙扫描不可用")
      return
    }
    scanner=bleScanner
    val generation=scanGeneration
    val active=object:ScanCallback(){
      override fun onScanResult(callbackType:Int,result:ScanResult){
        if(!accepting||generation!=scanGeneration)return
        val record=result.scanRecord?:return
        val address=result.device?.address?:"unknown"
        record.getServiceData(bodyUuid)?.let { data ->
          handler.post {
            if(!accepting||generation!=scanGeneration)return@post
            advertisement("体脂秤 2")
            XiaomiScaleParser.parseScale2(data)?.let{accept(address,it,broadcastId(address,data))}
          }
        }
        record.getServiceData(miBeaconUuid)?.takeIf(XiaomiScaleParser::isS400)?.let { data ->
          handler.post {
            if(!accepting||generation!=scanGeneration)return@post
            advertisement("S400")
            acceptS400(address,data)
          }
        }
      }
      override fun onScanFailed(errorCode:Int){
        handler.post {
          if(!accepting||generation!=scanGeneration)return@post
          Log.w(TAG,"BLE scan failed code=$errorCode")
          if(!savePending("scan_failed"))endScan("error","扫描失败（$errorCode），请重试")
        }
      }
    }
    callback=active
    val settings=ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES).setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE).setReportDelay(0).build()
    val filters=listOf(ScanFilter.Builder().setServiceData(bodyUuid,byteArrayOf()).build(),ScanFilter.Builder().setServiceData(miBeaconUuid,byteArrayOf()).build())
    try{
      bleScanner.startScan(filters,settings,active)
      Log.i(TAG,"BLE scan started")
    }catch(_:Exception){
      try{
        bleScanner.startScan(null,settings,active)
        Log.i(TAG,"BLE fallback scan started")
      }catch(error:Exception){
        Log.w(TAG,"BLE scan start failed type=${error.javaClass.simpleName}")
        endScan("error","蓝牙扫描无法启动，请重试")
      }
    }
  }

  private fun savePending(reason:String):Boolean {
    return s400.finishFirst(reason)||pending.finishFirst(reason)
  }

  private fun endScan(state:String,message:String){
    accepting=false
    handler.removeCallbacks(finish)
    stopScan()
    pending.clear()
    s400.clear()
    updateStatus(state,message)
    stopAfterWrites(scanGeneration)
  }

  private fun stopAfterWrites(generation:Int){
    val writes=scope.coroutineContext.job.children.toList()
    scope.launch{writes.joinAll();handler.post{if(generation==scanGeneration)stopSelf()}}
  }
  @SuppressLint("MissingPermission")
  private fun stopScan() {
    val active = callback
    val current = scanner
    callback = null
    scanner = null
    if (active == null || current == null || !hasBluetoothScanPermission()) return
    try {
      current.stopScan(active)
    } catch (_: SecurityException) {
      // Bluetooth permission was revoked between the check and stopScan.
    } catch (_: IllegalStateException) {
      // The Bluetooth adapter is already off.
    }
  }

  private fun hasBluetoothScanPermission():Boolean=if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.S){
    ContextCompat.checkSelfPermission(this,Manifest.permission.BLUETOOTH_SCAN)==PackageManager.PERMISSION_GRANTED&&ContextCompat.checkSelfPermission(this,Manifest.permission.BLUETOOTH_CONNECT)==PackageManager.PERMISSION_GRANTED
  }else ContextCompat.checkSelfPermission(this,Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED

  private fun acceptS400(address: String, data: ByteArray) {
    val key = runCatching { scalePreferences.s400Bindkey() }.getOrNull()
    val parsed = when (val result = XiaomiScaleParser.inspectS400(data, address, key)) {
      is S400ParseResult.Measurement -> result
      S400ParseResult.NotMeasurement, S400ParseResult.InvalidFrame -> return
      S400ParseResult.MissingBindkey -> { warnBindkey("needs_config", "检测到 S400；需要配置这台秤的 32 位 BLE bindkey"); return }
      S400ParseResult.BindkeyMismatch -> { warnBindkey("key_mismatch", "S400 bindkey 已保存，但与当前体脂秤不匹配"); return }
    }
    val device = address.uppercase(Locale.US)
    val broadcast = broadcastId(device, data)
    val sequence = data[4].toInt() and 0xff
    val receivedAt = SystemClock.elapsedRealtime()
    for (frame in listOf(parsed.frame) + parsed.additionalFrames) {
      if (!accepting) return
      if (frame.reset) clearSavedBroadcast(device, frame.profileId) else if (alreadySaved(broadcast)) continue
      s400.accept(device, frame, broadcast, sequence, receivedAt)
    }
  }
  private fun warnBindkey(state:String,message:String){
    if(lastBindkeyWarning==state)return
    lastBindkeyWarning=state
    Log.i(TAG,"S400 frame could not be read state=$state")
    if(s400.hasReading||pending.hasReading)return
    update(message)
    updateStatus(state,message)
  }
  private fun accept(address:String,frame:XiaomiScaleFrame,broadcast:String){
    if(alreadySaved(broadcast))return
    val next=measurement(address,frame,broadcast)
    val windowKey=listOf(address,frame.model,frame.weightKg,frame.measuredAt).joinToString("|")
    val old=pending[windowKey]
    val merged=old?.copy(broadcastIds=old.broadcastIds.withBroadcast(broadcast),frame=frame.copy(impedanceLow=frame.impedanceLow?:old.frame.impedanceLow))?:next
    if(merged.frame.impedanceLow!=null){
      if(!pending.finish(windowKey,"impedance"){merged})enqueue(merged,"impedance")
    }else if(pending.collect(windowKey,merged))showWeight(merged)
  }
  private fun showWeight(measurement:ScaleMeasurement){
    val weight=measurement.frame.weightKg?:return
    Log.i(TAG,"Weight received model=${measurement.frame.model} elapsed_ms=${SystemClock.elapsedRealtime()-scanStartedAt}")
    val formatted=scaleDecimal(weight)
    update("已收到 $formatted kg，等待体成分")
    updateStatus("collecting","等待体成分",formatted)
  }
  private fun broadcastId(address: String, data: ByteArray) =
    sha256Hex(address.uppercase(Locale.US) + ":" + data.toHexString())
  private val broadcasts by lazy { getSharedPreferences("scale-broadcasts",MODE_PRIVATE) }
  private fun broadcastOwner(owner: Owner) = sha256Hex(listOf(owner.id, owner.subject, owner.api.trimEnd('/')).joinToString("\u0000"))
  private fun alreadySaved(id:String):Boolean {
    val account=scanOwner?.let(::broadcastOwner)?:return false
    val key="saved:$account:$id"
    val at=broadcasts.getLong(key,-1)
    return at>=0 && SystemClock.elapsedRealtime()-at in 0..30_000
  }
  private fun clearSavedBroadcast(address:String,profile:Int?) {
    val account=scanOwner?.let(::broadcastOwner)?:return
    val group="group:$account:${sha256Hex(address)}:$profile"
    val ids=broadcasts.getStringSet(group,null).orEmpty()
    val edit=broadcasts.edit().remove(group)
    for(id in ids)edit.remove("saved:$account:$id")
    edit.apply()
  }
  private fun rememberBroadcast(measurement:ScaleMeasurement,account:String) {
    val group="group:$account:${sha256Hex(measurement.address)}:${measurement.frame.profileId}"
    val edit=broadcasts.edit()
    val now=SystemClock.elapsedRealtime()
    for((key,value) in broadcasts.all)if(key.startsWith("saved:") && value is Long && now-value !in 0..30_000)edit.remove(key)
    if(measurement.frame.profileId!=null)edit.putStringSet(group,measurement.broadcastIds)
    for(id in measurement.broadcastIds)edit.putLong("saved:$account:$id",now)
    edit.apply()
  }

  private fun measurement(address:String,frame:XiaomiScaleFrame,broadcast:String):ScaleMeasurement{
    val zone=ZoneId.systemDefault()
    val instant=normalize(frame.measuredAt,zone)
    // Use the scale's timestamp when it provides one. For radio-only frames
    // the first observed instant belongs to this scan, independent of rounding.
    val identity=frame.measuredAt?.let{"clock:$it"}?:"received:${instant.toEpochMilli()}"
    val key="scale-v2-"+sha256Hex("$address|$identity|${frame.profileId}|${frame.weightKg}").take(40)
    return ScaleMeasurement(key,address,frame,setOf(broadcast),instant,zone)
  }
  private fun normalize(value:LocalDateTime?,zone:ZoneId):Instant{val now=Instant.now();if(value==null)return now;val candidate=runCatching{value.atZone(zone).toInstant()}.getOrElse{return now};val delta=Duration.between(candidate,now).toMillis();if(kotlin.math.abs(delta)<=10*60_000)return candidate;val quantum=15*60_000L;return candidate.plusMillis((delta.toDouble()/quantum).roundToLong()*quantum)}

  private fun enqueue(measurement:ScaleMeasurement,reason:String){
    val weight=measurement.frame.weightKg?:return
    if(!accepting)return
    val generation=scanGeneration
    val receivingOwner=scanOwner
    accepting=false
    stopScan()
    handler.removeCallbacks(finish)
    pending.clear()
    s400.clear()
    Log.i(TAG,"Saving weight model=${measurement.frame.model} reason=$reason elapsed_ms=${SystemClock.elapsedRealtime()-scanStartedAt}")
    update("正在保存 ${scaleDecimal(weight)} kg")
    updateStatus("reading","正在安全保存体重",scaleDecimal(weight))
    scope.launch {
      try {
        saveMeasurement(measurement,weight,receivingOwner,generation)
      } catch(error:CancellationException){
        throw error
      } catch(error:Exception){
        Log.w(TAG,"Measurement save failed type=${error.javaClass.simpleName}")
        withContext(Dispatchers.Main.immediate){
          if(generation==scanGeneration){
            endScan("error","读数保存失败，请重试")
          }
        }
      }
    }
  }
  private suspend fun saveMeasurement(measurement:ScaleMeasurement,weight:Double,receivingOwner:Owner?,generation:Int){
      val app=application as ShadowApp
      val session=app.activeCaptureSession()?.takeIf{it.scaleOwner()==receivingOwner}
      if(session==null){
        withContext(Dispatchers.Main.immediate){
          if(generation==scanGeneration){
            endScan("error","登录已失效，读数未保存")
          }
        }
        return
      }
      val settings = runCatching { scalePreferences.bodyProfile(session) }
      val payload = scaleMeasurementPayload(measurement.frame, settings.getOrNull()?.profile(), measurement.instant, measurement.zone)
      val instance = "android-scale-${sha256Hex(measurement.address).take(24)}"
      val fingerprint = sha256Hex("${measurement.frame.model}|${measurement.address}")
      val command=healthDeviceRecordCommand(session.accountId,session.subjectId,"scale",instance,fingerprint,"body",measurement.key,measurement.instant.toEpochMilli(),payload,"xiaomi-ble-2")
      val inserted=app.queue.enqueueCommand(session,command.commandId,command.capability,command.body)>=0
      rememberBroadcast(measurement,broadcastOwner(session.scaleOwner()))
      withContext(Dispatchers.Main.immediate){
        val current=generation==scanGeneration
        app.deviceSync.recordScale(session.accountId,scaleDecimal(weight),measurement.frame.model,measurement.instant.toEpochMilli(),updateState=current,subjectId=session.subjectId,commandId=command.commandId)
        // The exact command is already durable. Startup recovery schedules it again when needed.
        runCatching { SyncScheduler.schedule(this@ScaleScanService,session.accountId) }
          .onFailure { Log.w(TAG, "Scale upload scheduling deferred", it) }
        Log.i(TAG,"Stable measurement queued model=${measurement.frame.model} inserted=$inserted")
        if(current){
          liveProgress.value = null
          val estimate = when {
            payload.getJSONArray("observations").let { rows -> (0 until rows.length()).any { rows.getJSONObject(it).getBoolean("autofilled") } } -> "，含体成分"
            settings.isFailure -> "，暂时无法读取体成分档案"
            measurement.frame.impedanceLow != null && settings.getOrNull()?.profile() == null -> "，可补充本账号体成分档案"
            else -> ""
          }
          update("已保存 ${scaleDecimal(weight)} kg$estimate")
          handler.postDelayed({if(generation==scanGeneration)stopAfterWrites(generation)},4_000)
        }
      }
  }
  private fun notification(text:String):Notification{val open=PendingIntent.getActivity(this,0,lifeWorkspaceIntent(this),PendingIntent.FLAG_IMMUTABLE);return NotificationCompat.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_life_mark).setContentTitle("Shadow Life 体脂秤").setContentText(text).setContentIntent(open).setOngoing(true).build()}
  private fun update(text:String){getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID,notification(text))}
  private fun advertisement(model:String){if(sawAdvertisement)return;sawAdvertisement=true;Log.i(TAG,"BLE advertisement detected model=$model");updateStatus("detected","已发现 $model 广播，等待稳定读数")}
  private fun updateStatus(state: String, message: String, pendingWeight: String? = null) {
    val owner = scanOwner ?: return
    (application as ShadowApp).deviceSync.updateScale(owner.id, state, message, pendingWeight)
    liveProgress.value = if (state in activeStages) {
      ScaleScanProgress(owner.id, owner.subject, owner.generation, state, message, pendingWeight)
    } else null
  }

  companion object {
    private val activeStages = setOf("scanning", "detected", "collecting", "reading", "needs_config", "key_mismatch")
    private val liveProgress = MutableStateFlow<ScaleScanProgress?>(null)
    val progress = liveProgress.asStateFlow()
    const val ACTION_CANCEL = "com.shadow.life.CANCEL_SCALE"
    const val EXTRA_ACCOUNT_ID = "account_id"
    private const val TAG = "ScaleScan"
    private const val CHANNEL = "shadow-life-scale"
    private const val NOTIFICATION_ID = 1201
    private const val TIMEOUT_MS = 3 * 60_000L
    private const val SETTLE_MS = 12_000L
  }
}
