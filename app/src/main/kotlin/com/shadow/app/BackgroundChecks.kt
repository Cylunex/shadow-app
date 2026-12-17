package com.shadow.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.work.*
import com.shadow.bot.InboxItem
import com.shadow.bot.sameConnection
import com.shadow.bot.Session
import com.shadow.bot.canKeepData
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal object BackgroundChecks {
    private const val NAME = "bot-background-checks"
    val ledgerLock = Mutex()
    @Volatile var foreground = false
        private set
    private var deferred = false

    @Synchronized fun deferIfVisible(): Boolean {
        if (foreground) deferred = true
        return foreground
    }

    @Synchronized fun visibility(context: Context, active: Boolean) {
        foreground = active
        if (!active && deferred) {
            deferred = false
            RealtimePush.enqueueCheck(context)
        }
    }
    fun enabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        val owner = prefs.getString("session", null) ?: return false
        return prefs.getBoolean("enabled", false) && runCatching { SecureStateStore(context).read().session?.id == owner }.getOrDefault(false)
    }
    fun bind(context: Context, previous: Session?, current: Session, coldStart: Boolean) {
        val prefs = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean("enabled", false)) return
        val owner = prefs.getString("session", null)
        if (owner == current.id) return
        val sameOwner = previous != null && owner == previous.id && previous.canKeepData(current)
        val legacyOwner = owner == null && coldStart && current.gateway == null &&
            SecureStateStore(context).readPrivate("notifications")?.let { matchesNotificationSession(JSONObject(it), current) } == true
        prefs.edit {
            if (sameOwner || legacyOwner) putString("session", current.id)
            else putBoolean("enabled", false).remove("session")
        }
    }
    fun anyEnabled(context: Context, session: Session): Boolean {
        val prefs = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean("enabled", false) && prefs.getString("session", null) == session.id ||
            RealtimePush.enabled(context, session.id)
    }
    fun configure(context: Context, enabled: Boolean) {
        val owner = if (enabled) SecureStateStore(context).read().session?.id ?: return else null
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit {
            putBoolean("enabled", enabled)
            putString("session", owner)
        }
        val work = WorkManager.getInstance(context)
        if (enabled) work.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<BotNotificationWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
        else {
            work.cancelUniqueWork(NAME)
            context.getSystemService(NotificationManager::class.java).clearAssistantNotifications()
        }
    }
}

class BotNotificationWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = BackgroundChecks.ledgerLock.withLock { checkInbox() }
    private suspend fun checkInbox(): Result {
        val context = applicationContext
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return Result.success()
        val store = SecureStateStore(context)
        val session = try { store.read().session } catch (_: Exception) { return Result.failure() } ?: return Result.success()
        if (!BackgroundChecks.anyEnabled(context, session)) return Result.success()
        fun stillEnabled() = session.sameConnection(store.read().session) && BackgroundChecks.anyEnabled(context, session)
        return try {
            val api = authenticatedApi(context, store, session)
            val hello = api.handshake()
            if ("inbox" !in hello.capabilities) return Result.success()
            val inbox = api.inbox()
            if (hello.generation != inbox.generation) return Result.retry()
            val ledger = store.readPrivate("notifications")?.let(::JSONObject) ?: JSONObject()
            val sameServer = matchesNotificationSession(ledger, session) && ledger.optLong("epoch", -1) == hello.memoryEpoch
            val previous = ledger.optJSONObject("entries")?.takeIf { sameServer }
            val next = changedNotificationEntries(previous, inbox.items) ?: return Result.success()
            if (!stillEnabled()) return Result.success()
            val manager = context.getSystemService(NotificationManager::class.java)
            if (!sameServer) manager.clearAssistantNotifications()
            if (!sameServer) {
                store.writeNotificationLedger(session, hello.memoryEpoch, next)
                return Result.success()
            }
            if (BackgroundChecks.deferIfVisible()) return Result.success()
            val readMarks = store.readPrivate("read-marks")?.let(::JSONObject)?.takeIf { matchesNotificationSession(it, session) }?.optJSONObject("entries") ?: JSONObject()
            val activeRoles = hello.roles.filterNot { it.archived }.mapTo(mutableSetOf()) { it.id }
            manager.createNotificationChannel(NotificationChannel(ASSISTANT_NOTIFICATION_CHANNEL, "伙伴消息与事项", NotificationManager.IMPORTANCE_DEFAULT))
            for (item in inbox.items) {
                if (item.entryId !in activeRoles) continue
                if (BackgroundChecks.deferIfVisible()) return Result.success()
                val old = previous?.optJSONObject(item.entryId)
                val read = readMarks.optJSONObject(item.entryId)
                val kind = notificationKind(item, old?.optString("message").orEmpty(), old?.optLong("workSequence") ?: 0, read?.optString("message"), read?.optLong("sequence") ?: 0,
                    old?.optLong("attentionHigh", old.optLong("attentionSequence", item.attentionSequence)) ?: 0,
                    read?.optJSONObject("attention")?.optLong(item.attentionKey) ?: 0, read?.optJSONObject("attention")) ?: continue
                // Recheck session and opt-in immediately before posting; never include private message text.
                if (!stillEnabled()) return Result.success()
                val intent = Intent(context, MainActivity::class.java).putExtra("bot-entry", item.entryId).putExtra("bot-session", session.id)
                    .setAction("com.shadow.app.OPEN.${session.id}.${item.entryId}").addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                val content = PendingIntent.getActivity(context, item.entryId.hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                manager.postAssistantUpdate(item.entryId, NotificationCompat.Builder(context, ASSISTANT_NOTIFICATION_CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("Shadow")
                    .setContentText(if (kind == "message") "伙伴有新回复，打开聊天查看。" else if (kind == "attention") "有持续事项更新或操作待处理。" else "事项有新进展，打开聊天查看。")
                    .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setAutoCancel(true).setOnlyAlertOnce(true).setContentIntent(content).build())
            }
            if (BackgroundChecks.anyEnabled(context, session)) store.writeNotificationLedger(session, hello.memoryEpoch, next)
            Result.success()
        } catch (error: kotlinx.coroutines.CancellationException) { throw error }
        catch (error: com.shadow.bot.ApiFailure) {
            if (error.status == 401 || error.status == 403) {
                if (store.clearCacheFor(session)) context.getSystemService(NotificationManager::class.java).clearAssistantNotifications()
                Result.success()
            } else Result.retry()
        }
        catch (_: Exception) { Result.retry() }
    }
}

internal const val ASSISTANT_NOTIFICATION_CHANNEL = "bot-updates"

// An unchanged poll needs neither notification work nor an encrypted ledger rewrite.
internal fun changedNotificationEntries(previous: JSONObject?, items: List<InboxItem>): JSONObject? {
    if (previous != null && previous.length() == items.size && items.all { item ->
        val old = previous.optJSONObject(item.entryId)
        old != null && old.optString("message") == item.messageId && old.optLong("workSequence") == item.workSequence &&
            old.has("attentionSequence") && old.optLong("attentionSequence") == item.attentionSequence
    }) return null
    return JSONObject().apply {
        for (item in items) put(item.entryId, JSONObject().put("message", item.messageId).put("workSequence", item.workSequence)
            .put("attentionSequence", item.attentionSequence)
            .put("attentionHigh", maxOf(item.attentionSequence, previous?.optJSONObject(item.entryId)?.let {
                it.optLong("attentionHigh", it.optLong("attentionSequence"))
            } ?: 0L)))
    }
}

internal fun NotificationManager.clearAssistantNotifications() {
    activeNotifications.filter { it.notification.channelId == ASSISTANT_NOTIFICATION_CHANNEL }
        .forEach { cancel(it.tag, it.id) }
}

internal fun NotificationManager.postAssistantUpdate(entryId: String, notification: Notification) {
    // Before Life was embedded, an assistant entry used its bare hash as its notification ID.
    val legacyId = entryId.hashCode()
    if (activeNotifications.any { it.tag == null && it.id == legacyId && it.notification.channelId == ASSISTANT_NOTIFICATION_CHANNEL }) {
        cancel(null, legacyId)
    }
    notify("bot-entry:$entryId", 0, notification)
}

internal fun matchesNotificationSession(row: JSONObject, session: Session): Boolean =
    row.has("session") && row.optString("session") == session.id && row.optString("server") == session.baseUrl

internal fun notificationKind(item: InboxItem, previousMessage: String, previousWork: Long, readMessage: String?, readWork: Long, previousAttention: Long = 0, readAttentionVersion: Long = 0, readVersions: JSONObject? = null): String? = when {
    item.messageRole == "assistant" && item.messageId.isNotEmpty() && item.messageId != previousMessage && item.messageId != readMessage -> "message"
    item.attentionItems.any { it.sequence > previousAttention && it.version > (readVersions?.optLong(it.key) ?: 0L) } -> "attention"
    item.attentionItems.isEmpty() && item.attentionSequence > previousAttention && (item.attentionKey.isBlank() || item.attentionVersion <= 0 || item.attentionVersion > readAttentionVersion) -> "attention"
    item.workSequence > previousWork && item.workSequence > readWork -> "work"
    else -> null
}
