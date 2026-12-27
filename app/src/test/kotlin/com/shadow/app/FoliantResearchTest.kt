package com.shadow.app

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.shadow.bot.ApiFailure
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-mdpi", application = Application::class)
class FoliantResearchTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private fun render(start: String, read: FoliantRead) {
        ui.setContent {
            BotTheme { Surface(color = MaterialTheme.colorScheme.background) {
                FoliantWorkspace(start, read, { fail(it.message) }, null, {}, {}, initialViews = foliantResearchPaths)
            } }
        }
    }

    private fun scroll(label: String) {
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label))
    }

    private fun books() = JSONObject("""{
        "model_books":[
          {"baseline":"fusion","blocker":{"trade_date":"2026-12-09","stage":"execution_evidence","missing":{"111111":["volume","limit_up"]}},
           "pending_targets":{"due":2,"not_due":1,"calendar_unresolved":3},"period_performance":{"net_return_pct":null,"max_drawdown_pct":-1.01}},
          {"baseline":"top5","latest":{"trade_date":"2026-12-11"},"period_performance":{"latest_verified_date":"2026-12-11","net_return_pct":1.4,"max_drawdown_pct":-0.81}},
          {"baseline":"source:formal","blocker":{"trade_date":"2026-12-08","stage":"original_session_required"},"pending_targets":{"due":1}}
        ],
        "model_orders":[{"baseline":"top5","state":"partially_filled","count":3}]
    }""")

    @Test fun archiveUsesTheSelectedEndDateAndRejectsMismatchedCoverage() {
        val through = LocalDate.parse("2024-02-29")
        val latest = JSONObject().put("code", "000002")
        val calls = mutableListOf<String>()
        val offset = mutableIntStateOf(0)
        ui.setContent {
            val history = datedHistory(latest, through.minusDays(offset.intValue.toLong()), "funds/000002/history", { path, _ ->
                calls.add(path)
                JSONObject().put("through", through.toString()).put("code", "000002")
            }, { throw it })
            Text(history.error ?: history.page?.folioText("through") ?: "加载中")
        }
        ui.onNodeWithText("2024-02-29").assertExists()
        ui.runOnIdle { offset.intValue++ }
        ui.onNodeWithText("无法读取更早的历史，请刷新重试。").assertExists()
        assertEquals(listOf("funds/000002/history?to=2024-02-29","funds/000002/history?to=2024-02-28"),calls)
        assertTrue(calls.all(::validDatedHistoryPath))
        assertTrue(validDatedHistoryPath("snapshots?to=2024-02-29"))
        assertFalse(validDatedHistoryPath("snapshots?to=2025-02-29"))
        assertFalse(validDatedHistoryPath("funds/000002/history?to=2024-02-29&extra=1"))
    }

    @Test fun strictlyBoundedReadPathsAndNoProbeOnAnOlderServer() {
        listOf("decision-loop", "selection-review?days=90&horizon=20", "selection-review?days=1096&horizon=10&to=2024-02-29", "weekly-contribution?week_of=2026-12-08")
            .forEach { assertTrue(it, validFoliantResearchPath(it)) }
        listOf("decision-loop?admin=true", "selection-review?days=1097&horizon=5", "selection-review?days=90&horizon=5&to=2025-02-29", "selection-review?days=0&horizon=1",
            "selection-review?days=30&horizon=1&horizon=5", "weekly-contribution?week_of=2026-02-30",
            "weekly-contribution?week_of=2026-12-08#x", "../research/decision-loop")
            .forEach { assertFalse(it, validFoliantResearchPath(it)) }
        val calls = mutableListOf<String>()
        var enabled = false
        val reader = FoliantBrowseReader(emptySet()) { path, _ ->
            calls += path
            if (path == "me") JSONObject().put("mobile_views", JSONArray(if (enabled) listOf("decision-loop") else emptyList<String>()))
            else books()
        }
        runBlocking {
            val failure = runCatching { reader.read("decision-loop", "") }.exceptionOrNull()
            assertEquals(404, (failure as ApiFailure).status)
            assertEquals(listOf("me"), calls)
            enabled = true
            val summary = SettlementSummary(reader.read("decision-loop", "").folioRows("model_books"))
            assertEquals(listOf("me", "me", "decision-loop"), calls)
            assertEquals("2026-12-08", summary.oldest)
            assertEquals(2, summary.matching("waiting").size)
            assertEquals(1, summary.matching("clear").size)
        }
    }

    @Test fun cancelledLedgerReadsCannotReplaceARevisionOrEndItsRefresh() {
        val revision = mutableIntStateOf(0)
        val pending = mutableListOf<Continuation<JSONObject>>()
        var denied = false
        ui.setContent { BotTheme {
            FoliantReadPage("decision-loop", { _, _ -> suspendCoroutine { pending.add(it) } },
                onDenied = { denied = true }, revision = revision.intValue,
                header = { _, ready -> Text(if (ready) "可刷新" else "读取中") },
            ) { data, _, _ -> Text(data.getString("title")) }
        } }
        ui.runOnIdle { assertEquals(1, pending.size); revision.intValue++ }
        ui.runOnIdle { assertEquals(2, pending.size); revision.intValue++ }
        ui.runOnIdle {
            assertEquals(3, pending.size)
            pending[0].resumeWithException(ApiFailure(403, "旧请求已失效"))
        }
        ui.onNodeWithText("读取中").assertExists()
        ui.onNodeWithText("旧请求已失效").assertDoesNotExist()
        ui.runOnIdle {
            assertFalse(denied)
            pending[2].resume(JSONObject().put("title", "新结算记录"))
        }
        ui.onNodeWithText("新结算记录").assertExists()
        ui.runOnIdle { pending[1].resume(JSONObject().put("title", "旧结算记录")) }
        ui.onNodeWithText("可刷新").assertExists()
        ui.onNodeWithText("新结算记录").assertExists()
        ui.onNodeWithText("旧结算记录").assertDoesNotExist()
    }

    @Test fun overviewOpensAvailableResearchTabsAndReturnsWithoutStackingThem() {
        val calls = mutableListOf<String>()
        render("overview") { path, _ ->
            calls += path
            when (path) {
                "portfolio" -> JSONObject("""{"mobile_views":["selection-review","weekly-contribution"],"holdings":[]}""")
                "weekly-contribution" -> JSONObject("""{"batches":[]}""")
                else -> JSONObject("""{"rows":[]}""")
            }
        }
        ui.onNodeWithText("研究").performClick()
        ui.onNodeWithText("模拟组合").assertDoesNotExist()
        ui.onNodeWithText("选股复盘").assertIsSelected()
        ui.onNodeWithText("周度对照").performClick().assertIsSelected()
        ui.onNodeWithContentDescription("返回").performClick()
        ui.onNodeWithText("组合").assertIsSelected()
        assertEquals(listOf("portfolio", "selection-review?days=30&horizon=5", "weekly-contribution"), calls)
    }

    @Test fun settlementFiltersDetailsAndOrdersUseOneRead() {
        val calls = mutableListOf<String>()
        render("settlement") { path, _ ->
            calls += path
            books()
        }
        ui.onNodeWithText("2 个待结算").assertIsDisplayed()
        ui.onNodeWithText("1 个无阻塞").assertIsDisplayed()
        ui.onNodeWithText("未到期调仓 1 项 · 交易日待确认 3 项").assertIsDisplayed()
        ui.onNodeWithText("查看缺失字段").performClick()
        ui.onNodeWithText("111111 · 成交量、涨停价").assertIsDisplayed()
        ui.captureUiPage("foliant-settlement-dark")
        ui.onNodeWithText("缺成交依据 1").performClick()
        ui.onNodeWithText("不可核验").assertIsDisplayed()
        ui.onNodeWithText("最终 TOP5").assertDoesNotExist()
        scroll("独立批次模拟订单")
        ui.onNodeWithText("独立批次模拟订单").performClick()
        scroll("部分成交 · 3")
        assertEquals(listOf("decision-loop"), calls)
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi")
    fun settlementPagingThenFilteringReturnsToTheFirstPage() {
        val source = books()
        repeat(7) { source.getJSONArray("model_books").put(JSONObject().put("baseline", "strategy:组合$it")) }
        render("settlement") { _, _ -> source }
        scroll("下一页")
        ui.onNodeWithText("下一页").performClick()
        ui.onNodeWithText("策略 · 组合5").assertIsDisplayed()
        ui.onNodeWithText("待结算 2").performClick()
        ui.onNodeWithText("融合 TOP15").assertIsDisplayed()
        ui.onNodeWithText("下一页").assertDoesNotExist()
    }

    @Test fun selectionReviewKeepsPercentagesDistinctFromPointsAndReadsNewWindows() {
        val calls = mutableListOf<String>()
        val base = JSONObject("""{"start":"2026-11-13","end":"2026-12-12","mean_gap_pp":0.35,"mean_excess_pp":-0.11,
            "matched_count":3,"pending_count":1,"excluded_count":2,"rows":[
              {"date":"2026-12-04","entry":"2026-12-07","exit":"2026-12-11","top5":1.38,"top15":0.48,"gap":0.9,"benchmark":null,"excess":null},
              {"date":"2026-12-03","entry":"2026-12-04","exit":"2026-12-10","top5":0.64,"top15":0.84,"gap":-0.2,"benchmark":0.78,"excess":-0.14},
              {"date":"2026-12-02","entry":"2026-12-03","exit":"2026-12-09","top5":0.9,"top15":0.4,"gap":0.5,"benchmark":0.7,"excess":0.2},
              {"date":"2026-12-01","entry":"2026-12-02","exit":"2026-12-08","top5":0.2,"top15":0.0,"gap":0.2,"benchmark":0.59,"excess":-0.39}]}""")
        render("research") { path, _ ->
            calls += path
            if (path.endsWith("horizon=5")) base else JSONObject("""{"rows":[]}""")
        }
        ui.onNode(hasText("对 TOP15 平均差") and hasText("+0.35 个百分点")).assertIsDisplayed()
        ui.onNodeWithText("参考线 · 0 个百分点").assertIsDisplayed()
        ui.captureUiPage("foliant-selection-dark")
        ui.onNodeWithText("与沪深 300 比").performClick()
        ui.onNodeWithText("指数超额 · 3 批可比").assertIsDisplayed()
        ui.onNodeWithText("2026-12-04").assertDoesNotExist()
        ui.captureUiPage("foliant-selection-sparse-dark")
        scroll("+1.38%")
        ui.onNodeWithText("近 30 天").performClick()
        ui.onNodeWithText("近 90 天").performClick()
        ui.onNodeWithText("指数超额 · 3 批可比").assertIsDisplayed()
        ui.onNodeWithText("5 个交易日").performClick()
        ui.onNodeWithText("10 个交易日").performClick()
        ui.onNodeWithText("所选范围内暂无完整配对的批次。").assertIsDisplayed()
        ui.onNodeWithText("+0.35 个百分点").assertDoesNotExist()
        assertEquals(listOf("selection-review?days=30&horizon=5", "selection-review?days=90&horizon=5",
            "selection-review?days=90&horizon=10"), calls)
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi")
    fun weeklyNavigationUsesShanghaiMondaysAndStopsAtTheCurrentWeek() {
        val calls = mutableListOf<String>()
        val prior = LocalDate.now(ZoneId.of("Asia/Shanghai")).with(DayOfWeek.MONDAY).minusWeeks(1)
        render("weekly") { path, _ ->
            calls += path
            JSONObject("""{"batches":[]}""")
        }
        ui.onNodeWithContentDescription("下一周").assertIsNotEnabled()
        ui.onNodeWithContentDescription("上一周").performClick()
        ui.onNodeWithContentDescription("下一周").assertIsEnabled().performClick()
        ui.onNodeWithContentDescription("下一周").assertIsNotEnabled()
        assertEquals(listOf("weekly-contribution", "weekly-contribution?week_of=$prior", "weekly-contribution"), calls)
    }

    @Test fun weeklyPresentationSeparatesUnmatchedPricesFromComparableNetFills() {
        render("weekly") { path, _ ->
            assertEquals("weekly-contribution", path)
            JSONObject("""{"start":"2026-12-07","end":"2026-12-12",
                "summary":{"nominated":1,"outside_formal":1,"with_source":1,"price_pairs":0,"net_pairs":1},
                "batches":[{"date":"2026-12-09","run_id":"sample","state":"awaiting_labels","packets":1,
                  "reviews":[{"symbol":"111111","in_formal":false,"reason":"示例提名","counterevidence":"核对现金流",
                    "evidence":[{"id":"a123","fact":{"pe_ttm":8}}]}],
                  "paper_pair":{"status":"marked","entry_date":"2026-12-10","initial_cash":10000,"difference_pp":0.12,
                    "blind":{"filled":1,"total":1,"fees":1.2,"return_pct":0.34},
                    "formal":{"filled":2,"total":2,"fees":2.2,"return_pct":0.22}}}]}""")
        }
        ui.onNodeWithText("价格标签待齐").assertIsDisplayed()
        ui.onNodeWithText("0 / 1 批").assertIsDisplayed()
        ui.onNodeWithText("1 / 1 批").assertIsDisplayed()
        ui.onNodeWithText("暂无对照").assertIsDisplayed()
        ui.onNodeWithText("+0.12 个百分点").assertIsDisplayed()
        ui.captureUiPage("foliant-weekly-dark")
        ui.onNodeWithText("查看批次").performClick()
        scroll("查看冻结事实 · 1 条")
        ui.onNodeWithText("查看冻结事实 · 1 条").performClick()
        scroll("滚动市盈率 · 8")
        scroll("盲提名 · 成交 1/1 只 · 费用 1.20 元 · 回报 +0.34%")
    }
}
