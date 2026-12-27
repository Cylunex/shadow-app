package com.shadow.app.life

import com.shadow.app.bestEffort
import android.app.NotificationManager
import android.content.Context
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
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

internal enum class ReadReceipt { Waiting, Failed }
internal enum class NoticeAction(val wire: String, val label: String) {
    Read("mark_read", "标为已读"), Unread("mark_unread", "标为未读"), Snooze("snooze", "推迟一小时"), Dismiss("dismiss", "忽略提醒")
}

internal data class NoticeDestination(val kind: String, val id: String, val date: LocalDate?) {
    fun intent(context: Context, owner: ProductSession) = when (kind) {
        "library_item" -> LifeReferenceActivity.forAccount(context, id, owner.accountId, owner.subjectId)
        "recurring_occurrence" -> LifeFinanceActivity.intent(context, owner, LifeFinanceSection.Occurrences, id, date)
        "use_cycle" -> LifeFinanceActivity.intent(context, owner, LifeFinanceSection.Consumables, id, date)
        else -> error("未知提醒类型")
    }
    val label get() = when(kind) { "library_item" -> "查看资料"; "use_cycle" -> "查看耗材"; else -> "查看周期账单" }
}

internal fun noticeDestination(json: JSONObject?): NoticeDestination? {
    json ?: return null
    val kind = json.optString("kind")
    val id = json.optString("id")
    if (kind == "library_item") {
        val uri = Uri.Builder().scheme("shadow").authority("life").appendPath("library").appendPath(id).build()
        if (LifeLibraryLink.parse(uri) == null) return null
    } else if (kind !in setOf("recurring_occurrence","use_cycle") || !id.matches(Regex("[a-z][a-z0-9_]{7,127}"))) return null
    val date = if (json.isNull("on")) null else runCatching { LocalDate.parse(json.getString("on")) }.getOrNull() ?: return null
    return NoticeDestination(kind, id, date)
}

internal data class InboxPreferences(val enabled: Boolean, val start: String?, val end: String?, val zone: String) {
    fun input() = JSONObject().put("enabled", enabled).put("time_zone", ZoneId.of(zone).id).apply {
        require((start == null) == (end == null)) { "请同时填写静默开始和结束时间。" }
        if (start != null && end != null) {
            val clock = Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]")
            require(clock.matches(start) && clock.matches(end)) { "静默时间使用 24 小时制，如 22:30。" }
            put("quiet_start", start).put("quiet_end", end)
        }
    }
    companion object {
        fun parse(json: JSONObject) = InboxPreferences(json.getBoolean("enabled"),
            if(json.isNull("quiet_start")) null else json.getString("quiet_start").take(5),
            if(json.isNull("quiet_end")) null else json.getString("quiet_end").take(5),
            if(json.optInt("revision", -1) == 0 && json.isNull("quiet_start")) ZoneId.systemDefault().id else json.getString("time_zone"))
    }
}

internal enum class NoticeRead(val label: String, val wire: String?) {
    All("全部提醒", null), Unread("未读", "unread"), Read("已读", "read")
}
internal enum class NoticeTiming(val label: String, val wire: String?) {
    All("全部时间", null), Due("已到时间", "due"), Later("稍后提醒", "later")
}
internal data class NoticeFilter(val read: NoticeRead = NoticeRead.All, val timing: NoticeTiming = NoticeTiming.All) {
    fun path(cursor: String?) = buildString {
        append("/api/notifications?limit=20")
        read.wire?.let { append("&read_state=").append(it) }
        timing.wire?.let { append("&timing=").append(it) }
        cursor?.let { append("&cursor=").append(Uri.encode(it)) }
    }
    fun acceptsRead(isRead: Boolean) = read == NoticeRead.All || (read == NoticeRead.Read) == isRead
}

internal fun noticePresets(now: Instant, zone: ZoneId): Map<String,Instant> {
    val today = now.atZone(zone).toLocalDate()
    return buildMap {
        noticeTime(today.toString(), "20:00", zone, now)?.let { put("今晚 20:00", it) }
        noticeTime(today.plusDays(1).toString(), "09:00", zone, now)?.let { put("明天 09:00", it) }
    }
}

