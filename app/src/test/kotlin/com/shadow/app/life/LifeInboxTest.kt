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
    private fun notice(id: String) = LifeNotice(id, "提醒 " + id, "正文", "", false, "library_original")

    private inner class Notices : LifeNoticeStore {
        var user = owner
        var fail = true
        val reads = mutableListOf<String?>()
        val marks = mutableListOf<String>()
        var gate: CompletableDeferred<Unit>? = null
        override fun active() = user
        override suspend fun page(owner: ProductSession, cursor: String?): LifeNoticePage {
            reads += cursor
            gate?.await()
            return if (cursor == null) LifeNoticePage(listOf(notice("first")), "page two")
            else {
                check(!fail) { "连接中断" }
                LifeNoticePage(listOf(notice("first"), notice("second")), cursor)
            }
        }
        override suspend fun markRead(owner: ProductSession, item: String): String {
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
        inbox.markRead("first")
        inbox.markRead("first")
        assertEquals(listOf("first"), store.marks)
        assertEquals(ReadReceipt.Waiting, inbox.state.items.first().receipt)
        assertFalse(inbox.state.items.first().isRead)
        inbox.observeRead(owner, "first", "cmd_first")
        assertTrue(inbox.state.items.first().isRead)
        var reference: Pair<String, String>? = null
        inbox.openLibrary(inbox.state.items.first()) { id, account -> reference = id to account }
        assertEquals("library_original" to owner.accountId, reference)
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
        inbox.markRead("first")
        assertTrue(store.marks.isEmpty())
        store.gate = null
        inbox.open(null)
        store.user = owner
        inbox.markRead("first")
        assertTrue(store.marks.isEmpty())
        assertTrue(inbox.state.items.isEmpty())
    }

    @Test fun parsesOriginalFieldsAndOnlyOpensValidLibraryTargets() {
        val item = JSONObject().put("id", "notice_a").put("title", "资料处理提醒").put("body", "请检查资料")
            .put("read_state", "unread").put("scheduled_at", "2026-01-05T10:00:00Z")
            .put("target", JSONObject().put("kind", "library_item").put("id", "library_article"))
        val root = JSONObject().put("next_cursor", "a&b").put("items", org.json.JSONArray().put(item))
        val original = lifeNoticePage(root)
        assertEquals("library_article", original.items.single().libraryId)
        assertEquals("a&b", original.next)
        item.getJSONObject("target").put("id", "../library_2")
        assertNull(lifeNoticePage(root).items.single().libraryId)
        item.put("read_state", "read")
        assertTrue(lifeNoticePage(root).items.single().isRead)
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
        val id = store.markRead(owner, "notice_reminder")
        assertEquals(id, store.markRead(owner, "notice_reminder"))
        val dao = app.database.commands()
        val row = withContext(Dispatchers.IO) { dao.command(id)!! }
        assertTrue(row.body.startsWith("slq1."))
        val input = JSONObject(app.queue.commandBody(row)).getJSONObject("input")
        assertEquals("notice_reminder", input.getString("notification_id"))
        assertEquals("mark_read", input.getString("action"))
        withContext(Dispatchers.IO) { dao.setCommandState(id, "failed", "permission") }
        assertEquals(id, store.markRead(owner, "notice_reminder"))
        assertEquals("unknown", withContext(Dispatchers.IO) { dao.command(id)?.state })
        val other = owner.copy(accountId = "other")
        app.sessions.save(other)
        app.sessions.activate(other.accountId)
        assertTrue(runCatching { store.markRead(owner, "notice_reminder") }.isFailure)
        assertNotEquals(id, store.markRead(other, "notice_reminder"))
    }
}
