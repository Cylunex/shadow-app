package com.shadow.life

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OutOfQuotaPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

private val uploadMutex = Mutex()

object SyncScheduler {
  fun workName(accountId:String)="shadow-sync-$accountId"
  private fun request(accountId:String,expedited:Boolean)=OneTimeWorkRequestBuilder<SyncWorker>()
      .setInputData(workDataOf("account_id" to accountId))
      .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
      .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,10,TimeUnit.SECONDS)
      .apply { if (expedited && android.os.Build.VERSION.SDK_INT>=31) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST) }
      .build()

  fun schedule(context:Context,accountId:String,ensureNext:Boolean=true,expedited:Boolean=false){
    WorkManager.getInstance(context).enqueueUniqueWork(workName(accountId),if(ensureNext)ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP,request(accountId,expedited))
  }

  suspend fun retryNow(context:Context,accountId:String){
    val manager=WorkManager.getInstance(context)
    val next=request(accountId,expedited=true)
    // A tap can bypass backoff, but let an active upload finish before starting its successor.
    if(!uploadMutex.tryLock()){
      manager.enqueueUniqueWork(workName(accountId),ExistingWorkPolicy.APPEND_OR_REPLACE,next).await()
      return
    }
    try{
      withContext(NonCancellable) {
        manager.enqueueUniqueWork(workName(accountId),ExistingWorkPolicy.REPLACE,next).await()
      }
    }finally{
      uploadMutex.unlock()
    }
  }
}

class SyncWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params){
  override suspend fun doWork():Result=withContext(Dispatchers.IO){
    // A canceled worker may still be returning from a blocking HTTP call.
    uploadMutex.withLock { sync() }
  }

