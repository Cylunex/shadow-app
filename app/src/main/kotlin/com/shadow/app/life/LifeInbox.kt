package com.shadow.app.life

import android.app.NotificationManager
import android.net.Uri
import androidx.room.withTransaction
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import com.shadow.life.SyncScheduler
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

internal enum class ReadReceipt { Waiting, Failed }
internal data class LifeNotice(
    val id: String, val title: String, val body: String, val scheduled: String,
    val isRead: Boolean, val libraryId: String?, val receipt: ReadReceipt? = null, val commandId: String? = null,
)
internal data class LifeNoticePage(val items: List<LifeNotice>, val next: String?)

private val inboxTime = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")
internal fun lifeNoticePage(json: JSONObject): LifeNoticePage {
    val items = json.getJSONArray("items")
    val rows = (0 until items.length()).map { index ->
        val row = items.getJSONObject(index)
        val target = row.optJSONObject("target")
        val libraryId = target?.takeIf { it.optString("kind") == "library_item" }?.optString("id")
            ?.let { id -> LifeLibraryLink.parse(Uri.Builder().scheme("shadow").authority("life").appendPath("library").appendPath(id).build())?.id }
        val time = row.getString("scheduled_at")
        val displayTime = runCatching { Instant.parse(time).atZone(ZoneId.systemDefault()).format(inboxTime) }.getOrDefault(time)
        LifeNotice(row.getString("id"), row.getString("title"), row.getString("body"), displayTime,
            row.getString("read_state") == "read", libraryId)
    }
    return LifeNoticePage(rows, if (json.isNull("next_cursor")) null else json.getString("next_cursor").takeIf { it.isNotBlank() })
}

internal interface LifeNoticeStore {
    fun active(): ProductSession?
    suspend fun page(owner: ProductSession, cursor: String?): LifeNoticePage
    suspend fun markRead(owner: ProductSession, item: String): String
    fun observe(owner: ProductSession, commandId: String): Flow<String?>
}

private const val noticePrefix = "cmd_shadow_read_"
private fun readKey(session: ProductSession, id: String): String {
    val scope = listOf(session.apiBase, session.accountId, session.subjectId, id).joinToString("\u0000")
    val hash = MessageDigest.getInstance("SHA-256").digest(scope.toByteArray()).take(16).joinToString("") { "%02x".format(it) }
    return noticePrefix + hash
}

internal class AndroidLifeNoticeStore(private val app: ShadowApp) : LifeNoticeStore {
    override fun active() = app.sessions.active()
    override suspend fun page(owner: ProductSession, cursor: String?): LifeNoticePage = withContext(Dispatchers.IO) {
        val path = "/api/notifications?limit=50" + (cursor?.let { "&cursor=" + Uri.encode(it) } ?: "")
        val page = readLifeApi(app, owner, path) { lifeNoticePage(it.readLifeJson()) }
        val receipts = mutableMapOf<String, Pair<String, ReadReceipt>>()
        app.database.query(
            "SELECT commandId, state FROM pending_commands WHERE accountId=? AND subjectId=? " +
                "AND capability='notifications.update' AND commandId GLOB 'cmd_shadow_read_*' AND state!='committed'",
            arrayOf(owner.accountId, owner.subjectId),
        ).use { rows ->
            while (rows.moveToNext()) {
                val key = rows.getString(0).substringBeforeLast('_')
                receipts[key] = rows.getString(0) to if (rows.getString(1) in setOf("failed", "blocked")) ReadReceipt.Failed else ReadReceipt.Waiting
            }
        }
        app.checkLifeAccount(owner)
        page.copy(items = page.items.map { row ->
            val receipt = if (row.isRead) null else receipts[readKey(owner, row.id)]
            row.copy(receipt = receipt?.second, commandId = receipt?.first)
        })
    }

    override suspend fun markRead(owner: ProductSession, item: String) = withContext(Dispatchers.IO) {
        app.checkLifeAccount(owner)
        val key = readKey(owner, item)
        val commandId = app.database.withTransaction {
            val previous = app.database.query(
                "SELECT commandId, state FROM pending_commands WHERE accountId=? AND subjectId=? AND capability='notifications.update' " +
                    "AND commandId GLOB ? AND state!='committed' ORDER BY createdAt DESC LIMIT 1",
                arrayOf(owner.accountId, owner.subjectId, key + "_*"),
            ).use { rows -> if (rows.moveToFirst()) rows.getString(0) to rows.getString(1) else null }
            if (previous == null) {
                val id = key + "_" + UUID.randomUUID().toString().replace("-", "")
                val capability = "notifications.update"
                val payload = JSONObject().put("protocol", "shadow.command").put("command_id", id).put("capability", capability)
                    .put("input", JSONObject().put("notification_id", item).put("action", "mark_read"))
                app.queue.enqueueCommand(owner, id, capability, payload.toString())
                id
            } else {
                if (previous.second in setOf("failed", "blocked")) app.database.commands().setCommandState(previous.first, "unknown")
                previous.first
            }
        }
        runCatching { SyncScheduler.schedule(app, owner.accountId) }
        app.checkLifeAccount(owner)
        runCatching { app.getSystemService(NotificationManager::class.java).cancel(item.hashCode()) }
        commandId
    }

    override fun observe(owner: ProductSession, commandId: String) =
        app.database.commands().observeCommandState(owner.accountId, owner.subjectId, commandId)
}

internal fun ProductSession?.matchesInboxOwner(expected: ProductSession) = this != null &&
    accountId == expected.accountId && subjectId == expected.subjectId && generation == expected.generation && apiBase == expected.apiBase
