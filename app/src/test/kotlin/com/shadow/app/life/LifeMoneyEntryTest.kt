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
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ShadowApp::class, instrumentedPackages = ["androidx.security.crypto", "com.shadow.life"],
    shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class, JournalTestKeys::class])
class LifeMoneyEntryTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as ShadowApp

    // SQLite queries use real IO threads. Their main-thread callbacks use the paused
    // Android looper even while Compose advances its own animation clock.
    private fun awaitText(text: String) {
        val deadline = System.nanoTime() + 8_000_000_000L
        do {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            if (compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()) return
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)
        fail("Missing $text. " + compose.onRoot().printToString())
    }

    @Test fun onlyKnownMonetaryCurrenciesCanBeAppliedOrQueued() {
        for (code in listOf("CNY", "USD", "JPY", "EUR", "HKD")) assertTrue(isLifeCurrency(code))
        for (code in listOf("ZZZ", "XXX", "A12", "US")) {
            assertFalse(isLifeCurrency(code))
            val input = LifeMoneyInput(java.time.LocalDate.now(), "expense", "12", code)
            assertThrows(IllegalArgumentException::class.java) { input.command(java.time.ZoneOffset.UTC) }
        }
    }

    @Test fun decimalInputPreservesMagnitudeAndRejectsAmbiguousSeparators() {
        assertEquals("12.50", normalizeLifeAmountInput("１２．５０"))
        assertEquals("12.50", normalizeLifeAmountInput("12。50"))
        for (invalid in listOf("1,250", "1。2．5", "12 50", "-12.50")) {
            assertNotNull(lifeAmountError(normalizeLifeAmountInput(invalid), "CNY"))
        }
    }

    @Test fun savingARealMoneyFormQueuesOnceAndRestoringItAfterSwitchingAccountsHidesTheEntry() {
        val owner = testLifeSession(app, "first")
        val store = AndroidLifeJournalStore(app)
        assertTrue(runBlocking { store.submissions(owner).first() }.isEmpty())
        ActivityScenario.launch<LifeMoneyEntryActivity>(LifeMoneyEntryActivity.intent(app, owner)).use { scenario ->
            awaitText("支出")
            compose.onNodeWithText("收入").performClick()
            compose.onNodeWithContentDescription("返回").performClick()
            compose.onNodeWithText("放弃更改").assertIsDisplayed()
            compose.onNodeWithText("继续编辑").performClick()
            compose.onNodeWithText("金额").performTextInput("0")
            compose.onNodeWithText("金额须大于零。").assertExists()
            compose.onNodeWithText("金额").performTextReplacement("１２。３２５０")
            compose.onNodeWithText("12.3250").assertExists()
            compose.onNodeWithText("人民币金额最多 2 位小数。").assertExists()
            compose.onNodeWithContentDescription("切换原币币种").performClick()
            compose.onNodeWithText("三位币种代码").performTextReplacement("ZZZ")
            compose.onNodeWithText("应用").assertIsNotEnabled()
            compose.onNodeWithText("USD").performClick()
            compose.onNodeWithText("应用").performClick()
            compose.onNodeWithText("人民币金额最多 2 位小数。").assertDoesNotExist()
            scenario.recreate()
            awaitText("12.3250")
            compose.onNodeWithText("USD").assertExists()
            compose.onNode(hasScrollAction()).performScrollToNode(hasText("保存收支"))
            compose.onNodeWithText("保存收支").performClick()
            awaitText("完成")
            scenario.recreate()
            awaitText("完成")
            val saved = runBlocking { store.submissions(owner).first() }.single()
            assertEquals(JournalStatus.QUEUED, saved.status)
            val row = runBlocking { app.database.commands().command(saved.commandId)!! }
            assertTrue(app.queue.commandBody(row).contains("money.record_foreign_entry"))
            val receipt = JSONObject().put("protocol", "shadow.execution-result").put("status", "committed")
                .put("command_id", row.commandId).put("capability", row.capability).put("execution_id", "execution_income")
                .put("resources", JSONArray().put(JSONObject().put("type", "money_entry").put("id", "money_income_usd")))
            runBlocking { app.queue.commit(row, receipt.toString()) }
            awaitText("查看已保存记录")
            compose.onNodeWithText("查看已保存记录").performClick()
            compose.waitUntil(10000) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                var ready = false
                scenario.onActivity { ready = shadowOf(it).peekNextStartedActivity() != null }
                ready
            }
            scenario.onActivity {
                val record = requireNotNull(shadowOf(it).nextStartedActivity)
                assertEquals("money_income_usd", record.getStringExtra("id"))
                assertEquals(owner.subjectId, record.getStringExtra("subject"))
            }
            val other = testLifeSession(app, "second")
            scenario.recreate()
            awaitText("生活账号已切换，请从当前账本重新打开。")
            compose.onNodeWithText("完成").assertDoesNotExist()
            assertTrue(runBlocking { store.submissions(other).first() }.isEmpty())
        }
    }

    @Test fun switchingExpenseToIncomeOmitsExpenseCategory() {
        val owner = testLifeSession(app, "first")
        ActivityScenario.launch<LifeMoneyEntryActivity>(LifeMoneyEntryActivity.intent(app, owner)).use {
            awaitText("支出")
            val list=compose.onNode(hasScrollAction())
            compose.onNodeWithText("金额").performTextInput("99")
            list.performScrollToNode(hasText("餐饮"))
            compose.onNodeWithText("餐饮").performClick()
            list.performScrollToNode(hasText("收入"))
            compose.onNodeWithText("收入").performClick()
            list.performScrollToNode(hasText("保存收支"))
            compose.onNodeWithText("保存收支").performClick()
            awaitText("完成")
            val saved = runBlocking { AndroidLifeJournalStore(app).submissions(owner).first() }.single()
            val row = runBlocking { app.database.commands().command(saved.commandId)!! }
            val input = JSONObject(app.queue.commandBody(row)).getJSONObject("input")
            assertEquals("income", input.getString("entry_type"))
            assertFalse(input.has("category"))
        }
    }
    @Test fun resumeReadsUpdatedLedger() {
        val count = java.util.concurrent.atomic.AtomicInteger()
        val title = java.util.concurrent.atomic.AtomicReference("旧流水")
        withLifeTestServer({ path ->
            if (path.startsWith("/api/money?")) count.incrementAndGet()
            200 to """{"items":[{"id":"money_fixture","kind":"money_entry","title":"${title.get()}"}]}"""
        }) { server ->
            val owner = testLifeSession(app, "list-check").copy(apiBase = server)
            app.sessions.save(owner)
            val intent=LifeCollectionsActivity.intent(app,owner.accountId,owner.subjectId,LifeCollection.Money)
            ActivityScenario.launch<LifeCollectionsActivity>(intent).use { scene ->
                awaitText("旧流水")
                assertEquals(1,count.get())
                scene.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                title.set("新流水")
                scene.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                awaitText("新流水")
                assertEquals(2,count.get())
            }
        }
    }
}
