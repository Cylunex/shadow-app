package com.shadow.app.life

import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.ShadowApp
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.nio.charset.Charset
import java.time.Duration
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=ShadowApp::class,instrumentedPackages=["androidx.security.crypto","com.shadow.life"],
    shadows=[TestLifeMasterKeys::class,TestLifeEncryptedPreferences::class,JournalTestKeys::class])
class LifeImportTest {
    @get:Rule val compose=createEmptyComposeRule()
    private val batch="import_batch_fruit"
    private val id="import_candidate_fruit"
    private fun row()=JSONObject("""{"id":"import_candidate_fruit","revision":3,"position":2,"status":"pending","proposed":{"entry_type":"expense","amount":"6.80","currency":"CNY","time_zone":"Asia/Shanghai","occurred_on":"2026-11-23","counterparty":"果园"},"warnings":[],"issues":[],"raw":{"备注":"原始行"}}""")
    private fun data(r: JSONObject)=JSONObject().put("batch",JSONObject().put("id",batch).put("total",1).put("source_name","秋季账单.csv")).put("candidates",JSONArray().put(r))
    private fun ack(command: String)=JSONObject().put("protocol","shadow.execution-result").put("capability",IMPORT_RESOLVE).put("status","committed").put("command_id",command)
        .put("resources",JSONArray().put(JSONObject().put("type","money_import_candidate").put("id",id).put("revision",4)))
        .put("actual_values",JSONObject().put("candidate_id",id).put("batch_id",batch).put("status","ignored"))
    @Test fun monthlySummaryKeepsTheCandidateParentAndRejectsAnotherMonth() {
        val period = java.time.YearMonth.of(2026, 11)
        val data = JSONObject("""{"period":"2026-11","totals":{"unconfirmed":2,"duplicates":1,"uncategorized":1,"refunds_unlinked":0},
            "batches":[],"pending_preview":[{"id":"candidate_a","batch_id":"batch_selected","source_name":"本地样本","platform":"other",
            "source_account":"default","counterparty":"超市","occurred_on":"2026-11-22","amount":"10.50","is_duplicate":true,
            "category_missing":false,"refund_unlinked":false,"needs_data":false}],"truncated":true}""")
        val summary = importMonthSummary(data, period)
        assertEquals(2, summary.unconfirmed)
        assertEquals("batch_selected", summary.pending.single().batchId)
        assertTrue(summary.pending.single().duplicate)
        assertTrue(summary.truncated)
        assertThrows(IllegalStateException::class.java) { importMonthSummary(data,period.minusMonths(1)) }
    }

