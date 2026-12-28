package com.shadow.life
import androidx.room.*
import kotlinx.coroutines.flow.Flow
@Entity(tableName="pending_commands",indices=[Index(value=["accountId","subjectId","commandId"],unique=true)]) data class PendingCommand(@PrimaryKey val commandId:String,val accountId:String,val subjectId:String,val capability:String,val body:String,val state:String="pending",val attempts:Int=0,val createdAt:Long=System.currentTimeMillis(),@ColumnInfo(defaultValue="0")val encryptionVersion:Int=0,@ColumnInfo(defaultValue="''")val receiptBody:String="",@ColumnInfo(defaultValue="''")val failureReason:String="")
@Entity(tableName="pending_attachments",indices=[Index(value=["accountId","subjectId","commandId"],unique=true)]) data class PendingAttachment(@PrimaryKey val id:String,val accountId:String,val subjectId:String,val commandId:String,val localPath:String,val mediaType:String,val state:String="pending",@ColumnInfo(defaultValue="0")val attempts:Int=0,val createdAt:Long=System.currentTimeMillis(),@ColumnInfo(defaultValue="0")val encryptionVersion:Int=0,@ColumnInfo(defaultValue="''")val capturedOn:String="",@ColumnInfo(defaultValue="''")val displayName:String="",@ColumnInfo(defaultValue="''")val captureMetadata:String="",@ColumnInfo(defaultValue="''")val failureReason:String="")
@Entity(tableName="health_sync_rounds",primaryKeys=["accountId","subjectId"])
data class HealthSyncRoundRow(val accountId:String,val subjectId:String,@Embedded val progress:HealthRoundState)
data class QueueStatusRow(
  val waiting:Int,val reconciling:Int,val failed:Int,val completed:Int,val attachments:Int,
  val latestScaleState:String?,val latestScaleAt:Long?,val latestSamsungState:String?,val latestSamsungAt:Long?,
  val latestHealthConnectState:String?,val latestHealthConnectAt:Long?
)
data class QueueFailureRow(val source:String,val reason:String,val count:Int)
data class CommittedCommandRow(val commandId:String,val accountId:String,val subjectId:String,val capability:String,val state:String,val createdAt:Long,val receiptBody:String)
private const val CAPTURE_CAPABILITIES =
  "'life.ingest_activity','life.capture_screenshot','life.register_recording','life.restore_activities','life.restore_recording','life.restore_screenshot'"

data class UsageQueueCounts(val pending:Int, val failed:Int)

@Dao interface CommandDao{
  @Query("""select count(case when state in ('pending','uploading','unknown') then 1 end) pending,
      count(case when state in ('failed','blocked') then 1 end) failed
      from pending_commands where accountId=:account and subjectId=:subject and commandId glob 'cmd_usage_*'
      and capability='life.ingest_activity' and state<>'committed'""")
  fun observeUsageQueue(account:String,subject:String):Flow<UsageQueueCounts>

  @Query("select * from pending_commands where accountId=:account and subjectId=:subject and capability='life.record_meal' and encryptionVersion=1 and state in ('pending','uploading','unknown','blocked','failed','committed') order by createdAt desc limit 500")
  fun observeMeals(account:String,subject:String):Flow<List<PendingCommand>>

  @Query("select * from pending_commands where accountId=:account and subjectId=:subject and capability in ('life.ingest_activity','life.capture_screenshot') and encryptionVersion=1 order by createdAt desc,commandId desc limit 100")
  fun observeRecentCaptures(account:String,subject:String):Flow<List<PendingCommand>>

  @Query("select * from pending_attachments where accountId=:account and subjectId=:subject and substr(commandId,1,10)='cmd_order_' and encryptionVersion=1 and state<>'committed' order by createdAt desc,id limit 100")
  fun observeOrderAttachments(account:String,subject:String):Flow<List<PendingAttachment>>


  @Query("delete from pending_commands where accountId=:account and subjectId=:subject and state='committed' and createdAt<:before and capability in ($CAPTURE_CAPABILITIES)")suspend fun pruneCommittedCaptures(account:String,subject:String,before:Long):Int

