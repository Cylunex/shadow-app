package com.shadow.app.life

import android.graphics.Bitmap
import android.graphics.Canvas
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
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ShadowApp::class, qualifiers = "w360dp-h740dp-mdpi",
    instrumentedPackages = ["androidx.security.crypto", "com.shadow.life"],
    shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class, JournalTestKeys::class])
class LifeDailyEntryActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    private fun awaitText(value: String) {
        compose.waitUntil(10000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            compose.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun logoutHidesActivePurchaseDraftImmediately() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val owner = testLifeSession(app, "purchase-switch")
        ActivityScenario.launch<LifeDailyEntryActivity>(LifeDailyEntryActivity.intent(app, owner, DailyEntry.Purchase)).use {
            awaitText("实付金额（选填）")
            compose.onNodeWithContentDescription("商户（选填）").performTextInput("文具店")
            compose.onNodeWithText("文具店").assertExists()
            compose.runOnIdle { app.sessions.logoutAll() }
            awaitText("生活账号已切换，请从当前账号重新打开。")
            compose.onNodeWithText("文具店").assertDoesNotExist()
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun foreignPurchaseKeepsOriginalCurrencyThroughRecreation() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val owner = testLifeSession(app, "purchase-fx")
        ActivityScenario.launch<LifeDailyEntryActivity>(LifeDailyEntryActivity.intent(app, owner, DailyEntry.Purchase)).use { scene ->
            awaitText("实付金额（选填）")
            compose.onNodeWithContentDescription("切换实付币种").performClick()
            compose.onNodeWithText("USD").performClick()
            compose.onNodeWithText("应用").performClick()
            compose.onNodeWithContentDescription("实付金额（USD，选填）").performTextInput("15.1234")
            compose.onNodeWithContentDescription("商户（选填）").performTextInput("文具店")
            scene.recreate()
            awaitText("按原币 USD 记入支出")
            System.getProperty("botScreenshots")?.let { directory ->
                scene.onActivity { host ->
                    val view = host.window.decorView
                    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                    view.draw(Canvas(bitmap))
                    File(directory).mkdirs()
                    File(directory, "purchase-usd.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
            }
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("保存记录"))
            compose.onNodeWithText("保存记录").performClick()
            val row = runBlocking {
                val submission = AndroidLifeJournalStore(app).submissions(owner).first { it.isNotEmpty() }.single()
                requireNotNull(app.database.commands().command(submission.commandId))
            }
            val payment = JSONObject(app.queue.commandBody(row)).getJSONObject("input").getJSONObject("payment")
            assertEquals("USD", payment.getString("currency"))
            assertEquals("15.1234", payment.getString("amount"))
            assertEquals(4, payment.getInt("source_scale"))
        }
    }

    @Test fun templateMealKeepsVerifiedCurrencyAndPaymentAcrossRecreation() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val offline = java.util.concurrent.atomic.AtomicBoolean(false)
        val schema = """{"name":"life.record_meal_from_template","input_schema":{"properties":{"payment":{
            "anyOf":[{"properties":{"source_scale":{"type":"integer"}}}]}}}}"""
        withLifeTestServer({ path ->
            if (path == "/api/capabilities/life.record_meal_from_template" && !offline.get()) 200 to schema else 503 to "{}"
        }) { server ->
            val owner = testLifeSession(app, "template-pay").copy(apiBase = server)
            app.sessions.save(owner)
            val template = MealTemplate("template_oats", 2, "早饭", listOf(JSONObject().put("name", "燕麦")))
            val intent = LifeDailyEntryActivity.templateIntent(app, owner, template, LocalDate.parse("2026-12-09"))
            ActivityScenario.launch<LifeDailyEntryActivity>(intent).use { scene ->
                awaitText("新增实付")
                compose.onNodeWithText("新增实付").performScrollTo().performClick()
                awaitText("实付币种 · CNY")
                compose.onNodeWithText("实付币种 · CNY").performScrollTo().performClick()
                compose.onNodeWithText("USD").performScrollTo().performClick()
                compose.onNodeWithText("应用").performScrollTo().performClick()
                compose.onNodeWithText("实付金额（USD）").performScrollTo().performTextInput("１５。１２３４")
                offline.set(true)
                scene.recreate()
                awaitText("实付币种 · USD")
                compose.onNodeWithText("暂时无法联网核实，沿用本次已确认的原币设置。").assertExists()
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("保存记录"))
                compose.onNodeWithText("保存记录").performClick()
                val row = runBlocking {
                    val item = AndroidLifeJournalStore(app).submissions(owner).first { it.isNotEmpty() }.single()
                    requireNotNull(app.database.commands().command(item.commandId))
                }
                val payment = JSONObject(app.queue.commandBody(row)).getJSONObject("input").getJSONObject("payment")
                assertEquals("USD", payment.getString("currency"))
                assertEquals("15.1234", payment.getString("amount"))
                assertEquals(4, payment.getInt("source_scale"))
                assertEquals("2026-12-09", payment.getString("occurred_on"))
            }
        }
    }