  private suspend fun sync():Result {
    val accountId=inputData.getString("account_id")?:return Result.failure()
    val app=applicationContext as ShadowApp
    // Persist a rotated refresh token even if WorkManager stops this worker mid-refresh.
    val fresh=when(val refresh=withContext(NonCancellable){app.sessions.fresh(accountId,applicationContext)}){
      is SessionRefresh.Ready->refresh.value
      SessionRefresh.Retryable->{Log.w(TAG,"sync waiting for session refresh");return Result.retry()}
      SessionRefresh.ReauthRequired->return Result.failure(workDataOf("reason" to "reauth_required"))
    }
    val session=fresh.session
    val accessToken=fresh.accessToken
    val dao=app.database.commands()
    dao.pruneCommittedCaptures(accountId,session.subjectId,System.currentTimeMillis()-7L*86_400_000)
    var committedCommands=0
    Log.i(TAG,"sync started")

    // Bound receipt traffic before sending any more requests during gateway throttling.
    val reconciliation = reconcileReceipts(app, session, accessToken)
    if (reconciliation.stop != null) return reconciliation.stop
    var needsRetry = reconciliation.needsRetry

    val attachments = dao.readyAttachments(accountId, session.subjectId,
      CaptureLocalSettings.canSync(applicationContext, app, accountId), MAX_ATTACHMENTS_PER_RUN)
    for (attachment in attachments) {
      val capture = attachment.captureMetadata.isNotBlank()
      if (capture && !CaptureLocalSettings.canSync(applicationContext, app, accountId)) continue
      val file = File(attachment.localPath)
      if (!file.isFile) {
        dao.markAttachment(attachment.id, "failed", "file_missing")
        continue
      }
      suspend fun deferAttachment(reason: String) {
        if (attachment.attempts + 1 >= MAX_ATTACHMENT_ATTEMPTS) {
          dao.markAttachment(attachment.id, "failed", reason)
        } else {
          dao.markAttachment(attachment.id, "unknown")
          needsRetry = true
        }
      }
      dao.markAttachmentAttempt(attachment.id, "uploading")
      var connection: HttpURLConnection? = null
      val completed = try {
        val activeConnection = (URL("${session.apiBase}/api/assets").openConnection() as HttpURLConnection).apply {
          instanceFollowRedirects = false
          requestMethod = "POST"
          connectTimeout = 15_000
          readTimeout = 30_000
          setRequestProperty("Authorization", "Bearer $accessToken")
          setRequestProperty("Content-Type", attachment.mediaType)
          setRequestProperty("X-Request-Id", requestId(attachment.commandId, attachment.attempts, "asset"))
          doOutput = true
          setChunkedStreamingMode(64 * 1024)
        }
        connection = activeConnection
        val content = file.inputStream().use { input ->
          activeConnection.outputStream.use { output ->
            val upload = AttachmentUpload(output) {
              if (capture && !CaptureLocalSettings.canSync(applicationContext, app, accountId)) throw CaptureSyncPaused()
            }
            app.queue.copyAttachment(attachment, input, upload)
            upload.finish()
          }
        }
        val code = activeConnection.responseCode
        if (code == 401) {
          dao.markAttachment(attachment.id, "unknown")
          app.sessions.revoke(accountId)
          return Result.failure(workDataOf("reason" to "reauth_required"))
        }
        if (code != 200 && code != 201) {
          if (gatewayBackoff(code)) {
            dao.markAttachment(attachment.id, "unknown")
            return Result.retry()
          }
          if (code >= 500) deferAttachment(queueHttpIssue(code))
          else dao.markAttachment(attachment.id,
            if (code in listOf(403, 409, 413, 422)) "blocked" else "failed", queueHttpIssue(code))
          continue
        }
        val uploadedText = activeConnection.inputStream.bufferedReader().use { it.readText() }
        val assetVersionId = content.verifiedVersion(uploadedText, attachment.mediaType)
        if (assetVersionId == null) {
          deferAttachment("unverified")
          continue
        }
        app.queue.completeAttachment(session, attachment, assetVersionId) ?: continue
      } catch (_: CaptureSyncPaused) {
        dao.markAttachment(attachment.id, "pending")
        continue
      } catch (error: CancellationException) {
        // An interrupted upload is already eligible for recovery. Never undo a committed transaction.
        throw error
      } catch (_: QueueKeyUnavailableException) {
        dao.markAttachment(attachment.id, "blocked", "key_unavailable")
        continue
      } catch (_: Exception) {
        deferAttachment("transport")
        continue
      } finally {
        connection?.disconnect()
      }
      try {
        app.queue.removeCompletedAttachment(completed)
      } catch (error: CancellationException) {
        throw error
      } catch (_: Exception) {
        Log.w(TAG, "Attachment cleanup deferred")
      }
    }

    val pendingCommands=dao.readyCommands(accountId,session.subjectId,CaptureLocalSettings.canSync(applicationContext,app,accountId),
      MAX_COMMANDS_PER_RUN,includeHealthConnect=HealthConnectSync.selected(app,accountId))
    val handledByBatch=mutableSetOf<String>()
    val batchCandidates=mutableListOf<Pair<PendingCommand,String>>()
    for(command in pendingCommands.filter{it.capability=="health.ingest_raw"}){
      try{batchCandidates+=command to JSONObject(app.queue.commandBody(command)).toString()}
      catch(_:QueueKeyUnavailableException){dao.setCommandState(command.commandId,"blocked","key_unavailable");handledByBatch+=command.commandId}
      catch(_:JSONException){dao.setCommandState(command.commandId,"blocked","validation");handledByBatch+=command.commandId}
    }
    for(batch in healthCommandBatches(batchCandidates)){
      val outcome=uploadHealthBatch(app,session,accessToken,batch)
      if(outcome.reauthRequired)return Result.failure(workDataOf("reason" to "reauth_required"))
      if(outcome.pauseUploads)return Result.retry()
      if(outcome.fallbackToSingles)break
      handledByBatch+=batch.map{it.first.commandId}
      needsRetry=needsRetry||outcome.needsRetry
      committedCommands+=outcome.committed
    }

    for(command in pendingCommands.filterNot{it.commandId in handledByBatch}){
      if(command.capability in CaptureLocalSettings.commands&&!CaptureLocalSettings.canSync(applicationContext,app,accountId))continue
      val healthConnectCommand=command.capability in setOf("health.ingest_batch","health.set_source_state")
      if(healthConnectCommand&&!HealthConnectSync.selected(app,accountId))continue
      val body=try{app.queue.commandBody(command)}catch(_:QueueKeyUnavailableException){dao.setCommandState(command.commandId,"blocked","key_unavailable");continue}
      dao.mark(command.commandId,"uploading")
      var connection:HttpURLConnection?=null
      try{
        val activeConnection=(URL("${session.apiBase}/api/commands/${command.capability}").openConnection() as HttpURLConnection).apply{
          requestMethod="POST";connectTimeout=15_000;readTimeout=30_000
          setRequestProperty("Authorization","Bearer $accessToken");setRequestProperty("Content-Type","application/json")
          setRequestProperty("X-Request-Id",requestId(command.commandId,command.attempts,"command"))
          doOutput=true
        }
        connection=activeConnection
        activeConnection.outputStream.use{
          if(command.capability in CaptureLocalSettings.commands&&!CaptureLocalSettings.canSync(applicationContext,app,accountId))throw CaptureSyncPaused()
          if(healthConnectCommand&&!HealthConnectSync.selected(app,accountId))throw HealthSourceChanged()
          it.write(body.toByteArray(StandardCharsets.UTF_8))
        }
        val code=activeConnection.responseCode
        if(code==401){dao.setCommandState(command.commandId,"unknown");app.sessions.revoke(accountId);return Result.failure(workDataOf("reason" to "reauth_required"))}
        if(code in listOf(200,201)){
          val receiptText=activeConnection.inputStream.bufferedReader().use{it.readText()}
          if (validReceipt(receiptText, command)) {
            commitVerified(app, session, command, receiptText,body)
            committedCommands++
            continue
          }
          dao.setCommandState(command.commandId, "unknown")
          needsRetry = true
          continue
        }
        val errorBody=activeConnection.errorStream?.bufferedReader()?.use{it.readText()}.orEmpty()
        if(code==503&&retryableNotApplied(errorBody)){
          dao.setCommandState(command.commandId, "pending")
          showWriteFence(app, command)
          return Result.retry()
        }
        if (gatewayBackoff(code)) {
          // A proxy error cannot establish whether the command took effect.
          dao.setCommandState(command.commandId, "unknown")
          return Result.retry()
        }
        if (code >= 500) {
          dao.setCommandState(command.commandId, "unknown")
          needsRetry = true
          continue
        }
        val terminal=if(isDeterministicCommandFailure(code))"blocked" else "failed"
        recordRejection(app,command,terminal,code,errorBody)
      }catch(_:CaptureSyncPaused){dao.setCommandState(command.commandId,"pending")
      }catch(_:HealthSourceChanged){dao.setCommandState(command.commandId,"pending")
      }catch(error:CancellationException){throw error
      }catch(_:QueueKeyUnavailableException){dao.setCommandState(command.commandId,"blocked","key_unavailable")
      }catch(_:Exception){
        if (dao.deferUploads(accountId, session.subjectId, listOf(command.commandId)) > 0) needsRetry = true
      }finally{connection?.disconnect()}
    }
    // Also recovers a process death after the atomic receipt commit but before the wake-up.
    val healthConnectSelected=HealthConnectSync.selected(app,accountId)
    if(healthConnectSelected&&dao.healthRound(accountId,session.subjectId)?.progress?.ready==true)HealthConnectScheduler.resume(applicationContext,accountId)
    val includeCaptures=CaptureLocalSettings.canSync(applicationContext,app,accountId)
    val remaining=dao.readyCommands(accountId,session.subjectId,includeCaptures,1,includeHealthConnect=healthConnectSelected).size+
      dao.readyAttachments(accountId,session.subjectId,includeCaptures,1).size
    val awaitingReceipt=dao.commandsAwaitingReceipt(accountId,session.subjectId,includeCaptures,1).isNotEmpty()
    if(!needsRetry&&(remaining>0||awaitingReceipt))SyncScheduler.schedule(applicationContext,accountId,ensureNext=true)
    Log.i(TAG,"sync finished committed=$committedCommands retry=$needsRetry remaining=$remaining")
    return if(needsRetry)Result.retry()else Result.success()
  }

