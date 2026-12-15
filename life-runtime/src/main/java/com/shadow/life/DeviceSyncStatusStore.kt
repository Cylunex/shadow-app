package com.shadow.life

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class DeviceSyncStatus(
  val samsungState:String="idle",val samsungMessage:String="尚未连接",val samsungUpdatedAt:Long=0,val samsungRecords:Int=0,
  val scaleState:String="idle",val scaleMessage:String="尚未开始称重",val scaleUpdatedAt:Long=0,
  val scaleLastWeight:String?=null,val scaleLastModel:String?=null,val scaleMeasuredAt:Long=0,
  val scalePendingWeight:String?=null,val samsungLastReadAt:Long=0,val samsungLastUploadedAt:Long=0,
  val scaleMeasurementSubject:String?=null,val scaleLastCommandId:String?=null,val samsungConnected:Boolean=false,
  val healthConnectSubject:String?=null,val healthConnectUploadedAt:Long=0
){
  val samsungReading get()=samsungState in setOf("authorizing","syncing")
  val scaleActive get()=scaleState in setOf("starting","scanning","detected","collecting","reading","needs_config","key_mismatch")
}

class DeviceSyncStatusStore(context:Context){
  private val writer=CoroutineScope(SupervisorJob()+Dispatchers.IO)
  private val writeMutex=Mutex()
  private val values=EncryptedSharedPreferences.create(
    context,"shadow-life-device-sync",
    MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
  )
  fun current(accountId:String):DeviceSyncStatus {
    val state=values.getString(key(accountId,"samsung_state"),"idle").orEmpty()
    val updatedAt=values.getLong(key(accountId,"samsung_updated_at"),0)
    val stale=state in setOf("syncing","authorizing")&&System.currentTimeMillis()-updatedAt>300_000L
    return DeviceSyncStatus(
      samsungState=if(stale)"paused" else state,
      samsungMessage=if(stale)"上次读取已中断，等待恢复" else values.getString(key(accountId,"samsung_message"),"尚未连接").orEmpty(),
      samsungUpdatedAt=updatedAt,
      samsungRecords=values.getInt(key(accountId,"samsung_records"),0),
      scaleState=values.getString(key(accountId,"scale_state"),"idle").orEmpty(),
      scaleMessage=values.getString(key(accountId,"scale_message"),"尚未开始称重").orEmpty(),
      scaleUpdatedAt=values.getLong(key(accountId,"scale_updated_at"),0),
      scaleLastWeight=values.getString(key(accountId,"scale_weight"),null),
      scaleMeasurementSubject=values.getString(key(accountId,"scale_measurement_subject"),null),
      scaleLastCommandId=values.getString(key(accountId,"scale_command_id"),null),
      scaleLastModel=values.getString(key(accountId,"scale_model"),null),
      scaleMeasuredAt=values.getLong(key(accountId,"scale_measured_at"),0),
      scalePendingWeight=values.getString(key(accountId,"scale_pending_weight"),null),
      samsungLastReadAt=values.getLong(key(accountId,"samsung_last_read_at"),0),
      samsungLastUploadedAt=values.getLong(key(accountId,"samsung_last_uploaded_at"),if(state=="committed")updatedAt else 0),
      healthConnectSubject=values.getString(key(accountId,"hc_subject"),null),
      healthConnectUploadedAt=values.getLong(key(accountId,"hc_uploaded_at"),0),
      samsungConnected=samsungConnected(accountId)
    )
  }
  fun observe(accountId:String):Flow<DeviceSyncStatus> = callbackFlow{
    val prefix="$accountId:"
    val listener=SharedPreferences.OnSharedPreferenceChangeListener{_,changed->if(changed?.startsWith(prefix)==true)trySend(Unit)}
    values.registerOnSharedPreferenceChangeListener(listener);trySend(Unit);awaitClose{values.unregisterOnSharedPreferenceChangeListener(listener)}
  }.conflate().map{withContext(Dispatchers.IO){current(accountId)}}.distinctUntilChanged()
  fun updateSamsung(accountId:String,state:String,message:String,records:Int?=null,readCompleted:Boolean=false){
    writeStatus {
      val now=System.currentTimeMillis()
      putString(key(accountId,"samsung_state"),state)
      putString(key(accountId,"samsung_message"),message)
      putLong(key(accountId,"samsung_updated_at"),now)
      records?.let{putInt(key(accountId,"samsung_records"),it)}
      if(readCompleted)putLong(key(accountId,"samsung_last_read_at"),now)
    }
  }
  internal fun recordHealthConnectUpload(accountId:String,subjectId:String) {
    writeStatus {
      putString(key(accountId,"hc_subject"),subjectId)
      putLong(key(accountId,"hc_uploaded_at"),System.currentTimeMillis())
    }
  }
  fun recordSamsungUpload(accountId:String){
    writeStatus { putLong(key(accountId,"samsung_last_uploaded_at"),System.currentTimeMillis()) }
  }
  internal fun samsungConnected(accountId:String):Boolean = values.getBoolean(key(accountId,"samsung_connected"),
    values.getLong(key(accountId,"samsung_last_read_at"),0)>0 ||
      values.getLong(key(accountId,"samsung_last_uploaded_at"),0)>0 || values.getString(key(accountId,"samsung_state"),null)=="committed")
  internal fun setSamsungConnected(accountId:String,connected:Boolean):Boolean {
    val preference=key(accountId,"samsung_connected")
    if(values.contains(preference)&&values.getBoolean(preference,false)==connected)return false
    check(values.edit().putBoolean(preference,connected).commit()){ "无法保存健康数据来源" }
    return true
  }
  internal fun samsungProgress(accountId:String)=SamsungReadProgress.decode(values.getString(key(accountId,"samsung_read_progress"),null))
  internal fun saveSamsungProgress(accountId:String,progress:SamsungReadProgress?){
    check(values.edit().putString(key(accountId,"samsung_read_progress"),progress?.encode()).commit()){"无法保存 Samsung Health 读取进度"}
  }
  fun updateScale(accountId:String,state:String,message:String,pendingWeight:String?=null){
    writeStatus {
      putString(key(accountId,"scale_state"),state)
      putString(key(accountId,"scale_message"),message)
      putLong(key(accountId,"scale_updated_at"),System.currentTimeMillis())
      putString(key(accountId,"scale_pending_weight"),pendingWeight)
    }
  }
  fun recordScale(accountId:String,weight:String,model:String,measuredAt:Long,updateState:Boolean=true,subjectId:String?=null,commandId:String?=null){
    writeStatus {
      if(updateState){
        putString(key(accountId,"scale_state"),"queued")
        putString(key(accountId,"scale_message"),"已收到稳定读数，等待上传")
        putLong(key(accountId,"scale_updated_at"),System.currentTimeMillis())
        remove(key(accountId,"scale_pending_weight"))
      }
      putString(key(accountId,"scale_measurement_subject"),subjectId)
      putString(key(accountId,"scale_command_id"),commandId)
      putString(key(accountId,"scale_weight"),weight)
      putString(key(accountId,"scale_model"),model)
      putLong(key(accountId,"scale_measured_at"),measuredAt)
    }
  }
  private fun writeStatus(edit:SharedPreferences.Editor.()->Unit){
    // Acquire the lock in call order so progress and terminal states are presented in order.
    writer.launch(start=CoroutineStart.UNDISPATCHED){
      writeMutex.withLock{withContext(Dispatchers.IO){values.edit().apply(edit).apply()}}
    }
  }
  private fun key(accountId:String,name:String)="$accountId:$name"
}