  @Query("select * from pending_commands where accountId=:account and subjectId=:subject and state in ('pending','uploading','unknown','blocked','failed') and capability in ($CAPTURE_CAPABILITIES) order by createdAt desc limit 100")suspend fun localCaptures(account:String,subject:String):List<PendingCommand>
  @Query("select * from pending_commands where accountId=:account and subjectId=:subject and state='pending' and encryptionVersion=1 and (:includeCaptures or capability not in ($CAPTURE_CAPABILITIES)) and (:includeHealthConnect or capability not in ('health.ingest_batch','health.set_source_state')) order by case when capability='life.set_capture_policy' then 0 when capability='life.capture_screenshot' and substr(commandId,1,10)='cmd_order_' then 1 else 2 end,createdAt limit :limit")suspend fun readyCommands(account:String,subject:String,includeCaptures:Boolean,limit:Int,includeHealthConnect:Boolean=true):List<PendingCommand>
  @Query("select * from pending_commands where accountId=:account and subjectId=:subject and state in ('uploading','unknown') and encryptionVersion=1 and (:includeCaptures or capability not in ($CAPTURE_CAPABILITIES)) order by createdAt,commandId limit :limit")suspend fun commandsAwaitingReceipt(account:String,subject:String,includeCaptures:Boolean,limit:Int):List<PendingCommand>
  @Query("select * from pending_attachments where accountId=:account and subjectId=:subject and state in ('pending','uploading','unknown') and encryptionVersion=1 and (:includeCaptures or captureMetadata='') order by createdAt limit :limit")suspend fun readyAttachments(account:String,subject:String,includeCaptures:Boolean,limit:Int):List<PendingAttachment>

