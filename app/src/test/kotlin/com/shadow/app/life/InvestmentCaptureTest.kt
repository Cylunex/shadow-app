package com.shadow.app.life

import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.*
import kotlinx.coroutines.Dispatchers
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
import java.time.Duration
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=ShadowApp::class,qualifiers="w320dp-h680dp-mdpi",instrumentedPackages=["androidx.security.crypto","com.shadow.life"],
    shadows=[TestLifeMasterKeys::class,TestLifeEncryptedPreferences::class,JournalTestKeys::class])
class InvestmentCaptureTest {
    @get:Rule val compose=createEmptyComposeRule()
    private val source="""{"version":1,"scene":"Trades","columns":["证券代码","方向","成交价","成交数量"],"rows":[["000001","买入","80.200","100"],["000001","卖出","79.000","300"]]}"""
    private fun await(label:String) = compose.waitUntil(10000) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }
    @Test fun gesturePreviewRequiresOwnerAndExplicitSaveThenReopensOneEncryptedSource() {
        val app=RuntimeEnvironment.getApplication() as ShadowApp
        val owner=testLifeSession(app,"shake-test")
        val key=InvestmentEvidence.from(source,"2026-11-23").command(owner).first
        val dao=app.database.commands()
        val intent=Intent(app,InvestmentCaptureActivity::class.java).putExtra("account_id",owner.accountId)
            .putExtra("account_subject",owner.subjectId).putExtra("account_generation",owner.generation)
            .putExtra("investment_snapshot",source).putExtra("investment_date","2026-11-23")
        assertFalse(InvestmentShake.enabled(app,owner,InvestmentScene.Trades))
        InvestmentShake.set(app,owner,InvestmentScene.Trades,true)
        assertFalse(InvestmentShake.enabled(app,owner,InvestmentScene.Positions))
        ActivityScenario.launch<InvestmentCaptureActivity>(intent).use { scene ->
            await("收存这 2 行")
            assertNull(runBlocking(Dispatchers.IO){dao.command(key)})
            scene.recreate();await("收存这 2 行")
            compose.onNodeWithText("收存这 2 行").performClick()
            await("已保存到本机，等待同步到生活资料。")
            val row=runBlocking(Dispatchers.IO){dao.command(key)!!}
            assertTrue(row.body.startsWith("slq1."));assertEquals("library.capture",row.capability)
            val input=JSONObject(app.queue.commandBody(row)).getJSONObject("input")
            assertTrue(input.getString("text").contains("79.000"))
            scene.recreate();await("已保存到本机，等待同步到生活资料。")
            compose.onNodeWithText("收存这 2 行").assertDoesNotExist()
            val receipt=JSONObject().put("protocol","shadow.execution-result").put("status","committed")
                .put("command_id",key).put("execution_id","execution_shake")
                .put("resources",JSONArray().put(JSONObject().put("type","library_item").put("id","library_shake")))
            runBlocking { app.queue.commit(row,receipt.toString()) }
            scene.recreate();await("查看已收存的原资料")
            compose.onNodeWithText("查看已收存的原资料").performClick()
            var opened:Intent?=null
            compose.waitUntil(10000) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                scene.onActivity { opened=shadowOf(it).nextStartedActivity }
                opened!=null
            }
            assertEquals(LifeReferenceActivity::class.java.name,opened?.component?.className)
            assertEquals("library_shake",opened?.data?.lastPathSegment)
            assertEquals(1,runBlocking { AndroidLifeJournalStore(app).submissions(owner).first() }.size)
        }
        InvestmentShake.set(app,owner,InvestmentScene.Trades,false)
        ActivityScenario.launch<InvestmentCaptureActivity>(intent).use {
            await("本次采集已结束，请在当前生活账号重新摇动手机。")
            compose.onNodeWithText("收存这 2 行").assertDoesNotExist()
            compose.onNodeWithText("卖出").assertDoesNotExist()
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) fun twoShakesCanContinueAnEncryptedDraftAndSaveOneReceiptWithBothIdenticalFills() {
        RuntimeEnvironment.setFontScale(1.6f)
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val owner = testLifeSession(app, "shake-multi")
        InvestmentShake.set(app, owner, InvestmentScene.Trades, true)
        fun intent(vararg codes: String): Intent {
            val records = JSONArray(codes.map { JSONArray(listOf(it, "买入", "11.300", "100")) })
            val snapshot = JSONObject(source).put("rows", records)
            return InvestmentCaptureActivity.forDraft(app, owner, InvestmentScene.Trades).removeResume()
                .putExtra("investment_snapshot", snapshot.toString()).putExtra("investment_date", "2026-11-23")
        }
        val drafts = InvestmentDraftStore(app, owner, InvestmentScene.Trades)
        ActivityScenario.launch<InvestmentCaptureActivity>(intent("000001","000002","000002","000003")).use {
            await("收存这 4 行")
            compose.onNodeWithText("继续采下一屏").performClick()
            compose.waitUntil(10000) { runBlocking { drafts.read() } != null }
        }
        val prefs = app.getSharedPreferences("investment_capture_drafts", 0)
        assertTrue(prefs.all.values.single().toString().startsWith("slq1."))
        assertFalse(prefs.all.values.single().toString().contains("000002"))
        assertNull(runBlocking { InvestmentDraftStore(app, owner, InvestmentScene.Positions).read() })
        ActivityScenario.launch<InvestmentCaptureActivity>(intent("000008","000009")).use {
            await("收存这 4 行")
            compose.onNodeWithText("返回调整滚动位置").assertIsDisplayed()
            compose.onAllNodesWithText("000008").assertCountEquals(0)
        }
        ActivityScenario.launch<InvestmentCaptureActivity>(intent("000002","000002","000003","000004")).use { preview ->
            await("收存这 5 行")
            compose.onNodeWithText("2026-11-23 · 2 屏 · 5 行").assertExists()
            compose.onNodeWithText("按采集屏查看").performClick()
            compose.onNodeWithText("第 2 屏 · 第 2–5 行").performClick()
            compose.onNodeWithText("第 2 行").assertIsDisplayed()
            compose.onNodeWithText("第 1 行").assertDoesNotExist()
            System.getProperty("botScreenshots")?.let { dir ->
                preview.onActivity { activity ->
                    val view = activity.window.decorView
                    val image = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
                    view.draw(android.graphics.Canvas(image))
                    val folder = java.io.File(dir).apply { mkdirs() }
                    java.io.File(folder, "投资采集第二屏.png").outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                    image.recycle()
                }
            }
            preview.recreate()
            await("收存这 5 行")
            compose.onNodeWithText("收存这 5 行").assertIsDisplayed().performClick()
            await("已保存到本机，等待同步到生活资料。")
            preview.recreate()
            await("2026-11-23 · 2 屏 · 5 行")
            assertNull(runBlocking { drafts.read() })
            val journal = AndroidLifeJournalStore(app)
            val saved = runBlocking { journal.submissions(owner).first() }.single()
            val row = runBlocking { app.database.commands().command(saved.commandId)!! }
            val original = JSONObject(app.queue.commandBody(row)).getJSONObject("input").getJSONObject("source").getString("original_text")
            val captured = InvestmentPages.restore(original)
            assertEquals(listOf("000001","000002","000002","000003","000004"), captured.evidence.rows.map { it.first() })
            assertEquals(2, captured.screens.size)
        }
        // Collect the same five rows in a single screen after completion.
        ActivityScenario.launch<InvestmentCaptureActivity>(intent("000001","000002","000002","000003","000004")).use {
            await("已保存到本机，等待同步到生活资料。")
            compose.onNodeWithText("收存这 5 行").assertDoesNotExist()
            assertEquals(1, runBlocking { AndroidLifeJournalStore(app).submissions(owner).first() }.size)
        }
    }

    @Test fun resumeOrCancelDraftChecksOwnerAndPreventsOutdatedPreviewFromErasingNewerPages() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val alice = testLifeSession(app, "shake-alice")
        val first = InvestmentPages(InvestmentEvidence.from(source,"2026-11-23"))
        val store = InvestmentDraftStore(app, alice, InvestmentScene.Trades)
        InvestmentShake.set(app, alice, InvestmentScene.Trades, true)
        runBlocking { store.persist(null, first) }
        val stale = runBlocking { store.read()!! }
        assertEquals(InvestmentImportOptions(), stale.importOptions)
        val options = InvestmentImportOptions(setOf(1), java.time.LocalDate.parse("2026-11-21"))
        runBlocking { store.persist(stale.version, first, options) }
        assertThrows(IllegalStateException::class.java) { runBlocking { store.finish(stale.version) {} } }
        val newer = runBlocking { store.read()!! }
        runBlocking { store.clearSubmitted(stale.version) }
        assertEquals(newer, runBlocking { store.read() })
        val bob = testLifeSession(app, "shake-bob")
        assertThrows(IllegalStateException::class.java) { runBlocking { store.read() } }
        assertNull(runBlocking { InvestmentDraftStore(app, bob, InvestmentScene.Trades).read() })
        val reopened = testLifeSession(app, "shake-alice")
        val recovered = InvestmentDraftStore(app, reopened, InvestmentScene.Trades)
        assertEquals(options, runBlocking { recovered.read() }?.importOptions)
        ActivityScenario.launch<InvestmentCaptureActivity>(InvestmentCaptureActivity.forDraft(app, reopened, InvestmentScene.Trades)).use {
            await("收存这 2 行")
            compose.onNodeWithText("第 2 行 · 已跳过录入").assertExists()
            compose.onNodeWithContentDescription("取消整次采集").performClick()
            compose.onNodeWithText("保留采集").performClick()
            assertNotNull(runBlocking { recovered.read() })
            compose.onNodeWithContentDescription("取消整次采集").performClick()
            compose.onNodeWithText("确认取消采集").performClick()
            compose.waitUntil(10000) { runBlocking { recovered.read() } == null }
            assertTrue(runBlocking { AndroidLifeJournalStore(app).submissions(reopened).first() }.isEmpty())
        }
    }

    private fun Intent.removeResume() = apply { removeExtra("investment_resume") }
}
