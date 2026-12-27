package com.shadow.app.life

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.app.captureUiPage
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h720dp-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LifeReviewReadingTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private fun present(content: @androidx.compose.runtime.Composable () -> Unit) {
        ui.setContent { BotTheme { Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
        } } }
    }

    @Test fun duplicateComparisonKeepsEqualDecimalsTogetherAndShowsTheChangedMerchant() {
        present { ImportDifferenceView(JSONObject("""{"amount":"26.40","currency":"CNY","counterparty":"北门书店"}"""),
            JSONObject("""{"amount":"26.4","currency":"CNY","counterparty":"北门书店二店"}""")) }
        ui.onNodeWithText("字段差异 · 1 项").assertIsDisplayed()
        ui.onNodeWithText("北门书店二店").assertIsDisplayed()
        ui.captureUiPage("life-import-differences")
        ui.onNodeWithText("相同字段 · 2 项").performClick()
        ui.onNodeWithText("26.40").assertIsDisplayed()
    }

    @Test fun orderPriceComparisonRetainsOrderOriginsAndCoverageEvenForAnEmptyPage() {
        val data = JSONObject("""{"items":[],"comparisons":[{"product":"冷泡茶","currency":"CNY","base_unit":"L",
            "price_basis":"paid","purchases":3,"prior_purchases":2,"prior_median":"10.000000",
            "latest":{"unit_price":"14","merchant":"西街便利店","occurred_on":"2026-12-01","record_id":"record_recent"},
            "lowest":{"unit_price":"8","merchant":"河畔超市","occurred_on":"2026-11-01","record_id":"record_lowest"}}],
            "coverage":{"total":126,"comparable":76,"convertible":96,"identified":102,"qualified":8}}""")
        var opened: DayRecordTarget? = null
        present { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PurchaseComparisons(data,"冷泡茶") { opened = it }
            PriceCoverage(data.getJSONObject("coverage"))
        } }
        ui.onNodeWithText("最近价较中位价 +4 CNY/L").assertIsDisplayed()
        ui.onNodeWithText("历史最低").performClick()
        assertEquals("/api/life/records/record_lowest?sections=purchase",opened?.path)
        ui.onNodeWithText("最近价").performClick()
        assertEquals("/api/life/records/record_recent?sections=purchase",opened?.path)
        ui.onNodeWithText("全部购买记录").performClick()
        ui.onNodeWithText("8 种").assertExists()
        ui.captureUiPage("life-purchase-comparisons")
    }

    @Test fun reviewShowsEvidenceForTheSelectedRevisionAndOnlySubtractsLikeCurrencies() {
        val current = JSONObject("""{"id":"review_main","revision":3,"from_on":"2026-11-01","to_on":"2026-11-30",
            "time_zone":"Asia/Shanghai","domains":["money"],"algorithm_version":"v1",
            "coverage":{"money":{"days_recorded":17,"period_days":30,"records":29}},
            "metrics":{"money":{"totals":[{"currency":"CNY","net_spending":"1357.9","gross_expense":"1367.9","refund":"10"},
            {"currency":"JPY","net_spending":"560"}]}},"evidence":[]}""")
        val other = JSONObject("""{"id":"review_prior","revision":1,"from_on":"2026-10-01","to_on":"2026-10-31",
            "time_zone":"Asia/Shanghai","domains":["money"],"algorithm_version":"v1",
            "coverage":{"money":{"days_recorded":22,"period_days":31,"records":41}},
            "metrics":{"money":{"totals":[{"currency":"CNY","net_spending":"1620","gross_expense":"1620","refund":"0"}]}},
            "evidence":[{"type":"money_entry","id":"entry_previous","revision":2}]}""")
        var opened: DayRecordTarget? = null
        var requested: Int? = null
        present { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ReviewComparison(current, "Asia/Shanghai", { period, version ->
                requested = version
                if (period == ReviewPeriod(other)) other else null
            }, {}, { opened = it })
        } }
        ui.onNodeWithText("对照上一期").performClick()
        ui.waitForIdle()
        ui.onNodeWithText("对照 1620 · 差额 -262.1").assertIsDisplayed()
        ui.onNodeWithText("对照 无记录").assertExists()
        ui.captureUiPage("life-review-comparison")
        ui.onNodeWithText("对照来源").performScrollTo().performClick()
        ui.onNodeWithText("收支 · 1").performScrollTo().performClick()
        assertEquals("entry_previous",opened?.id)
        ui.onNodeWithText("历史修订").performScrollTo().performClick()
        ui.onNodeWithText("未找到第 2 版。").assertExists()
        assertEquals(2,requested)
    }

    @Test fun recurringPaymentOffersEvidenceAndOnlyFillsAnEditableDraft() {
        val data = JSONObject("""{"items":[{"title":"云端相册","amount":"18.00","previous_amount":"15.00",
            "anchor_on":"2026-10-31","next_due_on":"2027-02-28","evidence":[
            {"record_id":"entry_receipt1","occurred_on":"2026-10-31","amount":"15.00"},
            {"record_id":"entry_receipt2","occurred_on":"2026-11-30","amount":"15.00"},
            {"record_id":"entry_receipt3","occurred_on":"2026-12-31","amount":"18.00"},
            {"record_id":"entry_receipt4","occurred_on":"2027-01-31","amount":"18.00"}]}],"truncated":false}""")
        val month = java.time.YearMonth.of(2027,1)
        var opened: DayRecordTarget? = null
        val draft = financeDraft(FinanceEdit.Recurring,month,month.atDay(1),java.time.ZoneId.of("Asia/Shanghai"),null)
        present { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            RecurringSuggestions(month, { data }, { opened = it }) { fillRecurringSuggestion(draft,it) }
        } }
        ui.onNodeWithText("从账单找周期费用").performClick()
        ui.onNodeWithText("核对 4 笔原账").performClick()
        ui.onNodeWithText("2026-12-31").performScrollTo().performClick()
        assertEquals("entry_receipt3",opened?.id)
        ui.captureUiPage("life-monthly-suggestions")
        ui.onNodeWithText("填入周期事项").performScrollTo().performClick()
        val input = financeCommand(FinanceEdit.Recurring,draft).input
        assertEquals("2026-10-31",input.getString("anchor_on"))
        assertEquals("2027-02-28",input.getString("next_due_on"))
        assertEquals("last_day",input.getString("missing_date_policy"))
        assertEquals("18.00",input.getString("amount"))
        assertEquals(false,input.has("evidence"))
    }

    @Test fun domainSwitchUsesTheObservedCoverageAndSelectedMetrics() {
        val row = JSONObject("""{"id":"review_sample","coverage":{"meals":{"period_days":7,"days_recorded":4,"records":8},
            "health":{"period_days":7,"days_recorded":2,"records":3}},"metrics":{"meals":{"records":8},"health":{"measurements":2,"workouts":1}}}""")
        present { ReviewFacts(row) }
        ui.onNodeWithText("共 8 餐").assertIsDisplayed()
        ui.onNodeWithText("健康 2/7 天").performClick()
        ui.onNodeWithText("本期记录 3 条").assertIsDisplayed()
        ui.onNodeWithText("共 8 餐").assertDoesNotExist()
        ui.captureUiPage("life-review-domain-coverage")
    }

    @Test fun itemShowsWarrantyLocationAndDatedEvents() {
        val item = JSONObject("""{"ownership_state":"owned","location_path":["书房","设备柜"],"started_on":"2026-10-10",
            "warranty_ends_on":"2027-10-10","purchase":{"raw_name":"空气净化器","record_id":"record_original"},
            "events":[{"id":"event_clean","occurred_on":"2026-11-12","event_kind":"maintenance","note":"清洁滤网"}]}""")
        var opened: DayRecordTarget? = null
        present { LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            managedItem(item, { _, _ -> }, false) { opened = it }
        } }
        ui.onNodeWithText("持有 · 书房 › 设备柜").assertIsDisplayed()
        ui.onNodeWithText("2027-10-10").assertIsDisplayed()
        ui.onNodeWithText("原订单与凭证").performClick()
        assertEquals("/api/life/records/record_original?sections=purchase", opened?.path)
        ui.onNodeWithText("清洁滤网").assertIsDisplayed()
        ui.captureUiPage("life-item-history")
    }

    @Test fun selectingTimelineStageEditsTheOriginalMilestone() {
        val project = JSONObject("""{"state":"active","goal":"完成书房整理","milestones":[
            {"id":"phase_one","title":"清点藏书","state":"completed","due_on":"2026-11-22"},
            {"id":"phase_two","title":"调整书架","state":"planned","due_on":"2026-12-06"}],"actions":[]}""")
        var opened: String? = null
        present { LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            managedProject(project, { _, entry -> opened = entry?.getString("id") }, false, complete = {})
        } }
        ui.onNodeWithContentDescription("完成里程碑 · 调整书架").assertHasClickAction()
        ui.onNodeWithText("调整书架").performClick()
        assertEquals("phase_two", opened)
        ui.captureUiPage("life-project-milestones")
    }
}