    @Test fun sourceDecodingBoundsAndHashMustMatchActualUpload() {
        val bytes="商户,金额\n果园,6.80".toByteArray(Charset.forName("GB18030"))
        assertTrue(importTextContent(bytes).contains("果园"))
        assertTrue(runCatching { importBytes(ByteArrayInputStream(bytes),2) }.isFailure)
        assertTrue(runCatching { importTextContent(byteArrayOf(0,33,0,49)) }.isFailure)
        val sha=importHash(bytes); val a=JSONObject().put("protocol","shadow.asset").put("asset_id","asset_fruit").put("asset_version_id","assetv_fruit")
            .put("media_type","application/octet-stream").put("sha256",sha).put("bytes",bytes.size)
        assertEquals("assetv_fruit",importAssetVersion(a,sha,bytes.size))
        assertTrue(runCatching { importAssetVersion(a,sha,bytes.size-1) }.isFailure)
        assertTrue(runCatching { importAssetVersion(a,"0".repeat(64),bytes.size) }.isFailure)
    }
    @Test fun strictBatchParentsCorrectionsDecisionAndReceipt() {
        val r=ImportBatch.read(data(row()),batch).exact(id)
        assertTrue(r.bulkConfirmable)
        assertTrue(runCatching { ImportBatch.read(data(row()),"import_batch_else") }.isFailure)
        assertTrue(runCatching { ImportBatch.read(data(row()),batch).exact("candidate_else") }.isFailure)
        val cmd=importDecision(r,3,"confirm",JSONObject().put("amount","5.5"),reason="更正")
        assertEquals("5.50",cmd.input.getJSONObject("corrections").getString("amount"))
        assertEquals(1,cmd.input.getJSONObject("corrections").length())
        val dup=ImportCandidate(row().put("duplicate_of_record_id","record_fruit"))
        assertFalse(dup.bulkConfirmable)
        assertTrue(runCatching { importDecision(dup,3,"confirm",reason="处理") }.isFailure)
        assertFalse(importDecision(dup,3,"ignore",JSONObject().put("amount","1.00"),original="entry_fruit",remember=true,reason="重复").input.has("corrections"))
        assertTrue(runCatching { importDecision(r,2,"confirm",reason="旧版本") }.isFailure)
        assertTrue(runCatching { importDecision(r,3,"confirm",JSONObject().put("amount","5.001"),reason="精度") }.isFailure)
        val plan=JSONObject().put("cap",IMPORT_RESOLVE).put("row",id).put("batch",batch).put("rev",3).put("decision","ignore")
        assertEquals(id,importAck(ack("cmd_import_fruit"),"cmd_import_fruit",plan).id)
        assertTrue(runCatching { importAck(ack("cmd_import_fruit"),"cmd_import_fruit",plan.put("batch","import_batch_else")) }.isFailure)
    }
    private fun awaitText(label: String) {
        val end=System.nanoTime()+12_000_000_000L
        do { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            if(compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()) return
            Thread.sleep(10)
        } while(System.nanoTime()<end)
        fail("缺少 $label " + compose.onRoot().printToString())
    }
    @Test fun exactCandidateIgnorePersistsOneRevisionAcrossRecreationAndHidesOnOwnerSwitch() {
        val app=RuntimeEnvironment.getApplication() as ShadowApp
        val body=AtomicReference(data(row()).toString())
        ServerSocket(0,8,InetAddress.getByName("127.0.0.1")).use { server ->
            val worker=thread(isDaemon=true) {
                try { while(!server.isClosed) server.accept().use { client ->
                    val input=client.getInputStream().bufferedReader(); val first=input.readLine()
                    while(!input.readLine().isNullOrEmpty()) Unit
                    val ok=first.startsWith("GET /api/money/imports/$batch ")
                    val bytes=(if(ok) body.get() else "{}").toByteArray()
                    client.getOutputStream().apply { write("HTTP/1.1 ${if(ok)"200 OK" else "404 Not Found"}\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray());write(bytes);flush() }
                } } catch(e: SocketException) { if(!server.isClosed) throw e }
            }
            val owner=testLifeSession(app,"import-user").copy(apiBase="http://127.0.0.1:${server.localPort}");app.sessions.save(owner)
            val store=AndroidLifeJournalStore(app)
            runBlocking { store.submissions(owner).first() }
            ActivityScenario.launch<LifeImportActivity>(LifeImportActivity.intent(app,owner,batch,id)).use { scenario ->
                awaitText("忽略这笔候选"); compose.onNodeWithText("忽略这笔候选").performScrollTo().performClick()
                awaitText("核对原提交"); scenario.recreate(); awaitText("核对原提交")
                val queued=runBlocking { app.database.commands().command(store.submissions(owner).first().single().commandId)!! }
                val payload=JSONObject(app.queue.commandBody(queued)).getJSONObject("input")
                assertEquals(id,payload.getString("candidate_id"));assertEquals(3,payload.getInt("expected_revision"));assertEquals("ignore",payload.getString("decision"))
                body.set(data(row().put("revision",4).put("status","ignored")).toString())
                runBlocking { app.queue.commit(queued,ack(queued.commandId).toString()) }
                awaitText("处理结果已与 Life 核对")
                testLifeSession(app,"import-user-other");scenario.recreate()
                awaitText("生活账号已切换，请从当前账号重新打开。")
                compose.onNodeWithText("忽略这笔候选").assertDoesNotExist()
            }
            server.close();worker.join(1000)
        }
    }
}