internal fun noticeTime(day: String, time: String, zone: ZoneId, now: Instant): Instant? = runCatching {
    val local = LocalDate.parse(day).atTime(LocalTime.parse(time))
    val zoned = local.atZone(zone)
    require(zoned.toLocalDateTime() == local)
    zoned.toInstant().takeIf { it > now }
}.getOrNull()

internal data class InboxPending(val id: String, val receipt: ReadReceipt, val input: JSONObject)
internal data class LifeNotice(
    val id: String, val title: String, val body: String, val scheduled: String,
    val isRead: Boolean, val target: NoticeDestination?, val receipt: ReadReceipt? = null, val commandId: String? = null,
    val action: NoticeAction = NoticeAction.Read, val snoozed: Boolean = false, val day: LocalDate? = null,
    val snoozeUntil: Instant? = null,
)
internal data class LifeNoticePage(val items: List<LifeNotice>, val next: String?,
    val preferences: InboxPreferences? = null, val preferencePending: InboxPending? = null)

internal val inboxTime = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")
internal fun lifeNoticePage(json: JSONObject): LifeNoticePage {
    val items = json.getJSONArray("items")
    val rows = (0 until items.length()).map { index ->
        val row = items.getJSONObject(index)
        val target = noticeDestination(row.optJSONObject("target"))
        val snoozed = row.optString("state") == "snoozed" || row.optString("delivery_state") == "snoozed"
        val until = if (snoozed) row.reviewText("snoozed_until")?.let(Instant::parse) else null
        val time = until?.toString() ?: row.getString("scheduled_at")
        val local = runCatching { Instant.parse(time).atZone(ZoneId.systemDefault()) }.getOrNull()
        val displayTime = local?.format(inboxTime) ?: time
        LifeNotice(row.getString("id"), row.getString("title"), row.getString("body"), displayTime,
            row.getString("read_state") == "read", target, snoozed = snoozed, day = local?.toLocalDate(), snoozeUntil = until)
    }
    return LifeNoticePage(rows, if (json.isNull("next_cursor")) null else json.getString("next_cursor").takeIf { it.isNotBlank() },
        json.optJSONObject("preferences")?.let(InboxPreferences::parse))
}

internal interface LifeNoticeStore {
    fun active(): ProductSession?
    suspend fun page(owner: ProductSession, cursor: String?, filter: NoticeFilter = NoticeFilter()): LifeNoticePage
    suspend fun update(owner: ProductSession, item: String, action: NoticeAction, until: Instant? = null): String
    suspend fun preferences(owner: ProductSession, value: InboxPreferences): String
    fun observe(owner: ProductSession, commandId: String): Flow<String?>
}

private const val PREFERENCE_KEY = "cmd_shadow_noticeprefs"
private const val noticePrefix = "cmd_shadow_read_"
private fun readKey(session: ProductSession, id: String): String {
    val scope = listOf(session.apiBase, session.accountId, session.subjectId, id).joinToString("\u0000")
    val hash = MessageDigest.getInstance("SHA-256").digest(scope.toByteArray()).take(16).joinToString("") { "%02x".format(it) }
    return noticePrefix + hash
}

internal class AndroidLifeNoticeStore(private val app: ShadowApp) : LifeNoticeStore {
    override fun active() = app.sessions.active()
    override suspend fun page(owner: ProductSession, cursor: String?, filter: NoticeFilter): LifeNoticePage = withContext(Dispatchers.IO) {
        val path = filter.path(cursor)
        val page = readLifeApi(app, owner, path) { lifeNoticePage(it.readLifeJson()) }
        val receipts = mutableMapOf<String, InboxPending>()
        val keys = page.items.mapTo(mutableSetOf(PREFERENCE_KEY)) { readKey(owner, it.id) }
        val filters = keys.joinToString(" OR ") { "commandId GLOB ?" }
        val arguments = listOf(owner.accountId, owner.subjectId) + keys.map { it + "_*" }
        val seen = mutableSetOf<String>()
        app.database.query(
            "SELECT commandId, state FROM pending_commands WHERE accountId=? AND subjectId=? " +
                "AND capability IN ('notifications.update','notifications.set_preferences') AND ($filters) ORDER BY createdAt DESC, rowid DESC",
            arguments.toTypedArray(),
        ).use { rows ->
            while (rows.moveToNext()) {
                val id = rows.getString(0)
                val key = id.substringBeforeLast('_')
                if (!seen.add(key) || rows.getString(1) == "committed") continue
                val command = app.database.commands().command(id) ?: continue
                val receipt = if (rows.getString(1) in setOf("failed","blocked")) ReadReceipt.Failed else ReadReceipt.Waiting
                receipts[key] = InboxPending(id, receipt, JSONObject(app.queue.commandBody(command)).getJSONObject("input"))
            }
        }
        app.checkLifeAccount(owner)
        page.copy(preferencePending = receipts[PREFERENCE_KEY], items = page.items.map { row ->
            val pending = receipts[readKey(owner, row.id)]
            val action = NoticeAction.entries.find { it.wire == pending?.input?.optString("action") }
            if (pending == null || action == null) row else row.copy(receipt = pending.receipt, commandId = pending.id, action = action,
                snoozeUntil = pending.input.reviewText("snoozed_until")?.let(Instant::parse) ?: row.snoozeUntil)
        })
    }

