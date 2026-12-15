package com.shadow.app.life

import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.ShadowApp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.time.Duration
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ShadowApp::class, instrumentedPackages = ["androidx.security.crypto","com.shadow.life"],
    shadows = [TestLifeMasterKeys::class,TestLifeEncryptedPreferences::class,JournalTestKeys::class])
class LifeMoneyCorrectionTest {
    @Test fun yuanCorrectionsPadIntegersAndPreserveUnchangedHistoricalPrecision() {
        val record = MoneyCorrectionRecord.read(fixture().also {
            it.getJSONObject("money_entry").put("currency","CNY")
        }, eid)
        val draft = record.fields + mapOf("reason" to "核对", "note" to "改备注")
        assertEquals("12.3405", record.correct(draft).input.getString("amount"))
        assertEquals("100.00", record.correct(draft + ("amount" to "100")).input.getString("amount"))
        assertTrue(runCatching { record.correct(draft + ("amount" to "100.001")) }.isFailure)
    }

    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as ShadowApp
    private val rid = "record_corrected"
    private val eid = "money_corrected"
    private fun fixture() = JSONObject("""{"kind":"record","record_id":"record_corrected","revision":7,"state":"confirmed",
        "occurred_on":"2026-03-01","occurred_at":null,"time_zone":"UTC","note":"购买备注",
        "money_entry":{"id":"money_corrected","record_id":"record_corrected","revision":3,"entry_type":"expense",
        "occurred_on":"2026-03-02","occurred_at":"2026-03-02T02:00:33.012Z","time_zone":"Asia/Shanghai","currency":"USD",
        "source_scale":4,"amount":"12.340500","payment_method":"cash","category":null,"counterparty":"原交易方","note":"支付备注"}}""")
    private fun receipt(command: String) = JSONObject().put("protocol","shadow.execution-result").put("command_id",command)
        .put("capability",MONEY_CORRECTION).put("status","committed").put("actual_values",JSONObject().put("record_id",rid)
            .put("money_entry_id",eid).put("revision",8)).put("resources",JSONArray()
            .put(JSONObject().put("type","consumption_record").put("id",rid).put("revision",8))
            .put(JSONObject().put("type","money_entry").put("id",eid).put("revision",4)))

    @Test fun partialPaymentPatchPreservesOriginalScaleClockAndUneditedMetadata() {
        val record = MoneyCorrectionRecord.read(fixture(),eid)
        val change = record.correct(record.fields + mapOf("reason" to "核对", "category" to "出行","note" to "")).input
        assertEquals(rid,change.getString("record_id"))
        assertEquals(7,change.getInt("expected_revision"))
        assertEquals("12.3405",change.getString("amount"))
        assertEquals("USD",change.getString("currency"))
        assertEquals("2026-03-02",change.getString("occurred_on"))
        assertEquals("Asia/Shanghai",change.getString("time_zone"))
        assertEquals("出行",change.getString("category"))
        assertEquals("""["note"]""",change.getJSONArray("clear_fields").toString())
        for (key in listOf("counterparty","payment_method","occurred_at")) assertFalse(change.has(key))
        val precise = fixture().also { it.getJSONObject("money_entry").put("source_scale",6).put("amount","12.123450") }
        assertEquals("12.123450",MoneyCorrectionRecord.read(precise,rid).fields["amount"])
        val lossy = fixture().also { it.getJSONObject("money_entry").put("amount","12.34") }
        assertTrue(runCatching { MoneyCorrectionRecord.read(lossy,rid) }.isFailure)
        assertTrue(runCatching { MoneyCorrectionRecord.read(fixture(),"record_different") }.isFailure)
        assertTrue(runCatching { MoneyCorrectionRecord.read(fixture().put("state","voided"),rid) }.isFailure)
    }

    @Test fun dateAndRefundChangesAreExplicitAndNeverMoveOrRoundByAccident() {
        val json = fixture().put("related_records",JSONArray().put(JSONObject().put("kind","money_entry").put("domain","money")))
        val base = MoneyCorrectionRecord.read(json,rid)
        val draft = base.fields + mapOf("reason" to "交易小票","date" to "2026-03-03")
        assertTrue(runCatching { base.correct(draft) }.isFailure)
        assertEquals("2026-03-03T02:00:33.012Z",base.correct(draft + ("move_time" to "yes")).input.getString("occurred_at"))
        assertEquals("""["occurred_at"]""",base.correct(draft + ("time" to "")).input.getJSONArray("clear_fields").toString())
        assertTrue(runCatching { base.correct(draft + mapOf("time" to "", "currency" to "EUR")) }.isFailure)
        assertTrue(runCatching { base.correct(draft + mapOf("time" to "", "amount" to "1.0000001")) }.isFailure)
        assertTrue(runCatching { base.correct(base.fields + ("reason" to "说明")) }.isFailure)
        val dst = fixture().also { it.getJSONObject("money_entry").put("time_zone","America/New_York").put("occurred_on","2026-03-01") }
        val winter = MoneyCorrectionRecord.read(dst,eid)
        assertTrue(runCatching { winter.correct(winter.fields + mapOf("reason" to "日期","date" to "2026-03-08","time" to "02:30")) }.isFailure)
    }

