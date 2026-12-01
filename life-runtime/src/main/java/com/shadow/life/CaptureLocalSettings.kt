package com.shadow.life

import android.content.Context

internal object CaptureLocalSettings {
 private fun preferences(context:Context)=context.getSharedPreferences("activity_capture",Context.MODE_PRIVATE)
 fun sync(context:Context,account:String)=preferences(context).getBoolean("capture_sync_$account",true)
 fun canSync(context:Context,app:ShadowApp,account:String)=sync(context,account)&&app.sessions.active()?.accountId==account
 fun setSync(context:Context,account:String,enabled:Boolean){preferences(context).edit().putBoolean("capture_sync_$account",enabled).apply();SyncScheduler.schedule(context,account)}
 val commands=setOf("life.ingest_activity","life.capture_screenshot","life.register_recording","life.restore_activities","life.restore_recording","life.restore_screenshot")
}

/** App-specific permissions for the active business subject, shared by settings and the Android service. */
object CaptureAppPermissions {
 fun sync(context:Context,owner:ProductSession):Boolean{
  check((context.applicationContext as ShadowApp).activeCaptureSession().sameCaptureOwner(owner))
  return CaptureLocalSettings.sync(context,owner.accountId)
 }
 fun sync(context:Context,owner:ProductSession,enabled:Boolean){
  check((context.applicationContext as ShadowApp).activeCaptureSession().sameCaptureOwner(owner))
  CaptureLocalSettings.setSync(context,owner.accountId,enabled)
 }
 fun usage(context:Context,owner:ProductSession,date:java.time.LocalDate):List<org.json.JSONObject>{
  val app=context.applicationContext as ShadowApp;check(app.activeCaptureSession().sameCaptureOwner(owner))
  return readUsage(context,date).also{check(app.activeCaptureSession().sameCaptureOwner(owner))}
 }
 fun imageSettings(context:Context,owner:ProductSession):Pair<String,String>{
  check((context.applicationContext as ShadowApp).activeCaptureSession().sameCaptureOwner(owner))
  return OrderCaptureSettings.mode(context,owner.accountId) to OrderCaptureSettings.model(context,owner.accountId)
 }
 fun imageSettings(context:Context,owner:ProductSession,mode:String,model:String){
  check((context.applicationContext as ShadowApp).activeCaptureSession().sameCaptureOwner(owner))
  require(mode in setOf("losna","llm","save")&&model.matches(Regex("[a-z][a-z0-9_-]{0,39}")))
  val scope=org.json.JSONArray(listOf(owner.accountId,owner.subjectId,owner.apiBase)).toString()
  check(context.getSharedPreferences("activity_capture",0).edit().putString("image_settings_scope:${owner.accountId}",scope)
   .putString(OrderCaptureSettings.modeKey(owner.accountId),mode).putString(OrderCaptureSettings.modelKey(owner.accountId),model).commit())
 }
 val shakePackages:Set<String> get()=billPlatforms.keys+takeoutPackages.keys
 private fun key(owner:ProductSession,pkg:String)="capture_app:${owner.accountId}:$pkg"
 private fun read(context:Context,owner:ProductSession,pkg:String,action:String):Boolean{
  val prefs=context.getSharedPreferences("activity_capture",Context.MODE_PRIVATE)
  if(!(context.applicationContext as ShadowApp).activeCaptureSession().sameCaptureOwner(owner))return false
  val scoped=prefs.getString(key(owner,pkg),null)
  if(scoped!=null)return runCatching{val v=org.json.JSONObject(scoped)
   v.getString("subject")==owner.subjectId && v.getString("server")==owner.apiBase && v.getBoolean(action)
  }.getOrDefault(false)
  return if(action=="shake")prefs.getBoolean(shakeKey(owner.accountId,pkg),false)
   else prefs.getStringSet("screen_packages_${owner.accountId}",emptySet()).orEmpty().contains(pkg)
 }
 fun shake(context:Context,owner:ProductSession,pkg:String)=pkg in shakePackages && read(context,owner,pkg,"shake")
 fun screen(context:Context,owner:ProductSession,pkg:String)=read(context,owner,pkg,"screen")
 fun save(context:Context,owner:ProductSession,pkg:String,shake:Boolean,screen:Boolean){
  check((context.applicationContext as ShadowApp).activeCaptureSession().sameCaptureOwner(owner))
  require(pkg.isNotBlank() && (!shake||pkg in shakePackages))
  val setting=org.json.JSONObject().put("subject",owner.subjectId).put("server",owner.apiBase).put("shake",shake).put("screen",screen)
  check(context.getSharedPreferences("activity_capture",Context.MODE_PRIVATE).edit().putString(key(owner,pkg),setting.toString()).commit())
 }
}
