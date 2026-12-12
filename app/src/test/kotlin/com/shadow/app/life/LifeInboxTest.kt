package com.shadow.app.life

import androidx.work.Configuration
import androidx.work.WorkManager
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flowOf
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LifeInboxTest {
    private val owner = ProductSession("one", "subject", "https://life.example.com", "{}")
    private fun notice(id: String) = LifeNotice(id, "提醒 " + id, "正文", "", false, NoticeDestination("library_item","library_original",null))

    private inner class Notices : LifeNoticeStore {
        var user = owner
        var fail = true
        val reads = mutableListOf<String?>()
        val marks = mutableListOf<String>()
        var gate: CompletableDeferred<Unit>? = null
        override fun active() = user
        override suspend fun page(owner: ProductSession, cursor: String?, filter: NoticeFilter): LifeNoticePage {
            reads += cursor
            gate?.await()
            return if (cursor == null) LifeNoticePage(listOf(notice("first")), "page two")
            else {
                check(!fail) { "连接中断" }
                LifeNoticePage(listOf(notice("first"), notice("second")), cursor)
            }
        }
        override suspend fun preferences(owner: ProductSession, value: InboxPreferences) = "cmd_preferences"
        override suspend fun update(owner: ProductSession, item: String, action: NoticeAction, until: java.time.Instant?): String {
            marks += item
            return "cmd_first"
        }
        override fun observe(owner: ProductSession, commandId: String) = flowOf("committed")
    }

    @Test fun pagingRetriesTheSameCursorAndDoesNotDuplicateRowsOrAcknowledgeBeforeAReceipt() = runBlocking {
        val store = Notices()
        val inbox = LifeInboxController(store, CoroutineScope(Dispatchers.Unconfined))
        inbox.open(owner.accountId)
        inbox.more()
        assertEquals(listOf("first"), inbox.state.items.map { it.id })
        assertEquals("连接中断", inbox.state.error)
        store.fail = false
        inbox.retry()
        assertEquals(listOf(null, "page two", "page two"), store.reads)
        assertEquals(listOf("first", "second"), inbox.state.items.map { it.id })
        assertNull(inbox.state.next)
        inbox.update("first", NoticeAction.Read)
        inbox.update("first", NoticeAction.Read)
        assertEquals(listOf("first"), store.marks)
        assertEquals(ReadReceipt.Waiting, inbox.state.items.first().receipt)
        assertFalse(inbox.state.items.first().isRead)
        inbox.observeUpdate(owner, "first", "cmd_first")
        assertTrue(inbox.state.items.first().isRead)
        var reference: Pair<String, String>? = null
        inbox.openTarget(inbox.state.items.first()) { target, account -> reference = target.id to account.accountId }
        assertEquals("library_original" to owner.accountId, reference)
    }

    @Test fun aSlowLocalWriteLeavesOtherRowsInteractiveAndKeepsPaginationOnReturn() = runBlocking {
        val firstWrite = CompletableDeferred<Unit>()
        val launched = mutableListOf<String>()
        val inbox = LifeInboxController(object : LifeNoticeStore {
            override fun active() = owner
            override suspend fun page(owner: ProductSession, cursor: String?, filter: NoticeFilter) =
                if (cursor == null) LifeNoticePage(listOf(notice("first")), "next")
                else LifeNoticePage(listOf(notice("second")), null)
            override suspend fun update(owner: ProductSession, item: String, action: NoticeAction, until: java.time.Instant?): String {
                launched += item
                if (item == "first") firstWrite.await()
                return "command_$item"
            }
            override suspend fun preferences(owner: ProductSession, value: InboxPreferences) = "preferences"
            override fun observe(owner: ProductSession, commandId: String) = flowOf("committed")
        }, CoroutineScope(Dispatchers.Unconfined))
        inbox.open(owner.accountId)
        inbox.more()
        inbox.update("first", NoticeAction.Read)
        inbox.update("first", NoticeAction.Read)
        inbox.update("second", NoticeAction.Read)
        assertEquals(listOf("first", "second"), launched)
        assertFalse(inbox.state.busy)
        assertEquals(setOf("first"), inbox.state.savingRows)
        inbox.open(owner.accountId)
        assertEquals(listOf("first", "second"), inbox.state.items.map { it.id })
        assertEquals(ReadReceipt.Waiting, inbox.state.items.last().receipt)
        firstWrite.complete(Unit)
        assertTrue(inbox.state.savingRows.isEmpty())
        assertTrue(inbox.state.items.all { it.receipt == ReadReceipt.Waiting })
    }

    @Test fun wrongAccountAndAnAccountChangeDuringAReadReturnNoRowsOrActions() {
        val store = Notices()
        val inbox = LifeInboxController(store, CoroutineScope(Dispatchers.Unconfined))
        inbox.open("other")
        assertTrue(inbox.state.wrongOwner)
        assertTrue(store.reads.isEmpty())
        inbox.open(owner.accountId, "remapped-subject")
        assertTrue(inbox.state.wrongOwner)
        assertTrue(store.reads.isEmpty())
        store.gate = CompletableDeferred()
        inbox.open(null)
        store.user = owner.copy(subjectId = "new-user", generation = 7)
        store.gate!!.complete(Unit)
        assertTrue(inbox.state.wrongOwner)
        assertTrue(inbox.state.items.isEmpty())
        inbox.update("first", NoticeAction.Read)
        assertTrue(store.marks.isEmpty())
        store.gate = null
        inbox.open(null)
        store.user = owner
        inbox.update("first", NoticeAction.Read)
        assertTrue(store.marks.isEmpty())
        assertTrue(inbox.state.items.isEmpty())
    }

    @Test fun parsesOriginalFieldsAndOnlyOpensValidLibraryTargets() {
        val item = JSONObject().put("id", "notice_a").put("title", "资料处理提醒").put("body", "请检查资料")
            .put("read_state", "unread").put("scheduled_at", "2026-01-05T10:00:00Z")
            .put("target", JSONObject().put("kind", "library_item").put("id", "library_article"))
        val root = JSONObject().put("next_cursor", "a&b").put("items", org.json.JSONArray().put(item))
        val original = lifeNoticePage(root)
        assertEquals("library_article", original.items.single().target?.id)
        assertEquals("a&b", original.next)
        item.getJSONObject("target").put("id", "../library_2")
        assertNull(lifeNoticePage(root).items.single().target?.id)
        item.put("read_state", "read")
        assertTrue(lifeNoticePage(root).items.single().isRead)
    }

    @Test fun financialTargetsKeepTheExactRecordAndMonthAndSettingsRoundTripServerClockValues() {
        val target = JSONObject().put("kind","recurring_occurrence").put("id","occurrence_first").put("on","2024-02-29")
        val item = JSONObject().put("id","notice_first").put("title","本月账单").put("body","").put("read_state","read")
            .put("scheduled_at","2024-02-29T00:00:00Z").put("target",target)
        val json = JSONObject().put("items",org.json.JSONArray().put(item)).put("preferences",
            JSONObject().put("enabled",true).put("quiet_start","22:30:00").put("quiet_end","07:30:00").put("time_zone","Asia/Shanghai"))
        val page = lifeNoticePage(json)
        val context = RuntimeEnvironment.getApplication()
        var intent = page.items.single().target!!.intent(context,owner)
        assertEquals("Occurrences",intent.getStringExtra("section"))
        assertEquals("occurrence_first",intent.getStringExtra("id"))
        assertEquals("2024-02-29",intent.getStringExtra("date"))
        target.put("kind","use_cycle").put("id","cycle_first")
        intent = lifeNoticePage(json).items.single().target!!.intent(context,owner)
        assertEquals("Consumables",intent.getStringExtra("section"))
        assertEquals(owner.subjectId,intent.getStringExtra("subject"))
        target.put("on","2024-02-30")
        assertNull(lifeNoticePage(json).items.single().target)
        val prefs = page.preferences!!
        val input = prefs.copy(enabled=false).input()
        assertEquals("22:30",input.getString("quiet_start"))
        assertEquals("07:30",input.getString("quiet_end"))
        assertEquals("Asia/Shanghai",input.getString("time_zone"))
        assertFalse(input.getBoolean("enabled"))
        assertTrue(runCatching { prefs.copy(start="25:11").input() }.isFailure)
    }

    @Test fun snoozeAndDismissOnlyChangeRowsAfterTheRecordedCommandCommits() = runBlocking {
        val inbox = LifeInboxController(Notices(), CoroutineScope(Dispatchers.Unconfined))
        inbox.open(owner.accountId)
        inbox.update("first", NoticeAction.Snooze)
        assertFalse(inbox.state.items.single().snoozed)
        inbox.observeUpdate(owner,"first","cmd_first")
        assertTrue(inbox.state.items.single().snoozed)
        inbox.update("first", NoticeAction.Dismiss)
        assertEquals(1,inbox.state.items.size)
        inbox.observeUpdate(owner,"first","cmd_first")
        assertTrue(inbox.state.items.isEmpty())
    }

    @Test
    @Config(application = ShadowApp::class, instrumentedPackages = ["androidx.security.crypto", "com.shadow.life"],
        shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class, JournalTestKeys::class])
    fun accountBoundReadCommandsAreEncryptedDeduplicatedAndRetriedUnderTheirOriginalIds() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        if (!WorkManager.isInitialized()) WorkManager.initialize(app, Configuration.Builder().build())
        app.sessions.save(owner)
        app.sessions.activate(owner.accountId)
        val store = AndroidLifeNoticeStore(app)
        val id = store.update(owner, "notice_reminder", NoticeAction.Read)
        assertEquals(id, store.update(owner, "notice_reminder", NoticeAction.Read))
        val dao = app.database.commands()
        val row = withContext(Dispatchers.IO) { dao.command(id)!! }
        assertTrue(row.body.startsWith("slq1."))
        val input = JSONObject(app.queue.commandBody(row)).getJSONObject("input")
        assertEquals("notice_reminder", input.getString("notification_id"))
        assertEquals("mark_read", input.getString("action"))
        withContext(Dispatchers.IO) { dao.setCommandState(id, "failed", "permission") }
        assertEquals(id, store.update(owner, "notice_reminder", NoticeAction.Read))
        assertEquals("unknown", withContext(Dispatchers.IO) { dao.command(id)?.state })
        val snooze = store.update(owner,"notice_second",NoticeAction.Snooze)
        val snoozedInput = withContext(Dispatchers.IO) { JSONObject(app.queue.commandBody(dao.command(snooze)!!)).getJSONObject("input") }
        assertTrue(java.time.Instant.parse(snoozedInput.getString("snoozed_until")).isAfter(java.time.Instant.now()))
        assertEquals(snooze,store.update(owner,"notice_second",NoticeAction.Snooze))
        assertTrue(runCatching { store.update(owner,"notice_second",NoticeAction.Dismiss) }.isFailure)
        val future = java.time.Instant.now().plusSeconds(86400)
        val custom = store.update(owner, "notice_custom", NoticeAction.Snooze, future)
        val body = withContext(Dispatchers.IO) { JSONObject(app.queue.commandBody(dao.command(custom)!!)).getJSONObject("input") }
        assertEquals(future.toString(), body.getString("snoozed_until"))
        assertTrue(runCatching { store.update(owner, "notice_old", NoticeAction.Snooze, java.time.Instant.EPOCH) }.isFailure)
        val prefs = InboxPreferences(true,"22:00","07:00","Asia/Shanghai")
        val prefsId = store.preferences(owner,prefs)
        assertEquals(prefsId,store.preferences(owner,prefs))
        val prefsRow = withContext(Dispatchers.IO) { dao.command(prefsId)!! }
        assertEquals("notifications.set_preferences",prefsRow.capability)
        assertEquals(prefs,InboxPreferences.parse(JSONObject(app.queue.commandBody(prefsRow)).getJSONObject("input")))
        val other = owner.copy(accountId = "other")
        app.sessions.save(other)
        app.sessions.activate(other.accountId)
        assertTrue(runCatching { store.update(owner, "notice_reminder", NoticeAction.Read) }.isFailure)
        assertNotEquals(id, store.update(other, "notice_reminder", NoticeAction.Read))
    }
}