  private data class Reconciliation(val needsRetry: Boolean = false, val stop: Result? = null)

  private suspend fun reconcileReceipts(app: ShadowApp, session: ProductSession, accessToken: String): Reconciliation {
    val dao = app.database.commands()
    val includeCaptures = CaptureLocalSettings.canSync(applicationContext, app, session.accountId)
    val commands = dao.commandsAwaitingReceipt(session.accountId, session.subjectId, includeCaptures, MAX_COMMANDS_PER_RUN)
    var checked = 0
    var recovered = 0
    var missing = 0
    var deferred = 0
    try {
      for (group in commands.chunked(MAX_CONCURRENT_RECEIPT_LOOKUPS)) {
        val results = coroutineScope { group.map { command -> async { lookupReceipt(session, accessToken, command) } }.awaitAll() }
        for ((command, result) in group.zip(results)) {
          checked++
          when (result) {
            is ReceiptLookup.Verified -> { commitVerified(app, session, command, result.verifiedBody); recovered++ }
            ReceiptLookup.Missing -> {
              if (command.attempts >= MAX_COMMAND_ATTEMPTS) dao.setCommandState(command.commandId, "failed", "unverified")
              else dao.setCommandState(command.commandId, "pending")
              missing++
            }
            ReceiptLookup.ReauthRequired -> {
              app.sessions.revoke(session.accountId)
              return Reconciliation(stop = Result.failure(workDataOf("reason" to "reauth_required")))
            }
            ReceiptLookup.Deferred, ReceiptLookup.Backoff -> deferred++
          }
        }
        if (ReceiptLookup.Backoff in results) return Reconciliation(stop = Result.retry())
        // Unrelated new uploads can still progress if receipt reads are temporarily unavailable.
        if (deferred > 0) break
      }
      return Reconciliation(needsRetry = deferred > 0)
    } finally {
      if (checked > 0) Log.i(TAG, "receipt reconciliation checked=$checked recovered=$recovered missing=$missing deferred=$deferred")
    }
  }

