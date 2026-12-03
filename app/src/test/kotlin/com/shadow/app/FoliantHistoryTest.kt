package com.shadow.app

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import com.shadow.bot.ApiFailure
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FoliantHistoryTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private fun trade(id: Int) = JSONObject().put("id", id).put("name", "示例股票 $id").put("code", "000001")
        .put("trade_type", "买入").put("trade_time", "2026-11-20T16:01:00Z")
        .put("price", "8.1265").put("quantity", "100").put("amount", "812.65")
        .put("commission", JSONObject.NULL).put("tax", 0)

    private fun capture(name: String) {
        val dir = System.getProperty("botScreenshots") ?: return
        val image = ui.runOnIdle {
            val view = ui.activity.window.decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        File(dir).mkdirs()
        File(dir, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }

    @Test fun sameTimeTradesOpenByIdAndReturnToTheSecondPageWithItsStockQuery() {
        val calls = mutableListOf<Pair<String, String>>()
        val cursor = "v1.123.40"
        val read: suspend (String, String) -> JSONObject = { path, q ->
            calls += path to q
            if (path == "trades" || path.startsWith("trades?")) {
                val first = if (path == "trades") 60 else 40
                JSONObject().put("records", JSONArray((first downTo first - 19).map(::trade)))
                    .put("next_cursor", if (first == 60) cursor else JSONObject.NULL)
            } else trade(path.substringAfterLast('/').toInt())
        }
        var selected by mutableStateOf<Long?>(null)
        var asked: Long? = null
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.55f)) {
                BotTheme {
                    val holder = rememberSaveableStateHolder()
                    val pages = remember { mutableMapOf<Pair<String, String>, JSONObject>() }
                    val id = selected
                    if (id == null) holder.SaveableStateProvider("account/trades/000001") {
                        FoliantTradesBrowser("000001", read, { selected = it }, { fail(it.message) }, pages)
                    } else FoliantTradeDetail(id, read, { asked = it.getLong("id") }, { fail(it.message) }, { selected = null })
                }
            }
        }
        val list = ui.onNode(hasScrollToIndexAction())
        ui.waitUntil(5_000) { ui.onAllNodesWithText("2026-11-21").fetchSemanticsNodes().isNotEmpty() }
        list.performScrollToNode(hasText("2026-11-21"))
        capture("foliant-trades-large")
        list.performScrollToNode(hasText("更多成交"))
        ui.onNodeWithText("更多成交").performClick()
        list.performScrollToNode(hasText("示例股票 33"))
        ui.onNodeWithText("示例股票 33").performClick()
        ui.onNodeWithText("成交详情").assertIsDisplayed()
        capture("foliant-trade-detail-large")
        ui.onNodeWithText("问助手").assertIsDisplayed()
        assertNull(asked)
        ui.onNodeWithText("问助手").performClick()
        assertEquals(33L, asked)
        ui.onNodeWithContentDescription("返回成交记录").performClick()
        ui.waitUntil(5_000) { ui.onAllNodesWithText("示例股票 33").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("示例股票 33").assertIsDisplayed()
        assertEquals(listOf("trades","trades?cursor=$cursor","trades/33"), calls.map { it.first })
        assertTrue(calls.filter { !it.first.startsWith("trades/") }.all { it.second == "000001" })
    }

    @Test fun dailyTotalsSeparateLoadedSidesAndKeepMissingAmountsUnknown() {
        var opened: Long? = null
        val orders = JSONArray().put(trade(33).put("amount", 1200)).put(trade(32).put("trade_type", "卖出").put("amount", JSONObject.NULL))
        ui.setContent { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.55f)) {
            BotTheme { FoliantTradesBrowser("", { _, _ -> JSONObject().put("records", orders) },
                { opened = it }, { fail(it.message) }) }
        } }
        ui.onNodeWithText("买入 1 笔 · 1,200 元").assertIsDisplayed()
        ui.onNodeWithText("卖出 1 笔 · 金额未完整").assertIsDisplayed()
        ui.onNodeWithText("净买入成交额", substring = true).assertDoesNotExist()
        ui.onNodeWithText("示例股票 33").assertDoesNotExist()
        capture("按日成交汇总")
        ui.onNodeWithText("查看逐笔明细").performClick()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("示例股票 32"))
        ui.onNodeWithText("示例股票 32").performClick()
        assertEquals(32L, opened)
    }

    @Test fun aDeniedContinuationRetractsTheListAndMismatchedDetailCannotBeShared() {
        var denied = false
        var detail by mutableStateOf(false)
        ui.setContent { BotTheme {
            if (detail) FoliantTradeDetail(20L, { _, _ -> trade(18) }, { fail("wrong trade") }, {}, {})
            else FoliantTradesBrowser("", { path, _ ->
                if (path.contains('?')) throw ApiFailure(403, "授权已撤回")
                JSONObject().put("records", JSONArray().put(trade(21))).put("next_cursor","v1.123.21")
            }, {}, { denied = true })
        } }
        ui.onNodeWithText("更多成交").performScrollTo().performClick()
        ui.onNodeWithText("授权已撤回").assertExists()
        ui.onNodeWithText("示例股票 21").assertDoesNotExist()
        assertTrue(denied)
        ui.runOnIdle { detail = true }
        ui.onNodeWithText("成交编号与所选记录不同，请重新读取。").assertExists()
        ui.onNodeWithText("问助手").assertDoesNotExist()
    }

    @Test fun valueHistoryUsesSnapshotDatesAndSeparatesCostProfitFromChangesInMarketValue() {
        fun point(day: String, value: String, cost: String?, change: Int) = JSONObject()
            .put("snap_date", day).put("total_mv", value).put("total_cost", cost ?: JSONObject.NULL)
            .put("pnl_pct", if (cost == null) JSONObject.NULL else 0.08).put("n_stocks", 3).put("daily_mv_change", change)
        val data = JSONObject().put("currency","CNY").put("records", JSONArray(listOf(
            point("2026-09-05", "1000", null, 0),
            point("2026-11-15", "1290", "1100", 41),
            point("2026-12-01", "1450", "1180", 60))))
        ui.setContent { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.55f)) {
            BotTheme { FoliantPerformanceView({path,q -> assertEquals("snapshots",path);assertEquals("",q);data}, { fail(it.message) }) }
        } }
        val list = ui.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("估值记录 · 2 份"))
        ui.onNodeWithText("估值记录 · 2 份").assertIsDisplayed()
        list.performScrollToNode(hasText("全部"))
        capture("foliant-valuations-large")
        val chart = ui.onNode(hasContentDescription("市值趋势", substring = true))
        chart.performScrollTo().performTouchInput { click(centerRight) }
        chart.assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "2026-12-01 · 市值 1,450 元"))
        ui.onNodeWithText("期间无记录").assertIsDisplayed()
        capture("foliant-chart-reading")
        val previous = chart.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.CustomActions]
            .single { it.label == "上一个数据点" }
        ui.runOnIdle { assertTrue(previous.action()) }
        chart.assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "2026-11-15 · 市值 1,290 元"))
        ui.onNodeWithText("11月15日").assertExists()
        list.performScrollToNode(hasContentDescription("选择趋势指标"))
        ui.onNodeWithContentDescription("选择趋势指标").performClick()
        ui.onNodeWithText("持仓成本").performClick()
        ui.onNode(hasContentDescription("持仓成本趋势", substring = true)).performScrollTo().performTouchInput { click(centerRight) }
        ui.onNodeWithText("1,180 元").assertExists()
        capture("估值成本趋势")
        list.performScrollToNode(hasText("全部"))
        ui.onNodeWithText("全部").performClick()
        list.performScrollToNode(hasText("2026-12-01"))
        ui.onNodeWithText("2026-12-01").performClick()
        list.performScrollToNode(hasText("8%"))
        ui.onNodeWithText("8%").assertIsDisplayed()
        list.performScrollToNode(hasText("快照记录的市值变动（元）"))
        ui.onNodeWithText("2026-11-15 至 2026-12-01").performScrollTo().assertIsDisplayed()
        list.performScrollToNode(hasContentDescription("返回估值历史"))
        ui.onNodeWithContentDescription("返回估值历史").performClick()
        list.performScrollToNode(hasText("2026-09-05"))
        ui.onNodeWithText("2026-09-05").performClick()
        ui.onNodeWithText("单日估值").assertIsDisplayed()
        ui.onNodeWithText("快照记录的市值变动（元）").assertDoesNotExist()
    }
    @Test fun consecutiveValuationsKeepExactPointSelectionAndHandleMissingCost() {
        val values = listOf(1320, 1410, 1360, 1395, 1450)
        val data = JSONObject().put("currency", "CNY").put("records", JSONArray(values.mapIndexed { index, value ->
            JSONObject().put("snap_date", "2026-11-${index + 23}").put("total_mv", value)
        }))
        ui.setContent { BotTheme { FoliantPerformanceView({ _, _ -> data }, { fail(it.message) }) } }
        val chart = ui.onNode(hasContentDescription("市值趋势", substring = true))
        chart.performScrollTo().performTouchInput { click(center) }
        chart.assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription,
            "2026-11-25 · 市值 1,360 元"))
        ui.onNodeWithText("1,360 元").assertIsDisplayed()
        ui.onNodeWithText("期间无记录").assertDoesNotExist()
        capture("估值连续面积")
        ui.onNodeWithContentDescription("选择趋势指标").performScrollTo().performClick()
        ui.onNodeWithText("持仓成本").performClick()
        ui.onNodeWithText("所选区间没有可绘制的持仓成本。").assertExists()
    }

    @Test fun leavingTradeDuringAssistantCheckCancelsThePendingShare() {
        var detail by mutableStateOf(true)
        var cancelled = false
        ui.setContent { BotTheme {
            if (detail) FoliantTradeDetail(7, { _, _ -> trade(7) }, {
                try { kotlinx.coroutines.awaitCancellation() } finally { cancelled = true }
            }, { fail(it.message) }, { detail = false })
        } }
        val list = ui.onNode(hasScrollToIndexAction())
        ui.onNodeWithText("问助手").assertIsDisplayed()
        ui.onNodeWithText("问助手").performClick()
        ui.onNodeWithText("正在核对账本…").assertIsNotEnabled()
        ui.onNodeWithContentDescription("返回成交记录").performClick()
        ui.runOnIdle { assertTrue(cancelled) }
    }

}
