package com.shadow.life

import android.content.Context
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId

internal object OrderCaptureSettings {
 fun modeKey(account:String)="order_image_mode:$account"
 private fun applies(context:Context,account:String):Boolean{
  val scope=context.getSharedPreferences("activity_capture",0).getString("image_settings_scope:$account",null)?:return true
  val owner=(context.applicationContext as ShadowApp).activeCaptureSession()?.takeIf{it.accountId==account}?:return false
  return scope==org.json.JSONArray(listOf(owner.accountId,owner.subjectId,owner.apiBase)).toString()
 }
 // New captures use the Losna feed. Keep the user's explicit save-only choice.
 // Do not rewrite signed or already queued commands when upgrading.
 fun mode(context:Context,account:String):String {
  if(!applies(context,account))return "save"
  return when(context.getSharedPreferences("activity_capture",0).getString(modeKey(account),"losna")){
   "losna","llm" -> "losna"
   else -> "save"
  }
 }
 fun apply(context:Context,account:String,input:JSONObject):JSONObject {
  input.remove("vision_model_id")
  input.put("recognition",mode(context,account))
  return input
 }
}

/** Shared originals are routed without trying to OCR/classify the image on the phone. */
fun sharedImageMetadata(context:Context,account:String,batch:String?=null):String {
 val input=JSONObject().put("title","分享图片").put("captured_at",Instant.now().toString()).put("time_zone",ZoneId.systemDefault().id)
 if(batch!=null)input.put("batch_id","share_"+batch.take(48).replace(Regex("[^a-z0-9_]"),"_"))
 return JSONObject().put("capability","life.capture_screenshot").put("input",OrderCaptureSettings.apply(context,account,input)).toString()
}