  private suspend fun commitVerified(app: ShadowApp, session: ProductSession, command: PendingCommand, receipt: String, body:String?=null) {
    val healthBody=if(command.commandId.startsWith("cmd_samsung_") ||
        (command.commandId.startsWith("cmd_hc_") && command.capability=="health.ingest_batch"))
        body ?: runCatching { app.queue.commandBody(command) }.getOrNull() else null
    try { app.queue.commit(command, receipt) }
    catch (_: QueueKeyUnavailableException) { app.database.commands().commitWithHealthRound(command, "") }
    if (command.capability.endsWith("_meal") || command.capability == "life.set_takeout_reminder")
      app.takeoutReminders.invalidateDinner()
    if(healthBody!=null)runCatching { app.captureDiagnostics.receipt(session,healthBody) }
    if (command.capability == "life.ingest_activity" && command.commandId.startsWith(USAGE_COMMAND_PREFIX)) {
      usagePreferences(app).edit().putLong(usageReceiptKey(session), System.currentTimeMillis()).apply()
    }
    if (command.capability=="life.capture_screenshot" && command.commandId.startsWith("cmd_order_")) Log.i(TAG,"Order part receipt verified; command=${command.commandId}")
    when {
      command.commandId.startsWith("cmd_scale_") -> app.deviceSync.updateScale(command.accountId,"committed","称重数据已同步到 Life")
      command.commandId.startsWith("cmd_samsung_") -> app.deviceSync.recordSamsungUpload(command.accountId)
      command.commandId.startsWith("cmd_hc_") && command.capability == "health.ingest_batch" ->
        app.deviceSync.recordHealthConnectUpload(command.accountId, command.subjectId)
    }
  }