    override suspend fun update(owner: ProductSession, item: String, action: NoticeAction, until: Instant?): String {
        val input = JSONObject().put("notification_id", item).put("action", action.wire)
        require(until == null || action == NoticeAction.Snooze && until > Instant.now())
        if (action == NoticeAction.Snooze) input.put("snoozed_until", (until ?: Instant.now().plusSeconds(3600)).toString())
        val id = enqueue(owner, readKey(owner, item), "notifications.update", input)
        if (action != NoticeAction.Unread) app.getSystemService(NotificationManager::class.java).cancel(com.shadow.life.NotificationSyncScheduler.reminderTag(owner.accountId, item), 0)
        return id
    }

    override suspend fun preferences(owner: ProductSession, value: InboxPreferences) =
        enqueue(owner, PREFERENCE_KEY, "notifications.set_preferences", value.input())

    private suspend fun enqueue(owner: ProductSession, key: String, capability: String, input: JSONObject) = withContext(Dispatchers.IO) {
        app.checkLifeAccount(owner)
        val commandId = app.database.withTransaction {
            val previous = app.database.query(
                "SELECT commandId, state FROM pending_commands WHERE accountId=? AND subjectId=? AND capability=? " +
                    "AND commandId GLOB ? ORDER BY createdAt DESC, rowid DESC LIMIT 1",
                arrayOf(owner.accountId, owner.subjectId, capability, key + "_*"),
            ).use { rows -> if (rows.moveToFirst()) rows.getString(0) to rows.getString(1) else null }
            val row = previous?.takeUnless { it.second == "committed" }?.first?.let { app.database.commands().command(it) }
            val pending = row?.let { JSONObject(app.queue.commandBody(it)).getJSONObject("input") }
            val expired = row?.state == "blocked" && row.failureReason == "validation" &&
                pending?.optString("action") == NoticeAction.Snooze.wire &&
                !Instant.parse(pending.getString("snoozed_until")).isAfter(Instant.now())
            if (previous == null || previous.second == "committed" || expired) {
                val id = key + "_" + UUID.randomUUID().toString().replace("-", "")
                app.queue.enqueueCommand(owner, id, capability, JournalCommand(capability,input).envelope(id).toString())
                id
            } else {
                requireNotNull(pending)
                check(if (capability == "notifications.update") pending.getString("action") == input.getString("action")
                    else InboxPreferences.parse(pending) == InboxPreferences.parse(input)) { "上一项提醒更改仍在同步。" }
                if (previous.second in setOf("failed", "blocked")) app.database.commands().setCommandState(previous.first, "unknown")
                previous.first
            }
        }
        bestEffort("Schedule inbox sync") { SyncScheduler.schedule(app, owner.accountId) }
        app.checkLifeAccount(owner)
        commandId
    }

    override fun observe(owner: ProductSession, commandId: String) =
        LifeQueueReceipts.observe(setOf(commandId), app.database.commands().observeCommandState(owner.accountId, owner.subjectId, commandId))
}

internal fun ProductSession?.matchesInboxOwner(expected: ProductSession) = this != null &&
    accountId == expected.accountId && subjectId == expected.subjectId && generation == expected.generation && apiBase == expected.apiBase
