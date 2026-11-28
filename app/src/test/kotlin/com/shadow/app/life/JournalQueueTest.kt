package com.shadow.app.life

import androidx.work.Configuration
import androidx.work.WorkManager
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.ProductSession
import com.shadow.life.QueueCrypto
import com.shadow.life.ShadowApp
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

// Replace just the hardware key lookup. All queue encryption, authenticated body comparisons,
// SQLite transactions and lifecycle status queries run against the production classes.
@Implements(QueueCrypto::class, isInAndroidSdk = false)
class JournalTestKeys {
    @Implementation fun key(accountId: String): SecretKey =
        SecretKeySpec(MessageDigest.getInstance("SHA-256").digest(accountId.toByteArray()), "AES")
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ShadowApp::class, instrumentedPackages = ["androidx.security.crypto", "com.shadow.life"],
    shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class, JournalTestKeys::class])
class JournalQueueTest {
    @Test fun sameDraftHasOneEncryptedRowAndRetryKeepsItsOriginalIdAndOwner() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        if (!WorkManager.isInitialized()) WorkManager.initialize(app, Configuration.Builder().build())
        val store = AndroidLifeJournalStore(app)
        fun signIn(account: String): ProductSession {
            val identity = ProductSession("test|$account", account, "http://127.0.0.1:1", "{}")
            app.sessions.save(identity)
            app.sessions.activate(identity.accountId)
            return identity
        }
        val owner = signIn("one")
        val draft = JournalCommand.meal(LocalDate.parse("2026-11-21"), ZoneId.of("Asia/Shanghai"), "lunch", listOf("豆腐"), "")
        val id = journalCommandId(UUID.randomUUID().toString())
        store.enqueue(owner, id, draft)
        store.enqueue(owner, id, draft)
        val dao = app.database.commands()
        val row = withContext(Dispatchers.IO) { dao.command(id)!! }
        assertTrue(row.body.startsWith("slq1."))
        assertFalse(row.body.contains("豆腐"))
        assertEquals(draft.envelope(id).toString(), app.queue.commandBody(row))
        assertEquals(listOf(id), store.submissions(owner).first().map { it.commandId })
        assertEquals(JournalStatus.QUEUED, store.submissions(owner).first().single().status)
        assertTrue(runCatching { store.enqueue(owner, id, JournalCommand.weight(LocalDate.now(), ZoneId.of("UTC"), "70")) }.isFailure)
        withContext(Dispatchers.IO) { dao.setCommandState(id, "failed", "transport") }
        assertEquals(JournalStatus.FAILED, store.submissions(owner).first().single().status)
        store.retry(owner, id)
        assertEquals("unknown", withContext(Dispatchers.IO) { dao.command(id)?.state })
        val money = LifeMoneyInput(LocalDate.parse("2026-11-21"), "income", "12.300", "EUR").command(ZoneId.of("UTC"))
        val moneyId = journalCommandId(UUID.randomUUID().toString())
        store.enqueue(owner, moneyId, money)
        store.enqueue(owner, moneyId, money)
        val moneyReceipt = store.submission(owner, moneyId).first()
        assertEquals(JournalStatus.QUEUED, moneyReceipt?.status)
        assertTrue(moneyReceipt!!.message.contains("收支"))
        withContext(Dispatchers.IO) { dao.setCommandState(moneyId, "committed") }
        assertEquals(JournalStatus.COMMITTED, store.submission(owner, moneyId).first()?.status)
        val second = signIn("two")
        assertTrue(store.submissions(second).first().isEmpty())
        assertNull(store.submission(second, moneyId).first())
        assertTrue(runCatching { store.retry(second, id) }.isFailure)
        assertTrue(runCatching { store.enqueue(owner, journalCommandId(UUID.randomUUID().toString()), draft) }.isFailure)
    }
}