  private suspend fun uploadHealthBatch(app:ShadowApp,session:ProductSession,accessToken:String,batch:List<Pair<PendingCommand,String>>):BatchUploadOutcome{
    val dao=app.database.commands()
    batch.forEach{(command,_)->dao.mark(command.commandId,"uploading")}
    val payload=healthBatchPayload(batch)
    var connection:HttpURLConnection?=null
    try{
      val activeConnection=(URL("${session.apiBase}/api/commands/batch").openConnection() as HttpURLConnection).apply{
        requestMethod="POST";connectTimeout=15_000;readTimeout=60_000
        setRequestProperty("Authorization","Bearer $accessToken");setRequestProperty("Content-Type","application/json")
        setRequestProperty("X-Request-Id","android-batch-${batch.first().first.commandId.takeLast(12)}-${batch.size}")
        doOutput=true
      }
      connection=activeConnection
      activeConnection.outputStream.use{it.write(payload.toByteArray(StandardCharsets.UTF_8))}
      val code=activeConnection.responseCode
      if(code==401){batch.forEach{dao.setCommandState(it.first.commandId,"unknown")};app.sessions.revoke(session.accountId);return BatchUploadOutcome(reauthRequired=true)}
      if(code==404){
        // The endpoint does not exist. Only the single-command fallback is an upload attempt.
        dao.restoreUnsupportedBatch(session.accountId,session.subjectId,batch.map { it.first.commandId })
        return BatchUploadOutcome(fallbackToSingles=true)
      }
      if(code!=200){
        val errorBody=activeConnection.errorStream?.bufferedReader()?.use{it.readText()}.orEmpty()
        if(code==503&&retryableNotApplied(errorBody)){batch.forEach{dao.setCommandState(it.first.commandId,"pending")};return BatchUploadOutcome(pauseUploads=true)}
        if(isDeterministicCommandFailure(code)){batch.forEach{(command,_)->recordRejection(app,command,"blocked",code,errorBody)};return BatchUploadOutcome()}
        return deferBatchReceipts(app, batch, pauseUploads = gatewayBackoff(code))
      }
      val response=JSONObject(activeConnection.inputStream.bufferedReader().use{it.readText()})
      if(response.optString("protocol")!="shadow.command-batch-result")return deferBatchReceipts(app, batch)
      val byId = uniqueBatchItems(response)
      var committed=0;var retry=false
      for((command,commandBody) in batch){
        val item=byId[command.commandId]
        if(item==null){
          dao.setCommandState(command.commandId, "unknown")
          retry = true
          continue
        }
        val itemCode=item.optInt("http_status",500)
        val result=item.optJSONObject("result")?.toString()
        val errorBody=item.optJSONObject("error")?.toString().orEmpty()
        when{
          itemCode in listOf(200,201)&&result!=null&&validReceipt(result,command)->{commitVerified(app,session,command,result,commandBody);committed++}
          itemCode==503&&retryableNotApplied(errorBody)->{dao.setCommandState(command.commandId,"pending");showWriteFence(app,command);retry=true}
          isDeterministicCommandFailure(itemCode)->recordRejection(app,command,"blocked",itemCode,errorBody)
          itemCode in listOf(200,201)||itemCode==429||itemCode>=500->{
            dao.setCommandState(command.commandId, "unknown")
            retry = true
          }
          else->recordRejection(app,command,"failed",itemCode,errorBody)
        }
      }
      Log.i(TAG,"batch upload commands=${batch.size} committed=$committed retry=$retry")
      return BatchUploadOutcome(committed=committed,needsRetry=retry)
    }catch(error:CancellationException){throw error
    }catch(error:Exception){Log.w(TAG,"batch upload outcome unknown commands=${batch.size} type=${error.javaClass.simpleName}");return deferBatchReceipts(app, batch)
    }finally{connection?.disconnect()}
  }

  private suspend fun deferBatchReceipts(
    app: ShadowApp, batch: List<Pair<PendingCommand, String>>, pauseUploads: Boolean = false
  ): BatchUploadOutcome {
    val owner = batch.first().first
    val unresolved = app.database.commands().deferUploads(owner.accountId, owner.subjectId, batch.map { it.first.commandId })
    return BatchUploadOutcome(needsRetry = unresolved > 0, pauseUploads = pauseUploads)
  }

