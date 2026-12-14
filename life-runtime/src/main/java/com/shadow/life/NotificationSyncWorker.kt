package com.shadow.life

import android.net.Uri
import java.time.Instant
import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.room.withTransaction
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.UUID

object NotificationSyncScheduler{
  fun reminderTag(accountId:String, id:String) = "shadow-life:" + digest("$accountId:$id").take(32)
  fun onceName(accountId:String)="shadow-notifications-once-$accountId"
  fun periodicName(accountId:String)="shadow-notifications-periodic-$accountId"
  fun authorized(context:Context):Boolean {
    val manager=context.getSystemService(NotificationManager::class.java)
    return manager.areNotificationsEnabled() &&
      manager.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE &&
      (Build.VERSION.SDK_INT<33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED)
  }

  internal suspend fun reconcile(app:ShadowApp, owner:ProductSession) {
    if(!app.sessions.isCurrent(owner.generation, owner.accountId)) return
    val enabled=authorized(app)
    val input=JSONObject().put("installation_id", app.sessions.installationId()).put("platform","android")
      .put("authorization_state", if(enabled) "enabled" else "denied")
    val capability="notifications.register_device"
    val changed=app.database.withTransaction {
      val latest=app.database.query(
        "SELECT commandId FROM pending_commands WHERE accountId=? AND subjectId=? AND capability=? ORDER BY createdAt DESC, rowid DESC LIMIT 1",
        arrayOf(owner.accountId,owner.subjectId,capability)
      ).use { if(it.moveToFirst()) it.getString(0) else null }?.let { app.database.commands().command(it) }
      if(latest!=null && JSONObject(app.queue.commandBody(latest)).getJSONObject("input").let {
          it.optString("authorization_state")==input.getString("authorization_state") && it.optString("installation_id")==input.getString("installation_id")
        }) {
        if(latest.state !in setOf("failed","blocked")) return@withTransaction false
        app.database.commands().setCommandState(latest.commandId,"unknown")
        return@withTransaction true
      }
      val id="cmd_notice_device_"+UUID.randomUUID().toString().replace("-","")
      val payload=JSONObject().put("protocol","shadow.command").put("command_id",id).put("capability",capability).put("input",input)
      app.queue.enqueueCommand(owner,id,capability,payload.toString())
      true
    }
    if(!app.sessions.isCurrent(owner.generation, owner.accountId)) return
    if(changed) SyncScheduler.schedule(app,owner.accountId)
    if(enabled) schedule(app,owner.accountId) else cancel(app,owner.accountId)
  }

  fun schedule(context:Context,accountId:String){
    val constraints=Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    val data=workDataOf("account_id" to accountId)
    WorkManager.getInstance(context).enqueueUniquePeriodicWork(periodicName(accountId),ExistingPeriodicWorkPolicy.KEEP,PeriodicWorkRequestBuilder<NotificationSyncWorker>(15,TimeUnit.MINUTES).setInputData(data).setConstraints(constraints).build())
  }
  fun cancel(context:Context,accountId:String) {
    WorkManager.getInstance(context).cancelUniqueWork(onceName(accountId))
    WorkManager.getInstance(context).cancelUniqueWork(periodicName(accountId))
    val manager = context.getSystemService(NotificationManager::class.java)
    val owner = digest(accountId)
    manager.activeNotifications.filter {
      it.notification.channelId == CHANNEL_ID && it.notification.extras.getString(OWNER_KEY) == owner
    }.forEach { manager.cancel(it.tag, it.id) }
  }
}

class NotificationSyncWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params){
  override suspend fun doWork():Result=withContext(Dispatchers.IO){
    val accountId=inputData.getString("account_id")?:return@withContext Result.failure()
    val app=applicationContext as ShadowApp
    val active=app.sessions.active()?.takeIf{it.accountId==accountId}?:return@withContext Result.success()
    val fresh=when(val value=app.sessions.fresh(accountId,applicationContext)){is SessionRefresh.Ready->value.value;SessionRefresh.Retryable->return@withContext Result.retry();SessionRefresh.ReauthRequired->return@withContext Result.failure()}
    if(!NotificationSyncScheduler.authorized(applicationContext)) return@withContext Result.success()
    val manager=applicationContext.getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(NotificationChannel(CHANNEL_ID,"生活提醒",NotificationManager.IMPORTANCE_DEFAULT).apply{description="周期、健康、物品和资料处理提醒";setShowBadge(true)})
    val installationId=app.sessions.installationId()
    var cursor: String? = null
    val seen = mutableSetOf<String>()
    val dao = app.database.commands()
    var needsSync = false
    try {
      do {
        if(!app.sessions.isCurrent(active.generation,accountId)) return@withContext Result.success()
        val response = try { get(fresh, cursor) }
        catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { return@withContext Result.retry() }
        if(response.optJSONObject("preferences")?.optBoolean("enabled",true)==false) return@withContext Result.success()
        val items=response.optJSONArray("items").objects()
        for(item in items) {
          val delivery = notificationDeliveryAttempt(item, installationId) ?: continue
          val id=item.getString("id")
          val commandId = notificationDeliveryCommandId(item, installationId)
          val snoozedUntil = notificationSnoozedUntil(item)
          val queued = dao.command(commandId) ?: if (delivery == 1 && snoozedUntil != null) {
            // Older builds used the first-delivery key before a snoozed notice had a server receipt.
            dao.command(firstNotificationDeliveryId(id, installationId))?.takeIf { it.createdAt >= snoozedUntil.toEpochMilli() }
          } else null
          if (queued != null) {
            needsSync = needsSync || queued.state in setOf("pending", "uploading", "unknown")
            continue
          }
          val intent=lifeWorkspaceIntent(applicationContext, "com.shadow.life.INBOX_ACTIVITY").putExtra(OPEN_INBOX_EXTRA,true).putExtra("com.shadow.life.NOTIFICATION_ACCOUNT", accountId).putExtra("com.shadow.life.NOTIFICATION_SUBJECT", fresh.session.subjectId).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
          item.optJSONObject("target")?.let { intent.putExtra(NOTICE_TARGET, it.toString()) }
          val tag = NotificationSyncScheduler.reminderTag(accountId, id)
          intent.data = Uri.Builder().scheme("shadow-life-reminder").authority(applicationContext.packageName).appendPath(tag).build()
          val pending=PendingIntent.getActivity(applicationContext,0,intent,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
          if(!app.sessions.isCurrent(active.generation,accountId)) return@withContext Result.success()
          if(!NotificationSyncScheduler.authorized(applicationContext)) return@withContext Result.success()
          val visible = manager.activeNotifications.firstOrNull { it.tag == tag }
          if (visible?.notification?.extras?.getString(DELIVERY_KEY) != commandId) {
            if (visible != null) manager.cancel(tag, 0)
            manager.notify(tag, 0, Notification.Builder(applicationContext,CHANNEL_ID)
              .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("Shadow Life")
              .setContentText(ReminderPreview.read(applicationContext, active).text(item))
              .setPublicVersion(Notification.Builder(applicationContext, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("Shadow Life")
                .setContentText(ReminderPreview.Hidden.text(item)).build())
              .setContentIntent(pending).setAutoCancel(true)
              .setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_REMINDER).setVisibility(Notification.VISIBILITY_PRIVATE)
              .addExtras(Bundle().apply { putString(DELIVERY_KEY, commandId); putString(OWNER_KEY, digest(accountId)) }).build())
          }
          val input=JSONObject().put("notification_id",id).put("installation_id",installationId).put("state","delivered").put("attempt",delivery)
          val body=JSONObject().put("protocol","shadow.command").put("capability","notifications.set_delivery_state").put("command_id",commandId).put("input",input).toString()
          app.queue.enqueueCommand(fresh.session,commandId,"notifications.set_delivery_state",body)
          needsSync = true
        }
        // The service orders by the effective due time. All later pages can wait for the next poll.
        if(items.any { it.optString("delivery_state") in setOf("scheduled","snoozed") }) break
        cursor=if(response.isNull("next_cursor")) null else response.optString("next_cursor").takeIf { it.isNotBlank() && seen.add(it) }
      } while(cursor!=null)
    } finally {
      if (needsSync && app.sessions.isCurrent(active.generation, accountId)) SyncScheduler.schedule(applicationContext, accountId)
    }
    Result.success()
  }

  private fun get(fresh:FreshSession,cursor:String?):JSONObject{
    val connection=URL("${fresh.session.apiBase}/api/notifications?limit=100"+(cursor?.let{"&cursor="+Uri.encode(it)}?:"")).openConnection() as HttpURLConnection
    try{connection.instanceFollowRedirects=false;connection.requestMethod="GET";connection.connectTimeout=10_000;connection.readTimeout=20_000;connection.setRequestProperty("Authorization","Bearer ${fresh.accessToken}");connection.setRequestProperty("Accept","application/json");if(connection.responseCode !in 200..299)error("notification query failed");return JSONObject(connection.inputStream.bufferedReader().use{it.readText()})}finally{connection.disconnect()}
  }
}

internal fun notificationDeliveryAttempt(item: JSONObject, installation: String): Int? {
  if(item.optString("delivery_state") != "ready" || item.optString("read_state") == "read") return null
  val previous = item.optJSONArray("deliveries").objects().firstOrNull { it.optString("installation_id") == installation }
  if(previous == null || previous.optString("state") !in setOf("scheduled","delivered")) return 1
  val until = notificationSnoozedUntil(item) ?: return null
  val delivered = runCatching { Instant.parse(previous.getString("updated_at")) }.getOrNull() ?: return null
  return if(delivered < until) previous.optInt("attempt",1) + 1 else null
}

internal fun notificationDeliveryCommandId(item: JSONObject, installation: String): String {
  val id = item.getString("id")
  if (notificationSnoozedUntil(item) == null) return firstNotificationDeliveryId(id, installation)
  return "cmd_android_delivery_${digest("$id:$installation:${item.getString("snoozed_until")}").take(48)}"
}

private fun firstNotificationDeliveryId(id: String, installation: String) =
  "cmd_android_delivery_${digest("$id:$installation").take(48)}"

private fun notificationSnoozedUntil(item: JSONObject) =
  if (item.optString("state") == "snoozed") runCatching { Instant.parse(item.getString("snoozed_until")) }.getOrNull() else null

private fun JSONArray?.objects():List<JSONObject>{if(this==null)return emptyList();return (0 until length()).mapNotNull{optJSONObject(it)}}
private fun digest(value:String)=MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString(""){"%02x".format(it)}
const val NOTICE_TARGET="com.shadow.life.NOTIFICATION_TARGET"
internal const val OPEN_INBOX_EXTRA="com.shadow.life.OPEN_INBOX"
private const val OWNER_KEY = "shadow.life.reminder.owner"
private const val CHANNEL_ID="shadow_life_reminders"
private const val DELIVERY_KEY="com.shadow.life.DELIVERY_ID"