    @Test fun voidingAManualMeasurementRequiresReasonAndQueuesOnce() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        withLifeTestServer({ path ->
            if (path.startsWith("/api/health/records/")) 200 to """{"kind":"measurement","fact":{
              "id":"measurement_sample","metric":"weight","value":"63","unit":"kg","effective":true,
              "revision":2,"time_zone":"Asia/Shanghai","occurred_on":"2026-12-14","can_void":true}}"""
            else 404 to "{}"
        }) { server ->
            val owner = testLifeSession(app, "manual-void").copy(apiBase = server)
            app.sessions.save(owner)
            val target = DayRecordTarget("health","weight_sample","measurement_sample",null)
            ActivityScenario.launch<LifeDayDetailActivity>(LifeDayDetailActivity.intent(app,owner,target)).use {
                awaitText("更正手动测量")
                compose.waitUntil(5000) { compose.onAllNodes(hasText("作废手动测量") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("作废手动测量").performScrollTo().performClick()
                compose.onNodeWithText("确认作废").assertIsNotEnabled()
                compose.onNodeWithText("作废原因（必填）").performTextInput("重复测量")
                compose.onNodeWithText("确认作废").performScrollTo().performClick()
                val row = runBlocking {
                    val receipt = AndroidLifeJournalStore(app).submissions(owner).first { it.isNotEmpty() }.single()
                    requireNotNull(app.database.commands().command(receipt.commandId))
                }
                val body = JSONObject(app.queue.commandBody(row))
                assertEquals("health.void_measurement", body.getString("capability"))
                assertEquals("measurement_sample", body.getJSONObject("input").getString("record_id"))
                assertEquals(2, body.getJSONObject("input").getInt("expected_revision"))
            }
        }
    }

    @Test fun visitFromAnItineraryKeepsEditablePlaceAndRecordsOnlyTheSelectedTrip() {
        val app=RuntimeEnvironment.getApplication() as ShadowApp
        val owner=testLifeSession(app,"visit-planned")
        val trip="trip_native_harbor"
        ActivityScenario.launch<LifeDailyEntryActivity>(LifeDailyEntryActivity.intent(app,owner,DailyEntry.Visit,trip,zone="Asia/Shanghai",visitPlaceTitle="临海站")).use{scene->
            awaitText("临海站");scene.recreate();awaitText("临海站")
            compose.onNodeWithText("临海站").performTextReplacement("临海站南口")
            compose.onNode(hasScrollAction()).performScrollToNode(hasText("保存记录"));compose.onNodeWithText("保存记录").performClick()
            val stored=runBlocking{val receipt=AndroidLifeJournalStore(app).submissions(owner).first{it.isNotEmpty()}.single();requireNotNull(app.database.commands().command(receipt.commandId))}
            val row=JSONObject(app.queue.commandBody(stored)).getJSONObject("input")
            assertEquals("临海站南口",row.getString("place_name"));assertEquals(trip,row.getString("trip_id"))
            assertFalse(row.has("latitude"));assertFalse(row.has("place_id"));assertEquals("private",row.getString("visibility"))
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun purchaseKeepsTheSelectedDayAndOpensOnlyItsConfirmedReceiptAfterRotation() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val owner = testLifeSession(app, "purchase")
        val day = LocalDate.parse("2026-08-12")
        val store = AndroidLifeJournalStore(app)
        ActivityScenario.launch<LifeDailyEntryActivity>(LifeDailyEntryActivity.intent(app, owner, DailyEntry.Purchase, date = day)).use { scene ->
            compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("商户（选填）").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("实付金额（人民币，选填）").assertIsFocused()
            compose.onNodeWithContentDescription("商户（选填）").performTextInput("文具店")
            compose.onNodeWithContentDescription("商品名称，每行一种").performTextInput("铅笔\n橡皮")
            compose.onNodeWithContentDescription("实付金额（人民币，选填）").performTextInput("23.50")
            scene.recreate()
            awaitText("文具店")
            compose.onNodeWithText("23.50").assertExists()
            System.getProperty("botScreenshots")?.let { directory ->
                scene.onActivity { host ->
                    val view = host.window.decorView
                    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                    view.draw(Canvas(bitmap))
                    File(directory).mkdirs()
                    File(directory, "life-purchase.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    bitmap.recycle()
                }
            }
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("保存记录"))
            compose.onNodeWithText("保存记录").performClick()
            val row = runBlocking {
                val submission = store.submissions(owner).first { it.isNotEmpty() }.single()
                requireNotNull(app.database.commands().command(submission.commandId))
            }
            val input = JSONObject(app.queue.commandBody(row)).getJSONObject("input")
            assertEquals(day.toString(), input.getString("occurred_on"))
            assertEquals("23.50", input.getJSONObject("payment").getString("amount"))
            val receipt = JSONObject().put("protocol", "shadow.execution-result").put("status", "committed")
                .put("command_id", row.commandId).put("execution_id", "execution_purchase")
                .put("resources", JSONArray().put(JSONObject().put("type", "purchase").put("id", "purchase_stationery")))
            runBlocking { app.queue.commit(row, receipt.toString()) }
            scene.recreate()
            awaitText("查看已保存记录")
            compose.onNodeWithText("查看已保存记录").performClick()
            scene.onActivity {
                val opened = requireNotNull(shadowOf(it).nextStartedActivity)
                assertEquals(LifeDayDetailActivity::class.java.name, opened.component?.className)
                assertEquals("purchase_stationery", opened.getStringExtra("id"))
            }
            assertEquals(1, runBlocking { store.submissions(owner).first() }.size)
        }
    }
}