  private fun lookupReceipt(session:ProductSession,accessToken:String,command:PendingCommand):ReceiptLookup{
    var connection:HttpURLConnection?=null
    return try{
      val encoded=URLEncoder.encode(command.commandId,StandardCharsets.UTF_8.toString())
      val active=(URL("${session.apiBase}/api/operations/by-command/$encoded").openConnection() as HttpURLConnection).apply {
        requestMethod="GET";connectTimeout=15_000;readTimeout=20_000
        setRequestProperty("Authorization","Bearer $accessToken")
        setRequestProperty("X-Request-Id",requestId(command.commandId,command.attempts,"receipt"))
      }
      connection=active
      val status=active.responseCode
      val stream=if(status==200)active.inputStream else active.errorStream
      val result=classifyReceiptLookup(status,stream?.bufferedReader()?.use{it.readText()}.orEmpty(),command)
      if(result==ReceiptLookup.Deferred)Log.w(TAG,"receipt lookup deferred status=$status capability=${command.capability}")
      result
    }catch(error:CancellationException){
      throw error
    }catch(error:Exception){
      Log.w(TAG,"receipt lookup transport failure capability=${command.capability} type=${error.javaClass.simpleName}")
      ReceiptLookup.Deferred
    }finally{connection?.disconnect()}
  }

  private fun retryableNotApplied(text:String)=runCatching{JSONObject(text).optString("code")=="retryable_not_applied"}.getOrDefault(false)
  private fun requestId(commandId:String,attempts:Int,phase:String)="android-$phase-${commandId.takeLast(16)}-${attempts.coerceAtLeast(0)}"
  private fun showWriteFence(app:ShadowApp,command:PendingCommand){when{command.commandId.startsWith("cmd_scale_")->app.deviceSync.updateScale(command.accountId,"error","Life 健康写入正在迁移保护中，读数已安全保留")}}
  private suspend fun recordRejection(app:ShadowApp,command:PendingCommand,state:String,status:Int,body:String){
    val code=runCatching{JSONObject(body).optString("code")}.getOrDefault("")
    app.database.commands().setCommandState(command.commandId,state,
      if (command.commandId.startsWith("cmd_shadow_journal_")) journalHttpIssue(status, code, body)
      else queueHttpIssue(status, code))
    val message=when(code){"conflict"->"服务器拒绝了旧版本或冲突数据，请重新发起同步";"validation"->"数据字段与服务器不兼容，请升级后重新同步";"permission_denied"->"当前账户没有健康数据写入权限";else->"数据上传失败（HTTP $status），请在数据状态中重试"}
    when{command.commandId.startsWith("cmd_scale_")->app.deviceSync.updateScale(command.accountId,"error",message)}
    Log.w(TAG,"command rejected status=$status code=${code.ifBlank{"unknown"}} capability=${command.capability}")
  }
  companion object{
    private const val TAG="SyncWorker"
    private const val MAX_COMMAND_ATTEMPTS=8
    private const val MAX_ATTACHMENT_ATTEMPTS = 8
    private const val MAX_COMMANDS_PER_RUN=24
    private const val MAX_ATTACHMENTS_PER_RUN=4
    private const val MAX_CONCURRENT_RECEIPT_LOOKUPS=4
  }
}

internal sealed class ReceiptLookup {
  data class Verified(val verifiedBody: String):ReceiptLookup()
  data object Missing:ReceiptLookup()
  data object ReauthRequired:ReceiptLookup()
  data object Deferred:ReceiptLookup()
  data object Backoff:ReceiptLookup()
}

internal fun classifyReceiptLookup(status:Int,body:String,command:PendingCommand):ReceiptLookup=when{
  status==200&&validReceipt(body,command)->ReceiptLookup.Verified(body)
  status==401->ReceiptLookup.ReauthRequired
  gatewayBackoff(status)->ReceiptLookup.Backoff
  status==404&&runCatching {
    val error=JSONObject(body)
    error.optString("protocol")=="shadow.error"&&error.optString("code")=="not_found"
  }.getOrDefault(false)->ReceiptLookup.Missing
  else->ReceiptLookup.Deferred
}

