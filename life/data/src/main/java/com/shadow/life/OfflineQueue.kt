package com.shadow.life

import androidx.room.withTransaction
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import org.json.JSONObject

// All queue instances run in the same app process. Sweep a directory only before its
// first writer starts, so even a long-running recording import cannot be mistaken for debris.
private object AttachmentStaging {
  private val opened = mutableSetOf<File>()
  private val temporaryName = Regex("life-stage-[0-9]+[.]encrypting")

  @Synchronized fun create(directory: File): File {
    val root = directory.canonicalFile
    if (opened.add(root)) {
      root.listFiles { _, name -> temporaryName.matches(name) }?.forEach { file ->
        if (Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) file.delete()
      }
    }
    return File.createTempFile("life-stage-", ".encrypting", root)
  }
}

class OfflineQueue(private val database:ShadowDatabase,private val crypto:QueueCrypto=QueueCrypto()) {
  private val receiptCache=linkedMapOf<String,CachedReceipt>()
  fun observeMeals(session:ProductSession)=database.commands().observeMeals(session.accountId,session.subjectId)
  fun observeStatus(session:ProductSession):Flow<QueueSummary> {
    val status=database.commands().observeStatus(session.accountId,session.subjectId).distinctUntilChanged()
    val receipts=database.commands().observeRecentCommitted(session.accountId,session.subjectId,RECENT_RECEIPT_LIMIT).distinctUntilChanged().map(::verifiedReceipts)
    val failures=database.commands().observeFailures(session.accountId,session.subjectId).distinctUntilChanged()
    return combine(status,receipts,failures){queue,committedReceipts,issues->
    QueueSummary(
    waiting=queue.waiting,reconciling=queue.reconciling,failed=queue.failed,completed=queue.completed,
    attachments=queue.attachments,
    latestScaleState=queue.latestScaleState?.let(::sourceState),latestScaleAt=queue.latestScaleAt,
    latestSamsungState=queue.latestSamsungState?.let(::sourceState),latestSamsungAt=queue.latestSamsungAt,
    latestHealthConnectState=queue.latestHealthConnectState?.let(::sourceState),latestHealthConnectAt=queue.latestHealthConnectAt,
    committedReceipts=committedReceipts,failures=issues.map{QueueFailureGroup(it.source,it.reason,it.count)}
  )}.distinctUntilChanged().flowOn(Dispatchers.IO)
  }
  suspend fun enqueueCommand(session:ProductSession,commandId:String,capability:String,plainBody:String,createdAt:Long=System.currentTimeMillis()):Long{
    val encrypted=crypto.encryptCommand(session.accountId,session.subjectId,commandId,plainBody)
    return database.commands().enqueue(PendingCommand(commandId,session.accountId,session.subjectId,capability,encrypted,createdAt=createdAt,encryptionVersion=1))
  }

  /** Publish the command and retire its upload in the same transaction, before removing any file. */
  suspend fun completeAttachment(session: ProductSession, attachment: PendingAttachment, version: String): PendingAttachment? {
    require(attachment.accountId == session.accountId && attachment.subjectId == session.subjectId)
    require(version.isNotBlank())
    val id = attachment.commandId
    val (capability, input) = attachmentSubmission(id, attachment.mediaType, attachment.displayName,
      attachment.capturedOn, attachment.createdAt, attachmentMetadata(attachment), version)
    val body = JSONObject().put("protocol", "shadow.command").put("capability", capability)
      .put("command_id", id).put("input", input).toString()
    val dao = database.commands()
    val uploading = attachment.copy(state = "uploading", attempts = attachment.attempts + 1, failureReason = "")
    return database.withTransaction {
      if (dao.attachment(attachment.id) != uploading) return@withTransaction null
      val inserted = enqueueCommand(session, id, capability, body, attachment.createdAt)
      if (inserted <= 0) {
        // A previous app version could stop between enqueueing the command and retiring the upload.
        val old = dao.command(id)
        if (old == null || old.accountId != session.accountId || old.subjectId != session.subjectId ||
          old.capability != capability || commandBody(old) != body) {
          dao.markAttachment(attachment.id, "blocked", "conflict")
          return@withTransaction null
        }
      }
      dao.markAttachment(attachment.id, "committed")
      uploading.copy(state = "committed")
    }
  }

  suspend fun removeCompletedAttachment(completed: PendingAttachment) {
    require(completed.state == "committed")
    removeTerminalAttachment(completed) {}
  }

