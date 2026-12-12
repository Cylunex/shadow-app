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
            awaitText("返回账本")
            scenario.recreate()
            awaitText("返回账本")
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
            compose.onNodeWithText("返回账本").assertDoesNotExist()
            assertTrue(runBlocking { store.submissions(other).first() }.isEmpty())
        }
    }
}