// Never let the last of two conflicting receipts decide whether to discard a queued write.
internal fun uniqueBatchItems(response: JSONObject): Map<String, JSONObject?> {
  val items = response.optJSONArray("items") ?: return emptyMap()
  val byId = mutableMapOf<String, JSONObject?>()
  for (index in 0 until items.length()) {
    val item = items.optJSONObject(index) ?: continue
    val id = item.opt("command_id") as? String ?: continue
    byId[id] = if (id in byId) null else item
  }
  return byId
}

private fun validReceipt(text: String, command: PendingCommand): Boolean {
  val receipt = runCatching { JSONObject(text) }.getOrNull() ?: return false
  val execution = receipt.opt("execution_id") as? String ?: return false
  return receipt.opt("protocol") == "shadow.execution-result" && receipt.opt("status") == "committed" &&
    receipt.opt("command_id") == command.commandId && receipt.opt("capability") == command.capability &&
    execution.isNotBlank() && execution != "null"
}

internal data class BatchUploadOutcome(val committed:Int=0,val needsRetry:Boolean=false,val reauthRequired:Boolean=false,val fallbackToSingles:Boolean=false,val pauseUploads:Boolean=false)
internal fun gatewayBackoff(status: Int) = status == 429 || status == 502 || status == 503 || status == 504
internal fun queueHttpIssue(status:Int,code:String=""):String=when{
  status==403||code=="permission_denied"->"permission"
  status==409||code=="conflict"->"conflict"
  status==413->"too_large"
  status in listOf(400,415,422)||code=="validation"->"validation"
  status==429||status>=500->"service_unavailable"
  else->"server_rejected"
}
internal fun isDeterministicCommandFailure(status:Int)=status in listOf(400,403,409,413,415,422)
private const val HEALTH_BATCH_PREFIX = "{\"commands\":["
private const val HEALTH_BATCH_SUFFIX = "]}"
internal fun healthBatchPayload(batch: List<Pair<PendingCommand, String>>) =
  batch.joinToString(",", HEALTH_BATCH_PREFIX, HEALTH_BATCH_SUFFIX) { it.second }

internal fun healthCommandBatches(commands:List<Pair<PendingCommand,String>>,maxCommands:Int=12,maxBytes:Int=350_000):List<List<Pair<PendingCommand,String>>>{
  val batches = mutableListOf<MutableList<Pair<PendingCommand, String>>>()
  val overhead = HEALTH_BATCH_PREFIX.length + HEALTH_BATCH_SUFFIX.length
  var bytes = overhead
  for (command in commands) {
    val size = command.second.toByteArray(StandardCharsets.UTF_8).size
    // Commands left out of batching continue through the ordinary single-upload path.
    if (overhead + size > maxBytes) continue
    if (batches.isEmpty() || batches.last().size >= maxCommands || bytes + 1 + size > maxBytes) {
      batches.add(mutableListOf())
      bytes = overhead
    }
    if (batches.last().isNotEmpty()) bytes++
    batches.last().add(command)
    bytes += size
  }
  return batches
}

private class CaptureSyncPaused:java.io.IOException()


// Persist only known schema fields and a bounded row number, never response text or submitted values.
internal fun journalHttpIssue(status: Int, code: String, body: String): String {
    val issue = queueHttpIssue(status, code)
    if (issue != "validation") return issue
    val error = runCatching { JSONObject(body) }.getOrNull() ?: return issue
    val path = error.optJSONArray("fields")?.optString(0).orEmpty().split('.')
    val field = path.last()
    if (field !in setOf("amount", "currency", "source_scale", "occurred_at", "occurred_on", "payment", "value",
            "quantity", "unit", "name", "raw_name", "line_amount", "energy_kcal", "amount_g", "note", "time_zone")) return issue
    val index = path.getOrNull(path.lastIndex - 1)?.toIntOrNull()?.takeIf { it in 0..999 }
    return "validation:$field" + (index?.let { ":$it" } ?: "")
}
