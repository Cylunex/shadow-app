package com.shadow.app.life

import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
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
@Config(sdk=[34],application=ShadowApp::class,instrumentedPackages=["androidx.security.crypto","com.shadow.life"],
    shadows=[TestLifeMasterKeys::class,TestLifeEncryptedPreferences::class,JournalTestKeys::class])
class LifeAfterSaleTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as ShadowApp
    private val caseId = "returncase_original"
    private val item = "item_original"
    private val parent = "record_original"
    private fun record() = JSONObject("""{"id":"returncase_original","purchase_item_id":"item_original","record_id":"record_original","name":"入耳耳机",
        "revision":2,"currency":"USD","expected_amount":"12.123450","received":"5.000000","remaining":"7.123450","returned_on":null,"note":"原备注",
        "refunds":[{"refund_entry_id":"money_refund_one","amount":"8.000000","allocated":"5.000000","available":"6.000000"}],
        "inactive_allocations":[{"refund_entry_id":"money_previous","allocated":"2.000000"}]}""")
    private fun page(row: JSONObject) = JSONObject().put("items",JSONArray().put(row)).put("next_offset",JSONObject.NULL)
        .put("history",JSONArray().put(JSONObject().put("revision",row.getInt("revision")).put("recorded_at","2026-11-29T01:02:03.000Z")))
        .put("next_history_before_revision",JSONObject.NULL)
    private fun ack(id: String) = JSONObject().put("protocol","shadow.execution-result").put("capability",AFTER_SALE_SAVE).put("status","committed")
        .put("command_id",id).put("actual_values",JSONObject().put("case_id",caseId).put("revision",3))
        .put("resources",JSONArray().put(JSONObject().put("id",caseId).put("type","return_case").put("revision",3)))

    @Test fun metadataPatchPreservesInvisibleRefundsAndAllocatesOnlyTheSelectedMoney() {
        val base = AfterSaleCase(record())
        assertEquals("部分到账",base.progress)
        val reduced = record().also { it.getJSONArray("refunds").getJSONObject(0).put("available","3.00") }
        assertEquals("分摊待核对",AfterSaleCase(reduced).progress)
        val form = afterSaleDraft(base.product,base).put("note","新备注")
        val metadata = afterSaleCommand(form,base).input
        assertEquals(0,metadata.getJSONArray("allocation_changes").length())
        assertFalse(metadata.has("allocations"))
        assertEquals("12.123450",metadata.getString("expected_amount"))
        form.getJSONObject("changes").put("money_refund_one","6.000001")
        assertTrue(runCatching { afterSaleCommand(form,base) }.isFailure)
        form.getJSONObject("changes").put("money_refund_one","")
        assertEquals("0",afterSaleCommand(form,base).input.getJSONArray("allocation_changes").getJSONObject(0).getString("amount"))
        form.getJSONObject("changes").put("money_previous","1")
        assertTrue(runCatching { afterSaleCommand(form,base) }.isFailure)
        form.put("revision",1)
        assertTrue(runCatching { afterSaleCommand(form,base) }.isFailure)
    }
    @Test fun verifiesExactIdParentAndReceiptAndNeverFillsHistoryWithGuessedChanges() {
        val row = record()
        val detail = AfterSaleDetail.read(page(row),caseId,item,parent)
        assertEquals(listOf(2),detail.history.map { it.revision })
        assertTrue(runCatching { AfterSaleDetail.read(page(row),caseId,"item_other",parent) }.isFailure)
        assertTrue(runCatching { AfterSaleDetail.read(page(row),"returncase_other",item,parent) }.isFailure)
        assertTrue(runCatching { AfterSaleDetail.read(page(row),caseId,item,parent,2) }.isFailure)
        val form = afterSaleDraft(detail.case.product,detail.case)
        assertEquals(caseId to 3, afterSaleAck(ack("cmd_one"),"cmd_one",form))
        assertTrue(runCatching { afterSaleAck(ack("cmd_two"),"cmd_one",form) }.isFailure)
        val wrong = ack("cmd_one").also { it.getJSONArray("resources").getJSONObject(0).put("id","returncase_other") }
        assertTrue(runCatching { afterSaleAck(wrong,"cmd_one",form) }.isFailure)
        val fresh = afterSaleDraft(detail.case.product,null).put("expected","2.123456")
        val input = afterSaleCommand(fresh,null).input
        assertFalse(input.has("case_id")); assertFalse(input.has("allocation_changes"))
        assertEquals(item,input.getString("purchase_item_id"))
    }
    private fun awaitText(label: String) {
        val end = System.nanoTime() + 10_000_000_000L
        do {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            if (compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()) return
            Thread.sleep(10)
        } while (System.nanoTime() < end)
        fail("缺少 $label " + compose.onRoot().printToString())
    }
    @Test fun editRecreationAndReceiptStayBoundToTheOriginalAccountCaseAndProduct() {
        val body = AtomicReference(page(record()).toString())
        ServerSocket(0,4,InetAddress.getByName("127.0.0.1")).use { socket ->
            val server = thread(isDaemon = true) {
                while (!socket.isClosed) try {
                    socket.accept().use { client ->
                        val lines = client.getInputStream().bufferedReader()
                        val request = lines.readLine().orEmpty()
                        while (!lines.readLine().isNullOrEmpty()) Unit
                        val ok = request.startsWith("GET /api/money/return-cases?case_id=$caseId&limit=1 ")
                        val bytes = (if (ok) body.get() else "{}").toByteArray()
                        client.getOutputStream().apply {
                            write("HTTP/1.1 ${if (ok) "200 OK" else "404 Not Found"}\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(bytes);flush()
                        }
                    }
                } catch (closed: SocketException) { if (!socket.isClosed) throw closed }
            }
            val owner = testLifeSession(app,"case-user").copy(apiBase="http://127.0.0.1:${socket.localPort}"); app.sessions.save(owner)
            val store = AndroidLifeJournalStore(app)
            runBlocking { store.submissions(owner).first() }
            ActivityScenario.launch<LifeAfterSaleActivity>(LifeAfterSaleActivity.intent(app,owner,caseId=caseId)).use { scenario ->
                awaitText("入耳耳机")
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("编辑售后与到账分摊"))
                compose.onNodeWithText("编辑售后与到账分摊").performClick()
                awaitText("预计退款（USD）")
                compose.onNodeWithText("预计退款（USD）").performTextReplacement("16.123456")
                scenario.recreate()
                awaitText("16.123456")
                scenario.moveToState(Lifecycle.State.CREATED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                awaitText("16.123456")
                compose.onNodeWithContentDescription("返回").performClick()
                compose.onNodeWithText("放弃未保存的更改？").assertIsDisplayed()
                compose.onNodeWithText("继续编辑").performClick()
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("保存售后"))
                compose.onNodeWithText("保存售后").performClick()
                awaitText("重新同步")
                scenario.recreate()
                awaitText("重新同步")
                val queued = runBlocking { app.database.commands().command(store.submissions(owner).first().single().commandId)!! }
                val input = JSONObject(app.queue.commandBody(queued)).getJSONObject("input")
                assertEquals(caseId,input.getString("case_id"));assertEquals(item,input.getString("purchase_item_id"))
                assertEquals(0,input.getJSONArray("allocation_changes").length())
                body.set(page(record().put("revision",3).put("expected_amount","16.123456").put("remaining","11.123456")).toString())
                runBlocking { app.queue.commit(queued,ack(queued.commandId).toString()) }
                awaitText("已保存到 Life")
                testLifeSession(app,"case-user-other")
                scenario.recreate()
                awaitText("生活账号已切换，请从当前账号重新打开。")
                compose.onNodeWithText("入耳耳机").assertDoesNotExist()
            }
            socket.close();server.join(1000)
        }
    }
}