    @Test fun aReceiptMustNameBothMatchingVersionsAndExactRecords() {
        val base = MoneyCorrectionRecord.read(fixture(),eid)
        assertEquals(8 to 4,base.confirmedRevision(receipt("cmd_one"),"cmd_one"))
        assertTrue(runCatching { base.confirmedRevision(receipt("cmd_other"),"cmd_one") }.isFailure)
        val wrong = receipt("cmd_one").also { it.getJSONArray("resources").getJSONObject(1).put("id","money_elsewhere") }
        assertTrue(runCatching { base.confirmedRevision(wrong,"cmd_one") }.isFailure)
        val stale = receipt("cmd_one").also { it.getJSONArray("resources").getJSONObject(1).put("revision",3) }
        assertTrue(runCatching { base.confirmedRevision(stale,"cmd_one") }.isFailure)
    }

    private fun awaitText(label: String) {
        val deadline = System.nanoTime() + 10_000_000_000L
        do {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            if (compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()) return
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)
        fail("缺少 $label " + compose.onRoot().printToString())
    }

    @Test fun correctionRestoresOneDurableCommandAndReadsTheOriginalEntryUnderTheSameIdentity() {
        val response = AtomicReference(fixture().toString())
        ServerSocket(0,4,InetAddress.getByName("127.0.0.1")).use { server ->
            val worker = thread(isDaemon = true) {
                while (!server.isClosed) try {
                    server.accept().use { client ->
                        val reader = client.getInputStream().bufferedReader()
                        val request = reader.readLine().orEmpty()
                        while (!reader.readLine().isNullOrEmpty()) Unit
                        val ok = request.startsWith("GET /api/life/records/$eid?sections=money ")
                        val bytes = (if (ok) response.get() else "{}").toByteArray()
                        client.getOutputStream().apply {
                            write("HTTP/1.1 ${if (ok) "200 OK" else "404 Not Found"}\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(bytes); flush()
                        }
                    }
                } catch (closed: SocketException) { if (!server.isClosed) throw closed }
            }
            val owner = testLifeSession(app,"money-edit").copy(apiBase = "http://127.0.0.1:${server.localPort}")
            app.sessions.save(owner)
            val store = AndroidLifeJournalStore(app)
            runBlocking { store.submissions(owner).first() }
            ActivityScenario.launch<LifeMoneyCorrectionActivity>(LifeMoneyCorrectionActivity.intent(app,owner,eid)).use { scenario ->
                awaitText("原币金额")
                compose.onNodeWithText("原币金额").performTextReplacement("13.012345")
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("更正原因"))
                compose.onNodeWithText("更正原因").performTextInput("核对小票")
                scenario.recreate()
                val deadline = System.nanoTime() + 10_000_000_000L
                while (compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty() && System.nanoTime() < deadline) {
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)); Thread.sleep(10)
                }
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("保存更正"))
                compose.onNodeWithText("保存更正").performClick()
                awaitText("重新同步")
                scenario.recreate()
                awaitText("重新同步")
                val command = runBlocking { app.database.commands().command(store.submissions(owner).first().single().commandId)!! }
                val input = JSONObject(app.queue.commandBody(command)).getJSONObject("input")
                assertEquals("13.012345",input.getString("amount"))
                assertEquals(7,input.getInt("expected_revision"))
                val confirmed = fixture().put("revision",8).also { it.getJSONObject("money_entry")
                    .put("revision",4).put("amount","13.012345").put("source_scale",6) }
                response.set(confirmed.toString())
                runBlocking { app.queue.commit(command,receipt(command.commandId).toString()) }
                awaitText("USD 13.012345")
                testLifeSession(app,"new-money-user")
                scenario.recreate()
                awaitText("生活账号已切换，请从当前账本重新打开。")
                compose.onNodeWithText("USD 13.012345").assertDoesNotExist()
            }
            server.close()
            worker.join(1000)
        }
    }
}