  suspend fun enqueueAttachment(session:ProductSession,id:String,commandId:String,mediaType:String,capturedOn:String,displayName:String,input:InputStream,file:File,captureMetadata:String=""):Long{
    val dao=database.commands()
    suspend fun alreadyQueued():Boolean {
      dao.attachment(id)?.let {
        check(it.accountId==session.accountId && it.subjectId==session.subjectId && it.commandId==commandId) { "附件编号与已有任务冲突。" }
        return true
      }
      val command=dao.command(commandId) ?: return false
      check(command.accountId==session.accountId && command.subjectId==session.subjectId) { "附件任务不属于当前生活账号。" }
      return true
    }
    if(alreadyQueued())return 0
    val directory=requireNotNull(file.absoluteFile.parentFile)
    directory.mkdirs()
    val temporary=AttachmentStaging.create(directory)
    var moved=false
    try{
      temporary.outputStream().use { crypto.encryptAttachment(session.accountId,session.subjectId,id,input,it) }
      val metadata=if(captureMetadata.isBlank())"" else crypto.encryptLocal(session.accountId,session.subjectId,id,captureMetadata)
      val row=PendingAttachment(id,session.accountId,session.subjectId,commandId,file.absolutePath,mediaType,
        encryptionVersion=1,capturedOn=capturedOn,displayName=displayName.take(300),captureMetadata=metadata)
      // A concurrent restore can finish or advance to a command while the stream is being encrypted.
      return database.withTransaction {
        if(alreadyQueued())return@withTransaction 0L
        check(!dao.hasAttachmentFile(row.localPath)) { "附件文件已被其他任务使用。" }
        val inserted=dao.enqueueAttachment(row)
        check(inserted>0L) { "任务已关联其他附件。" }
        Files.move(temporary.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        moved=true
        inserted
      }
    }catch(error:Throwable){
      if(moved)removeUnreferencedFiles(listOf(file))
      throw error
    }finally{
      temporary.delete()
    }
  }

  suspend fun enqueueAttachmentBatch(session:ProductSession,attachments:List<CaptureAttachment>,verify:()->Unit) {
    val published=mutableListOf<File>()
    try {
      database.withTransaction {
        for (attachment in attachments) {
          verify()
          check(enqueueAttachment(session,attachment.id,"cmd_${attachment.id}","image/jpeg",
            attachment.capturedOn,attachment.title,attachment.bytes.inputStream(),attachment.file,attachment.metadata)>0L)
          published+=attachment.file
        }
        verify()
      }
    } catch (error:Throwable) {
      removeUnreferencedFiles(published)
      throw error
    }
  }

  private suspend fun removeUnreferencedFiles(files:List<File>) {
    if(files.isEmpty())return
    withContext(NonCancellable) {
      database.withTransaction {
        for(file in files)if(!database.commands().hasAttachmentFile(file.absolutePath))file.delete()
      }
    }
  }

  fun attachmentMetadata(attachment:PendingAttachment)=if(attachment.captureMetadata.isBlank())null else crypto.decryptLocal(attachment.accountId,attachment.subjectId,attachment.id,attachment.captureMetadata)
  fun commandBody(command:PendingCommand)=crypto.decryptCommand(command)
  fun receiptBody(command:PendingCommand)=crypto.decryptReceipt(command)
  fun copyAttachment(attachment:PendingAttachment,input:InputStream,output:OutputStream)=crypto.decryptAttachment(attachment,input,output)
  suspend fun commit(command:PendingCommand,plainReceipt:String)=database.commands().commitWithHealthRound(command,crypto.encryptReceipt(command,plainReceipt))

  suspend fun retry(session:ProductSession, verify:()->Unit = {}):Int = database.withTransaction {
    verify()
    database.commands().retryCommands(session.accountId,session.subjectId) +
      database.commands().retryAttachments(session.accountId,session.subjectId)
  }

  suspend fun clearTerminal(session:ProductSession, retained:Set<String> = emptySet(), verify:()->Unit = {}):Int {
    val dao = database.commands()
    val ids = database.withTransaction {
      verify()
      dao.terminalCommandIds(session.accountId,session.subjectId).filterNot(retained::contains)
        .chunked(500).sumOf { dao.clearTerminalCommands(session.accountId,session.subjectId,it) }
    }
    var cleared = ids
    for (snapshot in dao.terminalAttachments(session.accountId,session.subjectId)) {
      if (snapshot.commandId in retained) continue
      cleared += removeTerminalAttachment(snapshot, verify)
    }
    return cleared
  }

  private suspend fun removeTerminalAttachment(snapshot: PendingAttachment, verify: () -> Unit): Int =
    withContext(NonCancellable) {
      val dao = database.commands()
      database.withTransaction {
        verify()
        if (dao.attachment(snapshot.id) != snapshot) return@withTransaction 0
        val removed = dao.clearTerminalAttachment(snapshot.id)
        if (removed > 0 && !dao.hasAttachmentFile(snapshot.localPath)) {
          val file = File(snapshot.localPath)
          check(!file.exists() || file.delete()) { "未能清理本机附件，请重试。" }
        }
        removed
      }
    }

  suspend fun secureLegacy(session:ProductSession):Int{
    var secured=0
    for(command in database.commands().legacyCommands(session.accountId,session.subjectId))try{val body=if(crypto.isEncryptedCommand(command.body))command.body else crypto.encryptCommand(session.accountId,session.subjectId,command.commandId,command.body);database.commands().secureCommand(command.commandId,body);secured++}catch(_:QueueKeyUnavailableException){database.commands().setCommandState(command.commandId,"blocked","key_unavailable")}
    for(attachment in database.commands().legacyAttachments(session.accountId,session.subjectId)){
      val file=File(attachment.localPath)
      val temporary=File(file.parentFile,"${file.name}.encrypting")
      try{
        if(!file.isFile){database.commands().markAttachment(attachment.id,"failed");continue}
        if(!crypto.isEncryptedAttachment(file)){
          file.inputStream().use{input->crypto.encryptAttachment(session.accountId,session.subjectId,attachment.id,input,temporary.outputStream())}
          Files.move(temporary.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        }
        database.commands().secureAttachment(attachment.id)
        secured++
      }catch(error:CancellationException){
        temporary.delete()
        throw error
      }catch(_:QueueKeyUnavailableException){
        temporary.delete()
        database.commands().markAttachment(attachment.id,"blocked","key_unavailable")
      }catch(_:Exception){
        temporary.delete()
        database.commands().markAttachment(attachment.id,"failed")
      }
    }
    return secured
  }
  private fun verifiedReceipt(row:CommittedCommandRow):OperationReceipt?=runCatching{
    val command=PendingCommand(row.commandId,row.accountId,row.subjectId,row.capability,"",state=row.state,createdAt=row.createdAt,encryptionVersion=1,receiptBody=row.receiptBody)
    val value=JSONObject(receiptBody(command));if(value.optString("protocol")!="shadow.execution-result"||value.optString("status")!="committed"||value.optString("command_id")!=command.commandId)return@runCatching null
    val resources=value.optJSONArray("resources");val warnings=value.optJSONArray("warnings")
    OperationReceipt(command.capability,command.commandId,value.optString("execution_id").takeIf(String::isNotBlank),(0 until (resources?.length()?:0)).mapNotNull{index->resources?.optJSONObject(index)?.let{ResourceRef(it.optString("type"),it.optString("id"),it.optInt("revision",1))}},(0 until (warnings?.length()?:0)).mapNotNull{index->warnings?.optString(index)?.takeIf(String::isNotBlank)},queued=false)
  }.getOrNull()
  @Synchronized private fun verifiedReceipts(rows:List<CommittedCommandRow>):List<OperationReceipt>{
    val active=rows.mapTo(hashSetOf()){it.commandId};receiptCache.keys.retainAll(active)
    return rows.asReversed().mapNotNull{row->
      val cached=receiptCache[row.commandId]
      if(cached!=null&&cached.body==row.receiptBody)cached.receipt
      else verifiedReceipt(row).also{receiptCache[row.commandId]=CachedReceipt(row.receiptBody,it)}
    }
  }
  companion object { private const val RECENT_RECEIPT_LIMIT=100 }
}

data class CaptureAttachment(
  val id:String,val bytes:ByteArray,val file:File,val capturedOn:String,val title:String,val metadata:String
)

private data class CachedReceipt(val body:String,val receipt:OperationReceipt?)

internal fun sourceState(state:String)=when(state){"blocked","failed"->"failed";"unknown"->"reconciling";"pending","uploading"->"pending";else->state}
internal fun latestSourceState(commands:List<PendingCommand>):String?=commands.maxWithOrNull(compareBy<PendingCommand>{it.createdAt}.thenBy{it.commandId})?.state?.let(::sourceState)
