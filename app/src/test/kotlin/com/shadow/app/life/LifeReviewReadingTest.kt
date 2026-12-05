package com.shadow.app.life

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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
