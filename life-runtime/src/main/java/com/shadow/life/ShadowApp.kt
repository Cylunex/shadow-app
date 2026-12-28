package com.shadow.life
import android.app.Application
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.*
open class ShadowApp:Application(){
  val readCache by lazy { OfflineReadCache(this) }
  val takeoutReminders by lazy { TakeoutReminders(this) }
  open suspend fun fetchTakeoutContext(owner: ProductSession, date: String, zone: String): TakeoutContextDto? = null
  fun invalidateBrowseCache(session: ProductSession) {
    readCache.clear(session)
  }
  val database by lazy{Room.databaseBuilder(this,ShadowDatabase::class.java,"shadow-life.db").addMigrations(object:Migration(1,2){override fun migrate(db:SupportSQLiteDatabase){db.execSQL("CREATE TABLE IF NOT EXISTS pending_attachments (id TEXT NOT NULL PRIMARY KEY, accountId TEXT NOT NULL, subjectId TEXT NOT NULL, commandId TEXT NOT NULL, localPath TEXT NOT NULL, mediaType TEXT NOT NULL, state TEXT NOT NULL, createdAt INTEGER NOT NULL)");db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_pending_attachments_subjectId_commandId ON pending_attachments(subjectId,commandId)")}},object:Migration(2,3){override fun migrate(db:SupportSQLiteDatabase){db.execSQL("ALTER TABLE pending_commands ADD COLUMN accountId TEXT NOT NULL DEFAULT ''");db.execSQL("UPDATE pending_commands SET state='needs_account' WHERE accountId='' AND state='pending'");db.execSQL("DROP INDEX IF EXISTS index_pending_commands_subjectId_commandId");db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_pending_commands_accountId_subjectId_commandId ON pending_commands(accountId,subjectId,commandId)")}},object:Migration(3,4){override fun migrate(db:SupportSQLiteDatabase){db.execSQL("UPDATE pending_commands SET state='needs_account' WHERE accountId='' AND state='pending'");db.execSQL("DROP INDEX IF EXISTS index_pending_attachments_subjectId_commandId");db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_pending_attachments_accountId_subjectId_commandId ON pending_attachments(accountId,subjectId,commandId)")}},object:Migration(4,5){override fun migrate(db:SupportSQLiteDatabase){db.execSQL("ALTER TABLE pending_commands ADD COLUMN encryptionVersion INTEGER NOT NULL DEFAULT 0");db.execSQL("ALTER TABLE pending_commands ADD COLUMN receiptBody TEXT NOT NULL DEFAULT ''");db.execSQL("ALTER TABLE pending_attachments ADD COLUMN encryptionVersion INTEGER NOT NULL DEFAULT 0");db.execSQL("ALTER TABLE pending_attachments ADD COLUMN capturedOn TEXT NOT NULL DEFAULT ''");db.execSQL("ALTER TABLE pending_attachments ADD COLUMN attempts INTEGER NOT NULL DEFAULT 0");db.execSQL("UPDATE pending_commands SET state='needs_account' WHERE accountId='' AND state IN ('pending','uploading','unknown')");db.execSQL("UPDATE pending_attachments SET state='needs_account' WHERE accountId='' AND state IN ('pending','uploading','unknown')");db.execSQL("UPDATE pending_commands SET state='needs_encryption' WHERE accountId<>'' AND state IN ('pending','uploading','unknown')");db.execSQL("UPDATE pending_attachments SET state='needs_encryption' WHERE accountId<>'' AND state IN ('pending','uploading','unknown')")}},object:Migration(5,6){override fun migrate(db:SupportSQLiteDatabase){db.execSQL(HEALTH_ROUND_TABLE_SQL)}},object:Migration(6,7){override fun migrate(db:SupportSQLiteDatabase){db.execSQL("ALTER TABLE pending_attachments ADD COLUMN displayName TEXT NOT NULL DEFAULT ''")}},object:Migration(7,8){override fun migrate(db:SupportSQLiteDatabase){db.execSQL("ALTER TABLE pending_attachments ADD COLUMN captureMetadata TEXT NOT NULL DEFAULT ''")}},object:Migration(8,9){
    override fun migrate(db:SupportSQLiteDatabase){
      db.execSQL("ALTER TABLE pending_commands ADD COLUMN failureReason TEXT NOT NULL DEFAULT ''")
      db.execSQL("ALTER TABLE pending_attachments ADD COLUMN failureReason TEXT NOT NULL DEFAULT ''")
    }
  }).build()}
  val sessions by lazy { SessionStore(this) }
  val queue by lazy { OfflineQueue(database) }
  val captureDiagnostics by lazy { CaptureDiagnostics(this) }
  val deviceSync by lazy { DeviceSyncStatusStore(this) }
  private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val localWriteHandler = CoroutineExceptionHandler { _, failure ->
    android.util.Log.w("ShadowLife", "Local write failed (${failure.javaClass.simpleName})")
  }

  fun launchLocalWrite(write: suspend () -> Unit) =
    applicationScope.launch(Dispatchers.Main.immediate + localWriteHandler) { write() }

  override fun onCreate() {
    super.onCreate()
    applicationScope.launch {
      try {
        val session = sessions.active() ?: return@launch
        refreshNotificationDevice(session)
        queue.secureLegacy(session)
        ActivityCaptureScheduler.schedule(this@ShadowApp, session.accountId)
        if (SamsungHealthBridge.available() && deviceSync.samsungConnected(session.accountId)) {
          SamsungHealthBridge.startIfAuthorized(this@ShadowApp, session.accountId)
        }
        SyncScheduler.schedule(this@ShadowApp, session.accountId, ensureNext = true)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        android.util.Log.w("ShadowLife", "Life startup deferred (${error.javaClass.simpleName})")
      }
    }
  }

  fun refreshNotificationDevice(session:ProductSession) {
    applicationScope.launch {
      try { NotificationSyncScheduler.reconcile(this@ShadowApp,session) }
      catch (cancelled: CancellationException) { throw cancelled }
      catch (error: Exception) { android.util.Log.w("ShadowLife", "Notification settings deferred (${error.javaClass.simpleName})") }
    }
  }

  // Device callbacks can arrive while Android Keystore is locked. Capture only for a verified account.
  internal fun activeCaptureSession(): ProductSession? = try {
    sessions.active()
  } catch (_: Exception) {
    null
  }
}
