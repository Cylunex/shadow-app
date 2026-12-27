package com.shadow.app

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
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
import java.time.LocalDate
import java.time.ZoneId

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

    @Test fun sellShowsRealizedResultSourceAndNoteOnSmallScreen() {
        val row = trade(19).put("trade_type","卖出").put("profit_loss",-17.28)
            .put("commission", "1.2").put("tax", "0")
            .put("source","ui_manual").put("note","分批卖出")
        ui.setContent { BotTheme { FoliantTradeDetail(19L, { _, _ -> row }, {}, {}, {}) } }
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("分批卖出"))
        ui.onNodeWithText("手动录入").assertExists()
        ui.onNodeWithText("已实现盈亏（元）").assertExists()
        ui.onNodeWithText("1.20").assertExists()
        ui.onNodeWithText("0.00").assertExists()
        ui.onNodeWithText("8.1265").assertExists()
        ui.onNodeWithText("17.28", substring = true).assertExists()
        capture("sell-details")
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
        ui.onNodeWithContentDescription("刷新成交详情").assertIsDisplayed().performClick()
        capture("foliant-trade-detail-large")
        ui.onNodeWithText("问助手").assertIsDisplayed()
        assertNull(asked)
        ui.onNodeWithText("问助手").performClick()
        assertEquals(33L, asked)
        ui.onNodeWithContentDescription("返回成交记录").performClick()
        ui.waitUntil(5_000) { ui.onAllNodesWithText("示例股票 33").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("示例股票 33").assertIsDisplayed()
        assertEquals(listOf("trades","trades?cursor=$cursor","trades/33","trades/33"), calls.map { it.first })
        assertTrue(calls.filter { !it.first.startsWith("trades/") }.all { it.second == "000001" })
    }

    @Test fun dailyTotalsSeparateLoadedSidesAndKeepMissingAmountsUnknown() {
        var opened: Long? = null
        val orders = JSONArray().put(trade(33).put("amount", 1200)).put(trade(32).put("trade_type", "卖出").put("amount", JSONObject.NULL))
        ui.setContent { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.55f)) {
            BotTheme { FoliantTradesBrowser("", { _, _ -> JSONObject().put("records", orders) },
                { opened = it }, { fail(it.message) }) }
        } }
        ui.onNodeWithText("买入 1 笔 · 1,200.00 元").assertIsDisplayed()
        ui.onNodeWithText("卖出 1 笔 · 金额未完整").assertIsDisplayed()
        ui.onNodeWithText("净买入成交额", substring = true).assertDoesNotExist()
        ui.onNodeWithText("示例股票 33").assertDoesNotExist()
        capture("按日成交汇总")
        ui.onNodeWithText("查看逐笔明细").performClick()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("示例股票 32"))
        ui.onNodeWithText("示例股票 32").performClick()
        assertEquals(32L, opened)
    }

    @Test
    @Config(qualifiers = "w392dp-h800dp-mdpi")
    fun recentSellFilterSkipsNonmatchingPagesAndUsesShanghaiDates() {
        val today = LocalDate.now(ZoneId.of("Asia/Shanghai"))
        val first = trade(4).put("trade_time", "${today.minusDays(1)}T15:01:00+08:00")
        val boundary = trade(3).put("trade_type", "卖出").put("trade_time", "${today.minusDays(7)}T16:01:00Z")
        val older = trade(2).put("trade_type", "卖出").put("trade_time", "${today.minusDays(7)}T15:59:00Z")
        val calls = mutableListOf<Pair<String, String>>()
        val cursor = "v1.123.4"
        ui.setContent {
            BotTheme {
                FoliantTradesBrowser("000001", { path, query ->
                    calls += path to query
                    when (path) {
                        "trades" -> JSONObject().put("records", JSONArray().put(first)).put("next_cursor", cursor)
                        "trades?cursor=$cursor" -> JSONObject().put("records", JSONArray().put(boundary).put(older))
                            .put("next_cursor", "v1.122.2")
                        else -> error("Already past the selected range: $path")
                    }
                }, {}, { fail(it.message) })
            }
        }
        ui.onNodeWithText("全部日期").performClick()
        ui.onNodeWithText("近一周").performClick()
        ui.onNodeWithText("全部方向").performClick()
        ui.onNodeWithText("卖出").performClick()
        ui.waitUntil(5_000) { ui.onAllNodesWithText("示例股票 3").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(today.minusDays(6).toString()).assertIsDisplayed()
        ui.onNode(hasText("示例股票 3") and hasText("8.1265") and hasText("100") and hasText("812.65")).assertIsDisplayed()
        ui.onNodeWithText("示例股票 4").assertDoesNotExist()
        ui.onNodeWithText("示例股票 2").assertDoesNotExist()
        ui.onNodeWithText("更多成交").assertDoesNotExist()
        assertEquals(listOf("trades" to "000001", "trades?cursor=$cursor" to "000001"), calls)
        ui.onNode(hasClickAction() and hasText("卖出") and !hasText("示例股票 3")).performClick()
        ui.onNodeWithText("全部方向").performClick()
        ui.waitUntil(5_000) { ui.onAllNodesWithText("更多成交").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("更多成交").performClick()
        ui.onNodeWithText("示例股票 4").assertIsDisplayed()
        ui.onNodeWithText("示例股票 3").assertIsDisplayed()
        capture("成交记录表")
        ui.runOnIdle { appearancePreferences(ui.activity).edit().putString("theme", "Dark").apply() }
        capture("成交记录表-dark")
        ui.runOnIdle { appearancePreferences(ui.activity).edit().putString("theme", "Light").apply() }
    }

    @Test fun supportedTradingEndpointReceivesDateDirectionAndCursorTogether() {
        val day = LocalDate.now(ZoneId.of("Asia/Shanghai"))
        val period = "start_on=${day.minusDays(6)}&end_on=$day"
        val cursor = "v1.123.4"
        val calls = mutableListOf<String>()
        ui.setContent {
            BotTheme {
                FoliantTradesBrowser("000001", { path, _ ->
                    calls += path
                    val rows = JSONArray()
                    if (path == "trades?$period&direction=sell") rows.put(trade(4).put("trade_time", "${day}T09:30:00+08:00").put("trade_type", "卖出"))
                    if (path == "trades?cursor=$cursor&$period&direction=sell") rows.put(trade(3).put("trade_time", "${day}T09:29:00+08:00").put("trade_type", "卖出"))
                    JSONObject().put("records", rows).put("next_cursor", if (path == "trades?$period&direction=sell") cursor else JSONObject.NULL)
                }, {}, { fail(it.message) }, serverFilters = true)
            }
        }
        ui.onNodeWithText("全部日期").performClick()
        ui.onNodeWithText("近一周").performClick()
        ui.onNodeWithText("全部方向").performClick()
        ui.onNodeWithText("卖出").performClick()
        ui.waitUntil(5_000) { ui.onAllNodesWithText("示例股票 4").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("更多成交").performScrollTo().performClick()
        ui.onNodeWithText("示例股票 3").assertExists()
        assertTrue("trades?cursor=$cursor&$period&direction=sell" in calls)
        assertTrue(calls.all(::validFoliantTradePagePath))
        assertFalse(validFoliantTradePagePath("trades?direction=sell&direction=buy"))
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

    @Test
    @Config(qualifiers = "w392dp-h800dp-mdpi")
    fun aRefreshWithSixNonmatchingPagesReplacesTheOldResultBeforeMore() {
        var updated = false
        val reads = mutableListOf<String>()
        ui.setContent { BotTheme {
            FoliantTradesBrowser("000001", { path, _ ->
                reads += path
                val page = path.substringAfterLast('.', "0").toInt()
                val row = when {
                    !updated -> trade(10).put("trade_type", "卖出")
                    page < 6 -> trade(20 + page)
                    else -> trade(30).put("trade_type", "卖出")
                }
                JSONObject().put("records", JSONArray().put(row))
                    .put("next_cursor", if (updated && page < 6) "v1.123.${page + 1}" else JSONObject.NULL)
            }, {}, { fail(it.message) })
        } }
        ui.onNodeWithText("全部方向").performClick()
        ui.onNode(hasText("卖出") and hasAnyAncestor(isPopup())).performClick()
        ui.waitUntil(5_000) { ui.onAllNodesWithText("示例股票 10").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("示例股票 10").assertExists()
        ui.runOnIdle { updated = true; reads.clear() }
        val refresh = ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions)).fetchSemanticsNode()
            .config[SemanticsActions.CustomActions].single { it.label == "刷新成交记录" }
        ui.runOnIdle { assertTrue(refresh.action()) }
        ui.onNodeWithText("更多成交").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("示例股票 10").assertDoesNotExist()
        assertEquals(6, reads.size)
        ui.onNodeWithText("更多成交").performClick()
        ui.onNodeWithText("示例股票 30").assertExists()
        ui.onNodeWithText("示例股票 10").assertDoesNotExist()
    }

    @Test fun sparseLocalFilterRestoresBeyondSixPagesAndBoundsUncachedReads() {
        val pages = mutableMapOf<Pair<String, String>, JSONObject>()
        var selected by mutableStateOf<Long?>(null)
        var reads = 0
        val read: FoliantRead = { path, _ ->
            reads++
            val index = path.substringAfterLast('.', "0").toInt()
            val row = trade(20 - index)
            if (index == 6) row.put("trade_type", "卖出")
            JSONObject().put("records", JSONArray().put(row))
                .put("next_cursor", if (index < 6) "v1.123.${index + 1}" else JSONObject.NULL)
        }
        ui.setContent { BotTheme {
            val holder = rememberSaveableStateHolder()
            if (selected == null) holder.SaveableStateProvider("trades") {
                FoliantTradesBrowser("000001", read, { selected = it }, { fail(it.message) }, pages)
            }
        } }
        ui.onNodeWithText("全部方向").performClick()
        ui.onNode(hasText("卖出") and hasAnyAncestor(isPopup())).performClick()
        ui.onNodeWithText("更多成交").performScrollTo().performClick()
        ui.onNodeWithText("示例股票 14").performScrollTo().performClick()
        ui.runOnIdle { assertEquals(14L, selected); selected = null }
        ui.onNodeWithText("示例股票 14").assertIsDisplayed().performClick()
        ui.runOnIdle {
            assertEquals(7, reads)
            pages.clear()
            selected = null
        }
        ui.onNodeWithText("更多成交").performScrollTo().performClick()
        ui.onNodeWithText("示例股票 14").assertExists()
        assertEquals(14, reads)
    }

    @Test fun repeatedTradeIdsDoNotDoubleCountOrStopTheLocalScan() {
        ui.setContent { BotTheme {
            FoliantTradesBrowser("", { path, _ ->
                val index = path.substringAfterLast('.', "0").toInt()
                val row = trade(if (index < 2) 21 else 20)
                JSONObject().put("records", JSONArray().put(row).put(row))
                    .put("next_cursor", if (index < 2) "v1.123.${index + 1}" else JSONObject.NULL)
            }, {}, { fail(it.message) })
        } }
        ui.onNodeWithText("更多成交").performScrollTo().performClick()
        ui.onNodeWithText("买入 2 笔 · 1,625.30 元").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("更多成交").assertDoesNotExist()
    }

    @Test fun valueHistoryUsesSnapshotDatesAndSeparatesCostProfitFromChangesInMarketValue() {
        fun point(day: String, value: String, cost: String?, change: Int) = JSONObject()
            .put("snap_date", day).put("total_mv", value).put("total_cost", cost ?: JSONObject.NULL)
            .put("pnl_pct", if (cost == null) JSONObject.NULL else 0.08).put("n_stocks", 3).put("daily_mv_change", change)
        val data = JSONObject().put("currency","CNY").put("records", JSONArray(listOf(
            point("2026-12-01", "1400", "1100", 25),
            point("2026-09-05", "1000", null, 0),
            point("2026-11-15", "1290", "1100", 41),
            point("2026-12-01", "1450", "1180", 60))))
        ui.setContent { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.55f)) {
            BotTheme { FoliantPerformanceView({path,q -> assertEquals("snapshots",path);assertEquals("",q);data}, { fail(it.message) }) }
        } }
        val list = ui.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("估值记录 · 2 份"))
        ui.onNodeWithText("估值记录 · 2 份").assertIsDisplayed()
        list.performScrollToNode(hasContentDescription("更多时间范围"))
        capture("foliant-valuations-large")
        list.performScrollToIndex(0)
        ui.onNodeWithContentDescription("刷新估值").assertIsDisplayed().assertIsEnabled()
        list.performScrollToNode(hasText("记录不足，暂不绘图"))
        list.performScrollToNode(hasText("市值 1,450.00 元"))
        ui.onNodeWithText("市值 1,450.00 元").assertExists()
        list.performScrollToNode(hasText("市值 1,290.00 元"))
        ui.onNode(hasContentDescription("市值趋势", substring = true)).assertDoesNotExist()
        capture("foliant-chart-reading")
        list.performScrollToNode(hasContentDescription("选择趋势指标"))
        ui.onNodeWithContentDescription("选择趋势指标").performClick()
        ui.onNodeWithText("持仓成本").performClick()
        list.performScrollToNode(hasText("持仓成本 1,180.00 元"))
        ui.onNodeWithText("持仓成本 1,180.00 元").assertExists()
        capture("估值成本趋势")
        list.performScrollToNode(hasContentDescription("更多时间范围"))
        ui.onNodeWithContentDescription("更多时间范围").performClick()
        ui.onNodeWithText("全部").performClick()
        list.performScrollToNode(hasText("2026-12-01"))
        ui.onNodeWithText("2026-12-01").performClick()
        list.performScrollToNode(hasText("+8.00%"))
        ui.onNodeWithText("+8.00%").assertIsDisplayed()
        list.performScrollToNode(hasText("扣除净买卖后变动（元）"))
        ui.onNodeWithText("2026-11-15 至 2026-12-01").performScrollTo().assertIsDisplayed()
        ui.onNodeWithContentDescription("返回估值历史").performClick()
        list.performScrollToNode(hasText("2026-09-05"))
        ui.onNodeWithText("2026-09-05").performClick()
        ui.onNodeWithText("单日估值").assertIsDisplayed()
        ui.onNodeWithText("扣除净买卖后变动（元）").assertDoesNotExist()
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
            "2026-11-25 · 市值 1,360.00 元"))
        ui.onNodeWithText("1,360.00 元").assertIsDisplayed()
        ui.onNodeWithText("虚线跨过该指标无数值的记录").assertDoesNotExist()
        capture("估值连续面积")
        ui.onNodeWithContentDescription("选择趋势指标").performScrollTo().performClick()
        ui.onNodeWithText("持仓成本").performClick()
        ui.onNodeWithText("所选区间暂无持仓成本记录").assertExists()
    }

    @Test fun scrubUsesCalendarDistanceAcrossMissingQuotesAndClampsToTheObservedRange() {
        val days = doubleArrayOf(1.0, 2.0, 8.0, 10.0)
        assertEquals(0, nearestInvestmentSample(days, -1.0))
        assertEquals(1, nearestInvestmentSample(days, 2.0))
        assertEquals(1, nearestInvestmentSample(days, 5.0))
        assertEquals(2, nearestInvestmentSample(days, 5.1))
        assertEquals(3, nearestInvestmentSample(days, 14.0))
    }

    @Test fun denseChartStepsOverGapsWithoutAveragingValuations() {
        val last = LocalDate.of(2026, 1, 10)
        val points = (0..89).map { i ->
            last.minusDays((89 - i).toLong()) to (100000 + i * 12 + (i * 31 % 43) * 6).toBigDecimal().takeUnless { i == 88 }
        }
        ui.setContent { BotTheme { DatedInvestmentChart(points, "市值", " 元") } }
        ui.onNodeWithContentDescription("下一个数据点").assertIsNotEnabled()
        ui.onNodeWithContentDescription("上一个数据点").performClick()
        val chart = ui.onNode(hasContentDescription("市值趋势", substring = true))
        chart.assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription,
            "2026-01-08 · 市值 ${points[87].second!!.investmentText()} 元"))
        capture("valuation-90")
    }

    @Test fun snapshotTrendConnectsHolidayDatesAndMarksOnlyExplicitEmptyValues() {
        val dates = listOf("2026-09-30", "2026-10-08", "2026-10-09", "2026-10-12", "2026-10-13")
            .map(java.time.LocalDate::parse)
        val values = listOf(1, 2, 3, 4, 5).map { it.toBigDecimal() }
        val points = dates.zip(values)
        val emptyDate = androidx.compose.runtime.mutableStateOf<java.time.LocalDate?>(null)
        ui.setContent { BotTheme {
            DatedInvestmentChart(points.map { (day, value) -> day to value.takeUnless { day == emptyDate.value } }, "市值", " 元")
        } }
        ui.onNodeWithText("虚线跨过该指标无数值的记录").assertDoesNotExist()
        ui.runOnIdle { emptyDate.value = dates[2] }
        val chart = ui.onNode(hasContentDescription("市值趋势", substring = true))
        chart.performTouchInput { swipe(centerRight, centerLeft, durationMillis = 450) }
        chart.assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription,
            "2026-09-30 · 市值 1 元"))
        ui.onNodeWithText("虚线跨过该指标无数值的记录").assertIsDisplayed()
    }

    @Test fun lossChartKeepsZeroAsReferenceAndLabelsItsActualHigh() {
        val start = LocalDate.of(2026, 11, 2)
        val points = listOf("-8.00", "-2.00", "-4.00", "-3.00").mapIndexed { index, value ->
            start.plusDays(index.toLong()) to value.toBigDecimal()
        }
        ui.setContent { BotTheme { DatedInvestmentChart(points, "持仓盈亏率", "%", showZero = true) { it.toPlainString() } } }
        ui.onNodeWithText("区间高 -2.00% · 低 -8.00%").assertIsDisplayed()
        ui.onNodeWithText("-4.00%").assertIsDisplayed()
        ui.onNodeWithText("参考线 · 0%").assertIsDisplayed()
        ui.onNodeWithText("高 0.00%").assertDoesNotExist()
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
