package com.shadow.app

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import java.io.File
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import com.shadow.bot.ApiFailure
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-mdpi", application = Application::class)
class FoliantWorkspaceTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val portfolio = """{"mobile_views":["funds","fund-history","fund-plans","snapshots","intraday","market-briefing"],"holdings_count":2,"total_cost":60,"valuation":{"total_mv":74.36,"snap_date":"2026-11-20"},"holdings":[
        {"code":"111111","name":"证券甲","quantity":10,"cost_price":2},{"code":"222222","name":"证券乙","quantity":8,"cost_price":5}]}"""
    private fun render(start: String = "overview", read: FoliantRead, denied: (ApiFailure) -> Unit = { fail(it.message) }) {
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.55f)) {
                BotTheme { FoliantWorkspace(start, read, denied, {}, {}, {}) }
            }
        }
    }
    private fun scroll(label: String) {
        ui.onAllNodes(hasScrollToIndexAction())[0].performScrollToNode(hasText(label))
    }
    private fun capture(name: String) {
        val dir = System.getProperty("botScreenshots")?.let(::File) ?: return
        dir.mkdirs()
        val image = ui.runOnIdle {
            val view = ui.activity.window.decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        File(dir, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }
    private fun back() = ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }

    @Test fun openFilteredHoldingAndReturnFromItsTradesToOriginalSearch() {
        val calls = mutableListOf<Pair<String,String>>()
        render(read = { path, query ->
            calls += path to query
            if (path == "portfolio") JSONObject(portfolio) else JSONObject("""{"records":[],"next_cursor":null}""")
        })
        ui.onNodeWithText("账本概览").assertIsDisplayed()
        capture("投资概览")
        scroll("全部持仓")
        ui.onNodeWithText("全部持仓").performClick()
        ui.onNodeWithText("搜索名称或代码").performTextInput("证券乙")
        scroll("证券乙")
        ui.onNode(hasText("证券乙") and !hasSetTextAction()).performClick()
        scroll("查看这只证券的成交")
        ui.onNodeWithText("查看这只证券的成交").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("没有匹配的成交记录").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(calls.contains("trades" to "222222"))
        back()
        scroll("查看这只证券的成交")
        back()
        ui.onNodeWithText("证券甲").assertDoesNotExist()
        ui.onNode(hasSetTextAction() and hasText("证券乙")).assertExists()
        assertEquals(1, calls.count { it.first == "portfolio" })
    }

    @Test fun delayedFundNavAndInstallmentUseDifferentEvidenceAndSupportBack() {
        render("funds", read = { path, _ -> when (path) {
            "me" -> JSONObject("""{"mobile_views":["funds","fund-history","fund-plans"]}""")
            "funds" -> JSONObject("""{"as_of":"2026-11-20","valuation_count":1,"total_count":2,"fresh_count":1,
                "total_mv":1950.60,"confirmed_daily_pnl":2.6,"holdings":[{"code":"000001","name":"示例指数基金","shares":1500,"mv":1950.60},{"code":"000002","name":"基金乙","shares":12,
                "mv":null,"state":"pending_disclosure","nav_date":"2026-11-18","unknown_cost_history":true}]}""")
            "funds/000002/history" -> JSONObject("""{"code":"000002","transaction_count":1,
                "navs":[{"nav_date":"2026-11-18","unit_nav":1.3456}],
                "transactions":[{"txn_type":"申购","trade_date":"2026-10-10","amount":10,"history_status":"legacy_unverified"}]}""")
            "fund-plans" -> JSONObject("""{"plans":[{"id":4,"code":"000002","name":"基金乙","period":"weekly",
                "day_of":5,"enabled":1,"amount":100}],"pending":[{"occurrence_id":"sample","plan_id":4,
                "code":"000002","scheduled_date":"2026-11-20","execution_date":"2026-11-23","status":"partial","amount":100}]}""")
            else -> fail(path).let { JSONObject() }
        } })
        ui.onNodeWithText("基金持仓").assertIsDisplayed()
        capture("基金持仓")
        scroll("基金乙")
        ui.onNodeWithText("基金乙").performClick()
        scroll("净值日期")
        scroll("2026-11-18")
        ui.onNodeWithText("2026-11-18").assertIsDisplayed()
        scroll("查看净值与基金流水")
        ui.onNodeWithText("查看净值与基金流水").performClick()
        scroll("单位净值 1.3456")
        ui.onNodeWithText("基金流水").performClick()
        scroll("历史流水 · 尚未核验")
        back()
        back()
        ui.onNodeWithText("定投").performScrollTo().performClick()
        ui.onNodeWithText("待确认").performClick()
        scroll("100 元 · 部分确认")
        ui.onNodeWithText("100 元 · 部分确认").performClick()
        scroll("每周五")
        ui.onNodeWithText("每周五").assertIsDisplayed()
    }
    @Test fun oldServerKeepsStockPortfolioAndTradesWithoutCallingUnknownPrivateRoutes() {
        val calls = mutableListOf<String>()
        val legacy = JSONObject(portfolio).apply { remove("mobile_views") }
        render(read = { path, _ ->
            calls += path
            when(path) {
                "portfolio" -> legacy
                "trades" -> JSONObject("""{"records":[],"next_cursor":null}""")
                else -> error("旧版本不支持 $path")
            }
        })
        scroll("成交明细")
        ui.onNodeWithText("基金").assertDoesNotExist()
        ui.onNodeWithText("成交明细").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("暂无成交记录").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf("portfolio", "trades"), calls)
    }

}
