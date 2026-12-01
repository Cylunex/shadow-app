package com.shadow.life

import android.content.Context
import androidx.work.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.time.LocalDate
import java.util.concurrent.TimeUnit

class ActivityCaptureWorker(context:Context,parameters:WorkerParameters):CoroutineWorker(context,parameters){
 override suspend fun doWork():Result=withContext(Dispatchers.IO){
   val account=inputData.getString("account")?:return@withContext Result.failure()
   val app=applicationContext as ShadowApp
   val owner=app.activeCaptureSession()?.takeIf { it.accountId==account } ?: return@withContext Result.success()
   if(!ActivityCaptureScheduler.enabled(applicationContext,account))return@withContext Result.success()
   try{
     for(date in listOf(LocalDate.now().minusDays(1),LocalDate.now())){
       if(!ActivityCaptureScheduler.enabled(applicationContext,account)||!app.activeCaptureSession().sameCaptureOwner(owner))return@withContext Result.success()
       for(batch in readUsage(applicationContext,date).chunked(100)){
         if(!ActivityCaptureScheduler.enabled(applicationContext,account))return@withContext Result.success()
         app.enqueueActivities(applicationContext,JSONArray(batch),account,expectedOwner=owner)
       }
     }
     Result.success()
   }catch(e:CancellationException){throw e}catch(e:IllegalStateException){Result.success()}catch(e:Exception){Result.retry()}
 }
}
object ActivityCaptureScheduler {
 private fun key(account:String)="activity_capture_$account"
 fun enabled(context:Context,account:String):Boolean{
   val prefs=context.getSharedPreferences("activity_capture",Context.MODE_PRIVATE)
   val owner=(context.applicationContext as ShadowApp).activeCaptureSession()?:return false
   if(owner.accountId!=account || !prefs.getBoolean(key(account),false))return false
   val bound=prefs.getString("${key(account)}:subject",null)
   return bound==null || bound==owner.subjectId && prefs.getString("${key(account)}:server",null)==owner.apiBase
 }
 fun setEnabled(context:Context,account:String,enabled:Boolean){
   val owner=(context.applicationContext as ShadowApp).activeCaptureSession()
   if(enabled && owner?.accountId!=account)return
   context.getSharedPreferences("activity_capture",Context.MODE_PRIVATE).edit().putBoolean(key(account),enabled)
     .putString("${key(account)}:subject",owner?.subjectId).putString("${key(account)}:server",owner?.apiBase).apply()
   val manager=WorkManager.getInstance(context)
   if(!enabled){manager.cancelUniqueWork(key(account));return}
   manager.enqueueUniquePeriodicWork(key(account),ExistingPeriodicWorkPolicy.KEEP,PeriodicWorkRequestBuilder<ActivityCaptureWorker>(15,TimeUnit.MINUTES).setInputData(workDataOf("account" to account)).build())
 }
}
