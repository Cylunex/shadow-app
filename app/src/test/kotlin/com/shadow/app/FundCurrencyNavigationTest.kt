package com.shadow.app

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import org.json.JSONObject
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w410dp-h900dp-mdpi", application = Application::class)
class FundCurrencyNavigationTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private fun render() {
        val data = JSONObject("""{"currency":"CNY","total_count":2,"fresh_count":2,"valuation_count":2,"total_mv":800,"holdings":[
            {"code":"000001","name":"人民币示例","currency":"CNY","mv":100,"mv_cny":100,"cost":90,"pnl":10,"shares":50,"state":"ready"},
            {"code":"000002","name":"美元示例","currency":"USD","mv":100,"mv_cny":700,"cost":80,"pnl":20,"shares":50,"state":"ready"}]}""")
        ui.setContent { BotTheme { androidx.compose.material3.Surface { HoldingPages("funds", "", data, {}, {}, {}) } } }
    }
    @Test fun costsStayInTheirOwnCurrencies() {
        render()
        ui.onNodeWithText("¥800.00").assertExists()
        ui.onNodeWithText("170.00 元").assertDoesNotExist()
        ui.onNodeWithText("80.00 USD").assertExists()
        ui.onNodeWithText("90.00 元").assertExists()
        Assert.assertNull(JSONObject("""{"currency":"USD","mv":42}""").fundMarketCny())
        ui.captureUiPage("mixed-funds")
    }
    @Test fun allocationUsesOnlyConvertedAmounts() {
        render()
        ui.onAllNodes(hasScrollToIndexAction())[0].performScrollToIndex(4)
        ui.onNodeWithText("美元示例").assertExists()
        ui.onNodeWithText("已估值市值占比 12.5%").assertExists()
        ui.onNodeWithText("已估值市值占比 87.5%").assertExists()
        ui.captureUiPage("mixed-funds-items")
    }
    @Test fun historyPrefersKnownHoldingCurrencyWithLegacyServer() {
        val history = JSONObject("""{"code":"000002","currency":"CNY","transactions":[{"amount":80,"fee":1}]}""")
        ui.setContent { BotTheme { FundHistoryPage(history, "000002", { _, _ -> error("unexpected read") }, { throw it }, "USD") } }
        ui.onNodeWithText("基金流水").performClick()
        ui.onNodeWithText("金额（USD）").assertExists()
        ui.onNodeWithText("费用（USD）").assertExists()
    }

    @Test fun directStockEntryReturnsToCallerThenReopensStocks() {
        val read: FoliantRead = { _, _ -> JSONObject("""{"mobile_views":["funds"],"holdings":[],"holdings_count":0,"total_cost":0}""") }
        val inside = androidx.compose.runtime.mutableStateOf(true)
        ui.setContent {
            val shell = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
            if (inside.value) shell.SaveableStateProvider("investments") {
                val history = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
                history.SaveableStateProvider("g/stocks") {
                    BotTheme { FoliantWorkspace("stocks", read, {}, null, {inside.value=false}, {}, initialViews=setOf("funds")) }
                }
            }
        }
        ui.onNodeWithText("基金").performClick()
        ui.onNodeWithText("基金持仓").assertExists()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.runOnIdle { Assert.assertFalse(inside.value); inside.value=true }
        ui.onNodeWithText("股票持仓").assertExists()
    }

    @Test fun cachedListToDetail() {
        val response=JSONObject("""{"currency":"CNY","total_count":1,"fresh_count":1,"valuation_count":1,"total_mv":700,"holdings":[
            {"code":"000002","name":"美元示例","currency":"USD","mv":100,"mv_cny":700,"cost":80,"pnl":20,"shares":50,"state":"ready"}]}""")
        val pending=kotlinx.coroutines.CompletableDeferred<Unit>()
        val hits = java.util.concurrent.atomic.AtomicInteger(0)
        val read: FoliantRead = { path, _ ->
            Assert.assertEquals("funds",path)
            if(hits.incrementAndGet()==2) pending.await()
            throw OfflineHoldings(HoldingSnapshot(response,1797213600000L))
        }
        ui.setContent { BotTheme { FoliantWorkspace("funds", read, {}, null, {}, {}, initialViews=setOf("funds")) } }
        ui.onAllNodes(hasScrollToIndexAction())[0].performScrollToNode(hasText("美元示例"))
        ui.onNodeWithText("折合 700.00 元").assertExists()
        ui.onNodeWithText("显示上次读取",substring=true).assertExists()
        ui.onNodeWithText("美元示例").performClick()
        ui.waitForIdle()
        Assert.assertEquals(1, hits.get())
        ui.onNodeWithText("折合 700.00 元", substring = true).assertExists()
        ui.onNodeWithContentDescription("刷新持仓详情").assertIsEnabled().performClick()
        ui.waitForIdle()
        Assert.assertEquals(2, hits.get())
        ui.onNodeWithText("显示上次读取", substring = true).assertExists()
        ui.onNodeWithContentDescription("刷新持仓详情").assertIsNotEnabled()
        pending.complete(Unit)
        ui.waitForIdle()
        ui.onNodeWithContentDescription("刷新持仓详情").assertIsEnabled()
        ui.onNodeWithText("重试").assertIsEnabled()
        ui.captureUiPage("offline-detail-retry")
    }
}
