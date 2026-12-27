package com.shadow.app

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import java.io.File
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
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
    @Test fun tradingResultTakesPriorityOverPrePurchaseGainsAndSurvivesClosingAllPositions() {
        val data = JSONObject("""{"kind":"stocks","daily_pnl":"100.00","daily_pnl_on":"2026-12-15",
            "holdings":[{"code":"000001","mv":1100,"valuation_basis":"quote","quote_as_of":"2026-12-15T15:00:00+08:00","today_pnl":100}],
            "trading_day":{"date":"2026-12-15","net":"-2.00","trade_count":1}}""")
        assertEquals("-2.00", data.assetChange()?.amount?.toPlainString())
        assertEquals(data.assetChange()?.amount, data.stockValuation().dailyPnl)
        data.put("holdings", org.json.JSONArray())
        data.getJSONObject("trading_day").put("net", "197.00")
        val closed = data.stockValuation()
        assertEquals(0.toBigDecimal(), closed.marketValue)
        assertEquals("197.00", closed.dailyPnl?.toPlainString())
        assertTrue(closed.dailyLabel.contains("费税"))
        assertEquals(closed.dailyPnl, data.assetChange()?.amount)
    }

    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val portfolio = """{"mobile_views":["funds","fund-history","fund-plans","snapshots","intraday","market-briefing"],"holdings_count":2,"total_cost":60,"valuation":{"total_mv":74.36,"snap_date":"2026-11-20"},"holdings":[
        {"code":"111111","name":"证券甲","quantity":10,"cost_price":2},{"code":"222222","name":"证券乙","quantity":8,"cost_price":5}]}"""
    private fun render(start: String = "overview", read: FoliantRead, denied: (ApiFailure) -> Unit = { fail(it.message) },
        resolve: (suspend (FundOccurrenceDecision) -> JSONObject)? = null) {
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.55f)) {
                BotTheme { FoliantWorkspace(start, read, denied, {}, {}, {}, resolve) }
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

    @Test fun investmentSearchKeepsVerifiedMatchesWhenOtherSectionsFailAndOffersRetry() = kotlinx.coroutines.runBlocking {
        val grant = FoliantGrant("test", "ledger")
        var retried = false
        var target: Destination? = null
        val rows = investmentOverviewRows("证券", Destination.OverviewSearch, grant, { target = it }, { retried = true }) { path, q ->
            when (path) {
                "portfolio" -> JSONObject(portfolio)
                "trades" -> { assertEquals("证券", q); throw java.io.IOException("offline") }
                "funds" -> throw ApiFailure(503, "retry")
                else -> error(path)
            }
        }
        assertEquals(listOf("证券甲", "证券乙", "基金持仓读取失败，点击重试", "成交记录读取失败，点击重试"), rows.map { it.title })
        rows.first().open()
        assertEquals(Destination.InvestmentHolding("111111", "ledger", Destination.OverviewSearch), target)
        rows[2].open()
        assertTrue(retried)
    }

    @Test fun investmentSearchRejectsAllRowsOnWithdrawalAndDoesNotProbeUnknownViews() = kotlinx.coroutines.runBlocking {
        val grant = FoliantGrant("test", "ledger")
        suspend fun search(read: FoliantRead) = investmentOverviewRows("证券", Destination.OverviewSearch, grant, {}, {}, read)
        for (status in listOf(401, 403)) {
            val denial = runCatching {
                search { path, _ -> when (path) {
                    "portfolio" -> JSONObject(portfolio)
                    "trades" -> JSONObject("""{"records":[]}""")
                    "funds" -> throw ApiFailure(status, "denied")
                    else -> error(path)
                } }
            }.exceptionOrNull()
            assertEquals(status, (denial as? ApiFailure)?.status)
        }
        val calls = mutableSetOf<String>()
        val results = search { path, _ ->
            calls += path
            if (path == "portfolio") JSONObject("""{"holdings":[]}""")
            else JSONObject("""{"records":[{"id":5,"name":"证券甲"}]}""")
        }
        assertEquals(setOf("portfolio", "trades"), calls)
        assertEquals("证券甲", results.single().title)
    }

    @Test fun combinedOverviewKeepsMissingCashSeparateFromTheKnownSum() {
        val read: FoliantRead = { path, _ -> when (path) {
            "portfolio" -> JSONObject(portfolio).apply { getJSONArray("mobile_views").put("combined-assets") }
            "portfolio/combined" -> JSONObject("""{"currency":"CNY","status":"partial","known_total":"225.00","total":null,"components":[
                {"kind":"stocks","amount":"150","position_count":2,"valued_count":2,"dated_count":2,"as_of_to":"2026-11-28"},
                {"kind":"funds","amount":"75","position_count":1,"valued_count":1,"dated_count":1,"as_of_to":"2026-11-26"},
                {"kind":"cash","amount":null,"reason":"missing"}]}""")
            "funds" -> JSONObject("""{"holdings":[]}""")
            else -> error(path)
        } }
        val home = kotlinx.coroutines.runBlocking { investmentReading(read) }
        assertEquals("已知资产合计", home.label)
        assertEquals("225.00", home.value)
        render(read = read)
        scroll("已知资产合计")
        ui.onNodeWithText("¥225.00").assertIsDisplayed()
        capture("合并资产总览")
        scroll("暂无已核验现金余额")
        ui.onNodeWithText("合并总资产").assertDoesNotExist()
        ui.onNodeWithText("¥0.00").assertDoesNotExist()
        scroll("基金")
        ui.onNode(hasText("基金") and hasText("¥75.00") and hasClickAction()).performClick()
        ui.onNodeWithText("基金持仓").assertIsDisplayed()
    }

    @Test fun unavailableCalendarKeepsDatedCashEventsSeparateFromConfirmedBalance() {
        val data = JSONObject("""{"currency":"CNY","components":[{"kind":"cash","amount":"150","reason":"confirmed",
            "as_of_to":"2026-12-17","cash_events_basis":"calendar_unavailable",
            "cash_events":{"date":"2026-12-18","dividend":"7.25"}}]}""")
        ui.setContent { BotTheme { CombinedCashDetail(data) } }
        ui.onNodeWithText("¥150.00").assertIsDisplayed()
        ui.onNodeWithText("交易日历暂不可用，账户流水按核算日查询。").assertIsDisplayed()
        ui.onNodeWithText("2026-12-18 · 账户已确认流水").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("7.25 元").performScrollTo().assertIsDisplayed()
    }

    @Test fun cashDetailKeepsRefreshAndBackAboveTheScrollableBody() {
        var cashReads = 0
        render(read = { path, _ -> when (path) {
            "portfolio" -> JSONObject(portfolio).apply { getJSONArray("mobile_views").put(COMBINED_ASSET_VIEW) }
            COMBINED_ASSET_PATH -> {
                val balance = 100 + ++cashReads
                JSONObject("""{"currency":"CNY","total":"$balance","components":[
                    {"kind":"cash","amount":"$balance","reason":"confirmed","as_of_to":"2026-11-28"}]}""")
            }
            else -> error(path)
        } })
        scroll("现金")
        ui.onNode(hasText("现金") and hasClickAction()).performClick()
        val refresh = ui.onNodeWithContentDescription("刷新现金余额").assertIsDisplayed()
        val body = ui.onNodeWithText("账本现金余额").assertIsDisplayed()
        assertTrue(body.getUnclippedBoundsInRoot().top >= refresh.getUnclippedBoundsInRoot().bottom)
        ui.onNodeWithText("¥102.00").assertIsDisplayed()
        refresh.performTouchInput { click() }
        ui.onNodeWithText("¥103.00").assertIsDisplayed()
        ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .performTouchInput { swipeDown() }
        ui.onNodeWithText("¥104.00").assertIsDisplayed()
        ui.onNodeWithContentDescription("返回").performTouchInput { click() }
        ui.onNodeWithText("投资概览").assertIsDisplayed()
        ui.onNodeWithText("账本现金余额").assertDoesNotExist()
        scroll("现金")
        ui.onNode(hasText("现金") and hasText("¥104.00")).assertIsDisplayed()
        assertEquals(4, cashReads)
    }

    @Test fun aForbiddenCombinedReadRetractsTheCashBalanceAndLeavesStockAccessAvailable() {
        var allowed = true
        val deniedMessage = "当前账本未开放合并资产。"
        render(read = { path, _ -> when (path) {
            "portfolio" -> JSONObject(portfolio).apply { getJSONArray("mobile_views").put(COMBINED_ASSET_VIEW) }
            COMBINED_ASSET_PATH -> {
                if (!allowed) throw ApiFailure(403, deniedMessage)
                JSONObject("""{"currency":"CNY","total":"125","components":[{"kind":"cash","amount":"125"}]}""")
            }
            else -> error(path)
        } })
        scroll("现金")
        ui.onNode(hasText("现金") and hasClickAction()).assertIsDisplayed().performClick()
        ui.onNodeWithText("¥125.00").assertIsDisplayed()
        ui.runOnIdle { allowed = false }
        ui.onNodeWithContentDescription("刷新现金余额").performClick()
        ui.onNodeWithText(deniedMessage).assertIsDisplayed()
        ui.onNodeWithText("¥125.00").assertDoesNotExist()
        back()
        scroll(deniedMessage)
        ui.onNodeWithText("¥125.00").assertDoesNotExist()
        ui.onNode(hasText("持仓") and hasClickAction()).performClick()
        ui.onNodeWithText("股票持仓").assertIsDisplayed()
    }

    @Test fun overviewFallsBackToStocksWhenAdvertisedCombinedAssetsAreUnavailable() {
        val requests = mutableListOf<String>()
        val reading = kotlinx.coroutines.runBlocking {
            investmentReading(read = { path, _ ->
                requests += path
                if (path == COMBINED_ASSET_PATH) throw com.shadow.bot.ApiFailure(503, "合并估值暂不可用")
                check(path == "portfolio")
                JSONObject(portfolio)
            }, views = setOf(COMBINED_ASSET_VIEW))
        }
        assertEquals(listOf(COMBINED_ASSET_PATH, "portfolio"), requests)
        assertTrue(reading.label.orEmpty().startsWith("股票 · "))
        assertTrue(reading.value.isNotBlank())
    }

    @Test fun fundSkipSendsTheSelectedRevisionAndReloadsPendingRows() {
        val occurrence = "a".repeat(64)
        val revision = "b".repeat(64)
        val captured = mutableListOf<FundOccurrenceDecision>()
        var reads = 0
        render("plans", read = { path, _ -> when (path) {
            "me" -> JSONObject("""{"mobile_views":["fund-plans"]}""")
            "fund-plans" -> {
                reads++
                val pending = if (captured.isEmpty()) """[{"occurrence_id":"$occurrence","revision":"$revision","name":"示例定投",
                    "execution_date":"2024-01-02","currency":"USD","amount":100,"status":"pending","actions":["confirm","skip"]}]""" else "[]"
                JSONObject("""{"plans":[],"pending":$pending}""")
            }
            else -> error(path)
        } }, resolve = { request ->
            captured += request
            if (captured.size == 1) throw com.shadow.bot.ApiFailure(503, "暂未收到期次回执。")
            JSONObject().put("occurrence_id", occurrence).put("status", "cancelled").put("confirmed_amount", "0.00")
        })
        ui.onNodeWithText("待确认").performClick()
        scroll("确认实际成交")
        ui.onNodeWithText("确认实际成交").performClick()
        ui.onNodeWithText("实际金额（USD，含费用）").assertExists()
        ui.onNodeWithText("确认入账").performClick()
        ui.onNodeWithText("请填写有效的成交净值", substring = true).assertIsDisplayed()
        ui.onNodeWithText("取消").performClick()
        assertTrue(captured.isEmpty())
        scroll("跳过本期")
        ui.onNodeWithText("跳过本期").performClick()
        ui.onNodeWithText("确认跳过").performClick()
        ui.onNodeWithText("暂未收到期次回执。").assertIsDisplayed()
        ui.onNodeWithText("确认跳过").performClick()
        ui.waitUntil(5000) { reads == 2 }
        scroll("暂无待确认期次。")
        ui.onNodeWithText("已跳过本期定投。").assertExists()
        scroll("关闭提示")
        ui.onNodeWithText("关闭提示").performClick()
        ui.onNodeWithText("已跳过本期定投。").assertDoesNotExist()
        assertEquals(2, captured.size)
        val request = captured.first()
        assertEquals(request.requestKey, captured.last().requestKey)
        assertEquals(occurrence, request.occurrenceId)
        assertEquals(revision, request.body.getString("revision"))
        assertEquals("skip", request.body.getString("action"))
        assertFalse(request.body.has("receipt"))
        assertTrue(request.requestKey.matches(Regex("dca_[a-f0-9]{32}")))
    }

    @Test fun fundReceiptRequiresConsistentDatedEvidenceBeforeSending() {
        val execution = java.time.LocalDate.parse("2024-01-02")
        val target = FundOccurrenceTarget("a".repeat(64), "b".repeat(64), "示例", execution, "100.00".toBigDecimal(),
            listOf(FundOccurrenceAction.Confirm))
        val defaults = FundReceiptDraft.from(target)
        assertEquals("100", defaults.amount)
        assertEquals("0", defaults.fee)
        assertEquals("", defaults.confirmation)
        assertEquals("40", defaults.copy(nav = "2.45", fee = "2").suggestedShares())
        assertEquals("100", defaults.copy(nav = "1", shares = "").unfilledSuggestedShares())
        assertNull(defaults.copy(nav = "1", shares = "100.00").unfilledSuggestedShares())
        val nextApplication = defaults.copy(navDate = "2024-01-04").withApplicationDate("2024-01-03")
        assertEquals("2024-01-04", nextApplication.navDate)
        assertEquals("2024-01-03", nextApplication.settlement)
        val valid = FundReceiptDraft(amount = "100.00", nav = "2.45", shares = "40", fee = "2",
            application = "2024-01-02", navDate = "2024-01-02", confirmation = "2024-01-03", settlement = "2024-01-02")
        val receipt = valid.receipt(target, execution.plusDays(1))
        assertEquals("100", receipt.getString("amount"))
        assertEquals("2024-01-03", receipt.getString("confirmation_date"))
        assertTrue(runCatching { valid.copy(nav = "3").receipt(target, execution.plusDays(1)) }.isFailure)
        assertTrue(runCatching { valid.copy(fee = "").receipt(target, execution.plusDays(1)) }.isFailure)
        assertTrue(runCatching { valid.receipt(target, execution) }.isFailure)
        val grouped = valid.copy(amount = " 1,000.00 ", nav = " 6.50 ", shares = "153.84", fee = " 0 ")
        val larger = target.copy(remaining = "1000".toBigDecimal())
        assertEquals("153.84", grouped.receipt(larger, execution.plusDays(1)).getString("shares"))
        assertTrue(runCatching { grouped.copy(shares = "153.83").receipt(larger, execution.plusDays(1)) }.isFailure)
        assertTrue(runCatching { grouped.copy(amount = "10,00.00").receipt(larger, execution.plusDays(1)) }.isFailure)
    }

    @Test fun staleFundOccurrenceReloadsTheAgendaAndCannotResubmitTheOldRevision() {
        val occurrence = "a".repeat(64)
        val old = "b".repeat(64)
        val fresh = "c".repeat(64)
        var reads = 0
        val sent = mutableListOf<String>()
        render("plans", read = { path, _ ->
            when (path) {
                "me" -> JSONObject("""{"mobile_views":["fund-plans"]}""")
                "fund-plans" -> {
                    val revision = if (++reads == 1) old else fresh
                    JSONObject("""{"plans":[],"pending":[{"occurrence_id":"$occurrence","revision":"$revision",
                        "name":"示例定投","amount":"100","execution_date":"2024-01-02","status":"pending","actions":["skip"]}]}""")
                }
                else -> error(path)
            }
        }, resolve = { decision ->
            sent += decision.body.getString("revision")
            throw com.shadow.bot.ApiFailure(409, "定投期次已变化")
        })
        scroll("跳过本期")
        ui.onNodeWithText("跳过本期").performClick()
        ui.onNodeWithText("确认跳过").performClick()
        ui.waitUntil(5000) { reads == 2 }
        ui.onNodeWithText("确认跳过").assertIsNotEnabled()
        ui.onNodeWithText("返回核对期次").performClick()
        scroll("跳过本期")
        ui.onNodeWithText("跳过本期").performClick()
        ui.onNodeWithText("确认跳过").performClick()
        assertEquals(listOf(old, fresh), sent)
    }

    @Test fun openFilteredHoldingAndReturnFromItsTradesToOriginalSearch() {
        val calls = mutableListOf<Pair<String,String>>()
        render(read = { path, query ->
            calls += path to query
            if (path == "portfolio") JSONObject(portfolio) else JSONObject("""{"records":[],"next_cursor":null}""")
        })
        ui.onNodeWithText("投资概览").assertIsDisplayed()
        capture("投资概览")
        ui.runOnIdle { appearancePreferences(ui.activity).edit().putString("theme", "Dark").apply() }
        capture("投资概览-dark")
        ui.runOnIdle { appearancePreferences(ui.activity).edit().putString("theme", "Light").apply() }
        scroll("证券乙")
        ui.onNodeWithText("成本构成").assertIsDisplayed()
        capture("股票持仓构成")
        ui.onNodeWithText("证券乙").performClick()
        scroll("查看这只证券的成交")
        ui.onNodeWithContentDescription("返回").assertIsDisplayed().performClick()
        scroll("全部持仓")
        ui.onNodeWithText("全部持仓").performClick()
        ui.onNodeWithContentDescription("搜索名称或代码").performTextInput("证券乙")
        ui.onNodeWithText("组合快照市值（元）").assertDoesNotExist()
        scroll("按市值")
        ui.onNodeWithText("按市值").performClick()
        ui.onNodeWithText("证券代码").performClick()
        ui.onNodeWithText("升序").assert(sortDirection("升序"))
        scroll("证券乙")
        capture("股票持仓大字号")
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
        ui.onNodeWithText("升序").assert(sortDirection("升序"))
        assertEquals(1, calls.count { it.first == "portfolio" })
    }

    @Test
    @Config(qualifiers = "w392dp-h800dp-mdpi")
    fun stockCardsShowMarketAndDailyFiguresWithoutHorizontalScrolling() {
        val data = JSONObject(portfolio).apply {
            getJSONArray("holdings").getJSONObject(0).put("pnl", "-5.64").put("pnl_pct", "-0.282")
                .put("price", "1.436").put("mv", "14.36").put("today_pnl", "-0.64")
            getJSONArray("holdings").getJSONObject(1).put("pnl", "20").put("pnl_pct", "0.5")
                .put("price", "7.5").put("mv", "60").put("today_pnl", "2").put("today_change_pct", ".0123")
            for (index in 0..1) getJSONArray("holdings").getJSONObject(index)
                .put("valuation_basis", "quote").put("quote_as_of", "2026-12-03T07:00:00Z")
        }
        ui.setContent { BotTheme { HoldingPages("stocks", "", data, {}, {}, {}) } }
        ui.onNodeWithText("组合市值（元）").assertIsDisplayed()
        ui.onNodeWithText("74.36").assertIsDisplayed()
        ui.onNodeWithText("现持仓较昨收变动（元）").assertIsDisplayed()
        ui.onNodeWithText("+1.36").assertIsDisplayed()
        ui.onNodeWithText("15:00", substring = true).assertIsDisplayed()
        scroll("证券乙")
        ui.onNode(hasText("证券乙") and hasText("+20.00 元") and hasText("+50.00%") and hasText("+1.23%")
            and hasText("现价 7.50", substring = true) and hasText("¥60.00")).assertIsDisplayed()
        scroll("证券甲")
        ui.onNode(hasText("证券甲") and hasText("-5.64 元") and hasText("-28.20%")).assertIsDisplayed()
        ui.onNodeWithText("横向滑动查看全部列").assertDoesNotExist()
        capture("股票持仓卡片")
        ui.runOnIdle { appearancePreferences(ui.activity).edit().putString("theme", "Dark").apply() }
        capture("股票持仓卡片-dark")
        ui.runOnIdle { appearancePreferences(ui.activity).edit().putString("theme", "Light").apply() }
    }

    @Test
    @Config(qualifiers = "w392dp-h800dp-mdpi")
    fun stockSortUsesRawValuesAndKeepsMissingValuesLast() {
        val data = JSONObject(portfolio).apply {
            val positions = getJSONArray("holdings")
            positions.getJSONObject(0).put("mv", "80").put("pnl", "-5.64").put("today_change_pct", "-0.015")
            positions.getJSONObject(1).put("mv", "72").put("pnl", "123456.78").put("today_change_pct", "0.008")
            positions.put(JSONObject().put("code", "333333").put("name", "证券丙"))
        }
        ui.setContent { BotTheme { HoldingPages("stocks", "", data, {}, {}, {}) } }
        fun assertOrder(vararg names: String) {
            val positions = names.map { ui.onNodeWithText(it).getUnclippedBoundsInRoot().top }
            assertTrue(positions.zipWithNext().all { (upper, lower) -> upper < lower })
        }
        fun select(current: String, next: String) {
            scroll("按" + current)
            ui.onNodeWithText("按" + current).performClick()
            ui.onNodeWithText(next).performClick()
        }
        ui.onNodeWithText("降序").assert(sortDirection("降序"))
        assertOrder("证券甲", "证券乙", "证券丙")
        select("市值", "累计盈亏")
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText("+12.35万 元", useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { org.junit.Assert.assertTrue(it(layouts)) }
        assertEquals(1, layouts.single().lineCount)
        assertOrder("证券乙", "证券甲", "证券丙")
        ui.onNodeWithText("降序").performClick()
        assertOrder("证券甲", "证券乙", "证券丙")
        select("累计盈亏", "数量")
        assertOrder("证券甲", "证券乙", "证券丙")
        select("数量", "报价日涨跌幅")
        assertOrder("证券乙", "证券甲", "证券丙")
        ui.onNodeWithText("降序").performClick()
        assertOrder("证券甲", "证券乙", "证券丙")
        select("报价日涨跌幅", "证券代码")
        ui.onNodeWithText("升序").performClick()
        assertOrder("证券丙", "证券乙", "证券甲")
    }

    private fun sortDirection(value: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, value)

    @Test fun quoteFallbackKeepsSavedPriceAndDoesNotClaimDailyProfit() {
        val data = JSONObject(portfolio).apply {
            getJSONArray("holdings").getJSONObject(1).put("pnl", "8").put("price", "6").put("mv", "48")
                .put("valuation_basis", "snapshot").put("valuation_date", "2026-11-20")
        }
        ui.setContent { BotTheme { HoldingPages("stocks", "", data, {}, {}, {}) } }
        ui.onNodeWithText("组合快照市值（元）").assertIsDisplayed()
        ui.onNodeWithText("现持仓较昨收变动（元）").assertDoesNotExist()
        ui.onNode(hasText("证券乙") and hasText("快照价 6.00", substring = true)).assertIsDisplayed()
    }

    @Test fun disclosureFiltersUseTradingDateAndSeparatePnlFromExitsAndNormalDelays() {
        val funds = JSONObject("""{"as_of":"2026-12-18","total_count":3,"valuation_count":3,"total_mv":300,
            "daily_pnl_count":1,"daily_pnl_position_count":4,"confirmed_daily_pnl":0,
            "nav_progress":{"target":"2026-12-18","closed":false,"covered":2,"pending":1,
                "summary":"境外正常待披露 1 只 · 分红拆分待核实 1 只"},
            "holdings":[{"code":"000001","name":"境外示例","state":"pending_disclosure","nav_status":"overseas_pending",
                "nav_note":"境外正常待披露","nav_date":"2026-12-17","mv":100},
                {"code":"000002","name":"分红示例","state":"ready","nav_status":"actions_pending","nav_date":"2026-12-18","mv":100},
                {"code":"000003","name":"普通示例","state":"ready","nav_date":"2026-12-18","mv":100}],
            "exited":[{"code":"000004","name":"清仓示例","exited":true}]}""")
        render("funds", read = { path, _ -> when (path) {
            "me" -> JSONObject("""{"mobile_views":["funds"]}""")
            "funds" -> funds
            else -> error(path)
        } })
        scroll("净值已更新 2 / 3 只")
        capture("基金净值进度")
        scroll("1 / 4 只")
        scroll("盈亏覆盖含当日清仓")
        scroll("境外待披露 · 1")
        ui.onNodeWithText("境外待披露 · 1").performScrollTo().assertIsDisplayed().performClick()
        scroll("境外正常待披露")
        capture("境外待披露筛选")
        ui.onNodeWithText("当日清仓 · 清仓示例").assertDoesNotExist()
        ui.onNodeWithText("分红示例").assertDoesNotExist()
        scroll("披露待核对 · 1")
        ui.onNodeWithText("披露待核对 · 1").performScrollTo().performClick()
        scroll("分红示例")
        ui.onNodeWithText("分红示例").performClick()
        scroll("分红拆分待核实")
        scroll("交易日 2026-12-18")
    }

    @Test fun closedDayUsesLastSessionWhileMissingOrInconsistentDiagnosticsFallBackToLegacy() {
        val data = JSONObject("""{"as_of":"2026-12-19","holdings":[{"state":"pending_disclosure","nav_date":"2026-12-18"}],
            "nav_progress":{"target":"2026-12-18","closed":true,"covered":1,"pending":0}}""")
        val row = data.folioRows("holdings").single()
        val progress = requireNotNull(data.fundNavProgress())
        assertEquals("休市 · 最近交易日 2026-12-18", progress.dateLabel)
        assertEquals(FundDisclosure("已披露"), row.fundDisclosure(progress))
        val sunday = requireNotNull(data.put("as_of", "2026-12-20").fundNavProgress())
        assertEquals(FundDisclosure("已披露"), row.put("nav_date", "2026-12-19").fundDisclosure(sunday))
        data.getJSONObject("nav_progress").put("pending", 1)
        assertNull(data.fundNavProgress())
        data.put("nav_progress", JSONObject.NULL)
        assertEquals(FundDisclosure("待披露", DisclosureFilter.Review), row.fundDisclosure(data.fundNavProgress()))
        row.put("nav_status", "nav_overdue")
        assertEquals(FundDisclosure("净值披露超期", DisclosureFilter.Review), row.fundDisclosure(null))
        row.put("nav_status", "new_reason").put("nav_note", "来源说明")
        assertEquals("来源说明", row.fundDisclosure(null)?.label)
    }

    @Test fun delayedFundNavAndInstallmentUseDifferentEvidenceAndSupportBack() {
        render("funds", read = { path, _ -> when (path) {
            "me" -> JSONObject("""{"mobile_views":["funds","fund-history","fund-plans"]}""")
            "funds" -> JSONObject("""{"as_of":"2026-11-20","valuation_count":1,"total_count":2,"fresh_count":1,
                "total_mv":1950.60,"confirmed_daily_pnl":2.6,"holdings":[{"code":"000001","name":"示例指数基金","shares":1500,"mv":1950.60},{"code":"000002","name":"基金乙","shares":12,
                "mv":null,"state":"pending_disclosure","nav_date":"2026-11-18","unknown_cost_history":true}]}""")
            "funds/000002/history" -> JSONObject("""{"code":"000002","transaction_count":1,
                "navs":[{"nav_date":"2026-11-18","unit_nav_kind":"confirmed","unit_nav":1.3456,"acc_nav":2.3456},{"nav_date":"2026-11-17","unit_nav_kind":"confirmed","unit_nav":null},
                    {"nav_date":"2026-11-12","unit_nav_kind":"confirmed","unit_nav":1.312},{"nav_date":"2026-11-10","unit_nav_kind":"confirmed","unit_nav":1.32}],
                "transactions":[{"txn_type":"申购","trade_date":"2026-10-10","amount":10,"history_status":"legacy_unverified"}]}""")
            "fund-plans" -> JSONObject("""{"plans":[{"id":4,"code":"000002","name":"基金乙","period":"weekly",
                "day_of":5,"enabled":1,"amount":100}],"pending":[{"occurrence_id":"sample","plan_id":4,
                "code":"000002","scheduled_date":"2026-11-20","execution_date":"2026-11-23","status":"partial","amount":100}]}""")
            else -> fail(path).let { JSONObject() }
        } })
        ui.onNodeWithText("基金持仓").assertIsDisplayed()
        ui.onNodeWithText("¥1,950.60").assertIsDisplayed()
        ui.onNodeWithText("核算日期 · " + shortDay("2026-11-20")).assertIsDisplayed()
        ui.onNodeWithText("+2.60 元").assertIsDisplayed()
        capture("基金持仓")
        scroll("披露待核对 · 1")
        ui.onNodeWithText("披露待核对 · 1").performScrollTo().assertIsDisplayed().performClick()
        scroll("基金乙")
        ui.onAllNodesWithText("示例指数基金").assertCountEquals(0)
        ui.onNodeWithText("基金乙").performClick()
        scroll("披露日期")
        scroll("2026-11-18")
        ui.onNodeWithText("2026-11-18").assertIsDisplayed()
        scroll("查看历史披露与流水")
        ui.onNodeWithText("查看历史披露与流水").performClick()
        ui.onNodeWithText("基金乙 · 000002").assertIsDisplayed()
        scroll("记录不足，暂不绘图")
        capture("基金历史净值")
        scroll("1.3456")
        val rowTop = listOf("2026-11-18", "1.3456", "累计净值 2.3456").map { label ->
            ui.onNodeWithText(label).getUnclippedBoundsInRoot().top
        }
        assertTrue(rowTop.zipWithNext().all { (upper, lower) -> upper < lower })
        scroll("1.3120")
        ui.onAllNodesWithText("1.3120").assertCountEquals(1)
        scroll("1.3200")
        scroll("基金流水")
        ui.onNodeWithText("基金流水").performClick()
        scroll("历史流水 · 尚未核验")
        back()
        back()
        ui.onNodeWithText("定投").assertIsDisplayed().performClick()
        ui.onNodeWithText("待确认").performClick()
        scroll("100 元 · 部分确认")
        ui.onNodeWithText("基金乙").assertIsDisplayed()
        ui.onNodeWithText("000002").assertIsDisplayed()
        capture("待确认定投日程")
        ui.onNodeWithText("100 元 · 部分确认").performClick()
        scroll("每周五")
        ui.onNodeWithText("每周五").assertIsDisplayed()
        capture("定投周期")
        back()
        back()
        ui.onNodeWithText("基金持仓").assertIsDisplayed()
        ui.onNodeWithText("基金").assertIsSelected()
    }

    @Test fun stockValuationUsesQuotesAndMatchingSnapshotsAndShowsCoverageForUnknownRows() {
        val data = JSONObject("""{"holdings_count":3,"valuation":{"total_mv":900,"snap_date":"2026-11-30"},"holdings":[
            {"code":"111111","valuation_basis":"quote","quote_as_of":"2026-12-01T07:00:00Z","mv":200,"today_pnl":12},
            {"code":"222222","valuation_basis":"snapshot","valuation_date":"2026-11-30","mv":150},{"code":"333333"}]}""")
        val partial = data.stockValuation()
        assertEquals(350.toBigDecimal(), partial.marketValue)
        assertEquals("已估值持仓市值", partial.marketLabel)
        assertTrue("已估值 2/3 只" in partial.marketNotes)
        assertEquals(12.toBigDecimal(), partial.dailyPnl)
        assertEquals("已报价持仓较昨收变动", partial.dailyLabel)
        data.getJSONArray("holdings").getJSONObject(2).put("mv", 50).put("valuation_basis", "quote")
            .put("quote_as_of", "2026-11-30T07:00:00Z").put("today_pnl", 1)
        val complete = data.stockValuation()
        assertEquals(400.toBigDecimal(), complete.marketValue)
        assertEquals("组合市值", complete.marketLabel)
        assertTrue("报价日期不一" in complete.marketNotes)
        assertEquals(12.toBigDecimal(), complete.dailyPnl)
        assertTrue(complete.marketNotes.any { it.contains("较昨收变动覆盖 1/3 只") })
    }

    @Test fun sameDayQuoteCoverageDoesNotCountAnUndisclosedProfitAsZero() {
        val data = JSONObject("""{"holdings":[
            {"valuation_basis":"quote","quote_as_of":"2026-12-02T07:00:00Z","mv":200,"today_pnl":0},
            {"valuation_basis":"quote","quote_as_of":"2026-12-02T14:55:00+08:00","mv":150,"today_pnl":null}]}""")
        val partial = data.stockValuation()
        assertEquals(0.toBigDecimal(), partial.dailyPnl)
        assertTrue(partial.marketNotes.any { it.contains("较昨收变动覆盖 1/2 只") })
        data.getJSONArray("holdings").getJSONObject(1).put("today_pnl", 2)
        val complete = data.stockValuation()
        assertEquals(2.toBigDecimal(), complete.dailyPnl)
        assertFalse(complete.marketNotes.any { it.contains("较昨收变动覆盖") })
    }

    @Test fun newAssetResponsesDistinguishSecuritiesOnlyAndUseCurrentValuations() {
        val combined = JSONObject("""{"currency":"CNY","total":"225.00","total_scope":"securities_only","components":[
            {"kind":"stocks","amount":"150"},{"kind":"funds","amount":"75"},{"kind":"cash","amount":null}]}""")
        assertEquals("股票与基金合计", combined.combinedAssetSummary()?.label)
        assertEquals("现金余额尚未记录", combined.combinedAssetSummary()?.note)
        val stock = JSONObject("""{"holdings_count":2,"holdings":[{},{}],"valuation":{"total_mv":900},
            "current_valuation":{"total_mv":null,"known_mv":null,"status":"unavailable"}}""")
        assertNull(stock.stockValuation().marketValue)
    }

    @Test fun morningBriefingShowsPartialHoldingSignalsAndOpensTheirSymbol() {
        var opened: String? = null
        ui.setContent {
            BotTheme {
                FoliantMarketBriefingView({ _, _ -> JSONObject("""{"saved_at":1700000000,"holding_signals_status":"partial",
                    "sell":[{"code":"SZ000001","name":"样例持仓","score":2,"reasons":["破位"]}],
                    "hold_buy":[{"code":"600001","reason":"回踩企稳"}]}""") }, { fail(it.message) }, openStock = { opened = it })
            }
        }
        scroll("持仓提醒")
        ui.onNodeWithText("持仓提醒").performClick()
        scroll("部分持仓未完成扫描。")
        scroll("破位")
        ui.onNodeWithText("破位").performClick()
        assertEquals("SZ000001", opened)
        scroll("回踩企稳")
    }

    @Test fun marketAllocationKeepsKnownValuesWhenOneHoldingIsMissing() {
        render(read = { path, _ ->
            assertEquals("portfolio", path)
            JSONObject(portfolio).apply {
                getJSONArray("holdings").getJSONObject(0).put("mv", "60").put("valuation_basis", "quote")
            }
        })
        scroll("已估值市值构成")
        ui.onNodeWithText("覆盖 1 / 2 只 · 按已估值市值计算占比").assertIsDisplayed()
        ui.onNodeWithText("成本构成").assertDoesNotExist()
    }
    @Test fun pendingInstallmentWithNoMatchingPlanRetainsItsOwnCode() {
        val data = JSONObject("""{"plans":[{"id":2,"code":"000002","name":"另一只基金","enabled":1}],
            "pending":[{"plan_id":2,"code":"000009","execution_date":"2026-11-23","amount":35}]}""")
        ui.setContent { BotTheme { FundPlanPages("", data, { fail(it) }, {}) } }
        ui.onNodeWithText("待确认").performClick()
        ui.onNodeWithText("000009").assertIsDisplayed()
        ui.onNodeWithText("另一只基金").assertDoesNotExist()
        ui.onNodeWithText("35 元 · 待确认").assertIsDisplayed()
    }

    @Test fun sparseMoneyFundPreservesReportedRatesAndUntypedOlderDisclosures() {
        val history = JSONObject("""{"code":"000003","navs":[
            {"nav_date":"2026-11-22","unit_nav":1,"unit_nav_kind":"accounting_reference","reported_unit_nav":"1.0000","income_per_10000":"-0.000012345678901234","yield_7d":"1.234567890123450"},
            {"nav_date":"2026-11-21","unit_nav":1,"unit_nav_kind":"accounting_reference","income_per_10000":"0","yield_7d":null},
            {"nav_date":"2026-11-20","unit_nav":1,"acc_nav":1.03},
            {"nav_date":"2026-11-19","unit_nav":1,"unit_nav_kind":"accounting_reference","yield_7d":"0"}],"transactions":[]}""")
        render("funds", read = { path, _ -> when (path) {
            "me" -> JSONObject("""{"mobile_views":["funds","fund-history"]}""")
            "funds" -> JSONObject("""{"holdings":[{"name":"货币基金样本","code":"000003","nav":1,"unit_nav_kind":"accounting_reference","reported_unit_nav":"1.0000","yield_7d":"1.234567890123450"}]}""")
            "funds/000003/history" -> history
            else -> error(path)
        } })
        scroll("货币基金样本")
        ui.onNodeWithText("货币基金样本").performClick()
        scroll("1.0000 元")
        scroll("1.234567890123450%")
        scroll("查看历史披露与流水")
        ui.onNodeWithText("查看历史披露与流水").performClick()
        scroll("记录不足，暂不绘图")
        ui.onNodeWithText("每万份收益走势").assertDoesNotExist()
        scroll("-0.000012345678901234")
        val reading = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText("-0.000012345678901234", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { getLayout -> org.junit.Assert.assertTrue(getLayout(reading)) }
        assertEquals(1, reading.single().lineCount)
        scroll("1.234567890123450%")
        capture("货币基金历史披露")
        scroll("会计参考值 1.0000")
        scroll("未披露")
        scroll("已存披露值（口径未注明） 1")
        scroll("累计栏原值 1.03")
        scroll("0%")
    }

    @Test fun missingUnitCostShowsOnlyTheKnownPortionAndSuppressesWeights() {
        val data = JSONObject(portfolio)
        data.getJSONArray("holdings").getJSONObject(0).put("cost_price", JSONObject.NULL)
        render(read = { _, _ -> data })
        scroll("已知持仓成本 · 40 元（1 / 2 只）")
        ui.onAllNodes(hasText("成本占比", substring = true)).assertCountEquals(0)
        scroll("全部持仓")
        ui.onNodeWithText("全部持仓").performClick()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("成本已知 1 / 2 只", substring = true))
        scroll("按市值")
        ui.onNodeWithText("按市值").performClick()
        ui.onNodeWithText("成本金额").performClick()
        scroll("证券甲")
        ui.onNode(hasText("证券甲") and hasText("持仓成本 —")).assertIsDisplayed()
    }

    @Test fun intradayObservationsKeepTheSavedActionAndDataQualityTogether() {
        render("intraday", read = { path, _ -> when (path) {
            "me" -> JSONObject("""{"mobile_views":["intraday"]}""")
            "intraday" -> JSONObject("""{"trade_date":"2026-11-20","generated_at":"2026-11-20T11:21:00+08:00",
                "status":"partial","holdings":[{"name":"样本甲","symbol":"111111","action_cn":"观察","reason":"等待确认","price_actionable":false},
                {"name":"样本乙","symbol":"222222","action_cn":"观察","reason":"等待披露","price_actionable":true}],
                "formal_top5":[],"formal_top15_watch":[]}""")
            else -> error(path)
        } })
        scroll("数据不全")
        ui.onNodeWithText("盘中观察").assertIsDisplayed()
        scroll("观察 · 2 只")
        ui.onNodeWithText("观察 · 2 只").assertIsDisplayed()
        scroll("报价条件未满足")
        ui.onNodeWithText("盘中观察").assertIsDisplayed()
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        listOf("持仓股", "正式候选", "观察名单").forEach { ui.onNodeWithText(it).assertIsDisplayed() }
        capture("盘中观察分组")
        scroll("报价条件未满足 · 1")
        ui.onNodeWithText("报价条件未满足 · 1").performClick()
        scroll("观察 · 1 只")
        ui.onNodeWithText("观察 · 2 只").assertDoesNotExist()
        scroll("观察名单")
        ui.onNodeWithText("观察名单").performClick()
        scroll("这份快照没有观察名单记录。")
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
        ui.onNodeWithText("基金").assertDoesNotExist()
        ui.onNodeWithText("成交").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("暂无成交记录").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf("portfolio", "trades"), calls)
    }

}