  @Query("select * from health_sync_rounds where accountId=:account and subjectId=:subject")suspend fun healthRound(account:String,subject:String):HealthSyncRoundRow?
  @Insert(onConflict=OnConflictStrategy.REPLACE)suspend fun saveHealthRound(value:HealthSyncRoundRow)
  @Transaction suspend fun confirmHealthRound(account:String,subject:String,commandId:String){
    val row=healthRound(account,subject)?:return
    val next=row.progress.confirmed(commandId)
    if(next!=row.progress)saveHealthRound(row.copy(progress=next))
  }
  @Transaction suspend fun commitWithHealthRound(command:PendingCommand,receipt:String){
    commitCommand(command.commandId,receipt)
    confirmHealthRound(command.accountId,command.subjectId,command.commandId)
  }
  @Insert(onConflict=OnConflictStrategy.IGNORE)suspend fun enqueue(value:PendingCommand):Long
  @Query("select state from pending_commands where accountId=:account and subjectId=:subject and commandId=:id")
  fun observeCommandState(account:String,subject:String,id:String):Flow<String?>
  @Query("select * from pending_commands where commandId=:id")suspend fun command(id:String):PendingCommand?
  @Query("select * from pending_commands where accountId=:account and subjectId=:subject and state in ('pending','uploading','unknown') and encryptionVersion=1 order by createdAt limit :limit")suspend fun pending(account:String,subject:String,limit:Int):List<PendingCommand>
  @Query("select count(*) from pending_commands where accountId=:account and subjectId=:subject and capability=:capability and state in ('pending','uploading','unknown')")suspend fun inFlight(account:String,subject:String,capability:String):Int
  @Query("select count(*) from pending_commands where accountId=:account and subjectId=:subject and state in ('pending','uploading','unknown') and encryptionVersion=1")suspend fun inFlight(account:String,subject:String):Int
  // Keep empty queues observable. Count each table once and read each source's timestamp
  // and state from the same command. Health Connect permission updates are not data batches.
  @Query("""select c.waiting, c.reconciling + a.reconciling as reconciling,
    c.failed + a.failed as failed, c.completed + a.completed as completed, a.attachments,
    scale.state as latestScaleState, scale.createdAt as latestScaleAt,
    samsung.state as latestSamsungState, samsung.createdAt as latestSamsungAt,
    hc.state as latestHealthConnectState, hc.createdAt as latestHealthConnectAt
  from (
    select count(case when state in ('pending','uploading') then 1 end) as waiting,
      count(case when state='unknown' then 1 end) as reconciling,
      count(case when state in ('blocked','failed') then 1 end) as failed,
      count(case when state='committed' then 1 end) as completed
    from pending_commands where accountId=:account and subjectId=:subject
  ) c cross join (
    select count(case when state in ('pending','uploading','unknown') then 1 end) as attachments,
      count(case when state='unknown' then 1 end) as reconciling,
      count(case when state in ('blocked','failed') then 1 end) as failed,
      count(case when state='committed' then 1 end) as completed
    from pending_attachments where accountId=:account and subjectId=:subject
  ) a
  left join (select state,createdAt from pending_commands where accountId=:account and subjectId=:subject
    and commandId glob 'cmd_scale_*' order by createdAt desc,commandId desc limit 1) scale on 1=1
  left join (select state,createdAt from pending_commands where accountId=:account and subjectId=:subject
    and commandId glob 'cmd_samsung_*' order by createdAt desc,commandId desc limit 1) samsung on 1=1
  left join (select state,createdAt from pending_commands where accountId=:account and subjectId=:subject
    and commandId glob 'cmd_hc_*' and capability='health.ingest_batch'
    order by createdAt desc,commandId desc limit 1) hc on 1=1
  """)fun observeStatus(account:String,subject:String):Flow<QueueStatusRow>
  @Query("""select source,reason,count(*) as count from (
    select case
      when substr(commandId,1,12)='cmd_samsung_' then 'samsung'
      when substr(commandId,1,10)='cmd_scale_' then 'scale'
      when substr(commandId,1,7)='cmd_hc_' then 'health_connect'
      when capability in ($CAPTURE_CAPABILITIES) then 'capture'
      when capability like 'money.%' or capability='life.record_purchase' then 'money'
      else 'record'
    end as source,failureReason as reason from pending_commands
    where accountId=:account and subjectId=:subject and state in ('blocked','failed')
    union all select 'attachment',failureReason from pending_attachments
    where accountId=:account and subjectId=:subject and state in ('blocked','failed')
  ) group by source,reason order by count desc,source,reason""")
  fun observeFailures(account:String,subject:String):Flow<List<QueueFailureRow>>
  @Query("select commandId,accountId,subjectId,capability,state,createdAt,receiptBody from pending_commands where accountId=:account and subjectId=:subject and state='committed' and receiptBody<>'' order by createdAt desc,commandId desc limit :limit")fun observeRecentCommitted(account:String,subject:String,limit:Int):Flow<List<CommittedCommandRow>>
  @Query("select (select count(*) from pending_commands where accountId='' and state='needs_account')+(select count(*) from pending_attachments where accountId='' and state='needs_account')")fun observeRecoverableCount():Flow<Int>
  @Query("update pending_commands set accountId=:account,subjectId=:subject,state='needs_encryption' where accountId='' and state='needs_account'")suspend fun recoverCommandsToAccount(account:String,subject:String):Int
  @Query("update pending_attachments set accountId=:account,subjectId=:subject,state='needs_encryption' where accountId='' and state='needs_account'")suspend fun recoverAttachmentsToAccount(account:String,subject:String):Int
  @Transaction suspend fun recoverToAccount(account:String,subject:String)=recoverCommandsToAccount(account,subject)+recoverAttachmentsToAccount(account,subject)
  @Query("select * from pending_commands where accountId=:account and subjectId=:subject and encryptionVersion=0")suspend fun legacyCommands(account:String,subject:String):List<PendingCommand>
  @Query("update pending_commands set body=:body,encryptionVersion=1,state='pending' where commandId=:id")suspend fun secureCommand(id:String,body:String)
  @Query("update pending_commands set state=:state,attempts=attempts+1,failureReason='' where commandId=:id")suspend fun mark(id:String,state:String)
  // A later item or local notification can fail after an earlier receipt has already committed.
  @Query("""update pending_commands set state='unknown' where accountId=:account and subjectId=:subject
    and state='uploading' and commandId in (:ids)""")
  suspend fun deferUploads(account:String,subject:String,ids:List<String>):Int
  @Query("""update pending_commands set state='pending',attempts=max(attempts-1,0)
    where accountId=:account and subjectId=:subject and capability='health.ingest_raw'
    and state='uploading' and commandId in (:ids)""")
  suspend fun restoreUnsupportedBatch(account:String,subject:String,ids:List<String>):Int
  @Query("update pending_commands set state=:state,failureReason=:reason where commandId=:id")suspend fun setCommandState(id:String,state:String,reason:String="")
  @Query("update pending_commands set state='committed',receiptBody=:receipt,failureReason='' where commandId=:id")suspend fun commitCommand(id:String,receipt:String)
  @Query("update pending_commands set state='unknown',attempts=0,failureReason='' where accountId=:account and subjectId=:subject and state in ('blocked','failed') and encryptionVersion=1")suspend fun retryCommands(account:String,subject:String):Int
  @Query("""select commandId from pending_commands where accountId=:account and subjectId=:subject
    and state in ('committed','blocked','failed')
    and commandId not in (select waitingCommandId from health_sync_rounds where waitingCommandId is not null)
    and commandId not in (select commandId from pending_attachments where accountId=:account and subjectId=:subject and state not in ('committed','blocked','failed'))""")
  suspend fun terminalCommandIds(account:String,subject:String):List<String>
  @Query("delete from pending_commands where accountId=:account and subjectId=:subject and commandId in (:ids) and state in ('committed','blocked','failed')")
  suspend fun clearTerminalCommands(account:String,subject:String,ids:List<String>):Int
  @Query("select exists(select 1 from pending_attachments where localPath=:path)")
  suspend fun hasAttachmentFile(path:String):Boolean
  @Insert(onConflict=OnConflictStrategy.IGNORE)suspend fun enqueueAttachment(value:PendingAttachment):Long
  @Query("select * from pending_attachments where id=:id")suspend fun attachment(id:String):PendingAttachment?
  @Query("select * from pending_attachments where accountId=:account and subjectId=:subject and state in ('pending','uploading','unknown') and encryptionVersion=1 order by createdAt limit :limit")suspend fun pendingAttachments(account:String,subject:String,limit:Int):List<PendingAttachment>
  @Query("select * from pending_attachments where accountId=:account and subjectId=:subject and encryptionVersion=0")suspend fun legacyAttachments(account:String,subject:String):List<PendingAttachment>
  @Query("update pending_attachments set encryptionVersion=1,state='pending' where id=:id")suspend fun secureAttachment(id:String)
  @Query("update pending_attachments set state=:state,failureReason=:reason where id=:id")suspend fun markAttachment(id:String,state:String,reason:String="")
  @Query("update pending_attachments set state=:state,attempts=attempts+1,failureReason='' where id=:id")suspend fun markAttachmentAttempt(id:String,state:String)
  @Query("update pending_attachments set state='pending',attempts=0,failureReason='' where accountId=:account and subjectId=:subject and state in ('blocked','failed') and encryptionVersion=1")suspend fun retryAttachments(account:String,subject:String):Int
  @Query("""select * from pending_attachments where accountId=:account and subjectId=:subject and state in ('committed','blocked','failed')
    and commandId not in (select waitingCommandId from health_sync_rounds where waitingCommandId is not null)
    and commandId not in (select commandId from pending_commands where accountId=:account and subjectId=:subject and state not in ('committed','blocked','failed'))""")
  suspend fun terminalAttachments(account:String,subject:String):List<PendingAttachment>
  @Query("delete from pending_attachments where id=:id and state in ('committed','blocked','failed')")suspend fun clearTerminalAttachment(id:String):Int
}
@Database(entities=[PendingCommand::class,PendingAttachment::class,HealthSyncRoundRow::class],version=9,exportSchema=true)abstract class ShadowDatabase:RoomDatabase(){abstract fun commands():CommandDao}
