package com.shadow.app.life

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Surface
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.app.captureUiPage
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LifeEventReadingTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun relatedObservationOpensTheActualSourceAndKeepsItsRecordedUnit() {
        val origin = DayRecordTarget("health", "observation", "obs_weight", null)
        val record = origin.readDetail(JSONObject("""{"kind":"observation","raw":{"source_type":"scale"},"fact":{"id":"obs_weight","metric_key":"weight","value":"68.40","unit":"kg","occurred_on":"2026-11-23","occurred_at":"2026-11-23T01:06:34Z","time_zone":"Asia/Shanghai",
          "related_observations":[{"id":"obs_weight","metric_key":"weight","value":"68.40","unit":"kg"},{"id":"obs_muscle","metric_key":"muscle_rate","value":"42.60","unit":"%","autofilled":true},{"id":"obs_hrate","metric_key":"heart_rate","value":"65","unit":"bpm"}]}}"""))
        assertTrue("数据来源" to "体脂秤" in record.fields)
        assertTrue("记录时间" to "2026-11-23 09:06:34" in record.fields)
        assertTrue(record.fields.none { it.second == "obs_weight" })
        var open: DayRecordTarget? = null
        ui.setContent { BotTheme { Surface { LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            dayDetailFacts(origin, record) { open = it }
        } } } }
        ui.onNodeWithText("68.4 kg").assertIsDisplayed()
        ui.onNodeWithText("自动填入").assertIsDisplayed()
        val first = ui.onNode(hasClickAction() and hasText("肌肉率")).getUnclippedBoundsInRoot()
        val second = ui.onNode(hasClickAction() and hasText("心率")).getUnclippedBoundsInRoot()
        assertEquals(first.top, second.top)
        assertEquals(first.bottom, second.bottom)
        ui.captureUiPage("同次身体测量")
        ui.onNodeWithText("肌肉率").performClick()
        assertEquals(DayRecordTarget("health", "observation", "obs_muscle", null), open)
    }

    @Test fun purchaseKeepsItemNamesQuantitiesAndUnpricedLinesDistinct() {
        val target = DayRecordTarget("money","purchase","purchase_reading",null)
        val detail = target.readDetail(JSONObject("""{"record_id":"purchase_reading","purchase":{"record_id":"purchase_reading","id":"purchase_lineid","merchant":"社区食品店","currency":"CNY","amount":"26.30","occurred_on":"2026-11-24"},"purchase_items":[{"raw_name":"酸奶 · 原味","quantity":"2","unit":"瓶","line_amount":"16.30"},{"raw_name":"本地时蔬","quantity":"1","unit":"袋"}]}"""))
        assertNull(detail.goods[1].amount)
        ui.setContent { BotTheme { Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.background) { LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            dayDetailFacts(target, detail) {}
        } } } }
        ui.onNodeWithText("商品明细 · 2 项").assertIsDisplayed()
        ui.onNodeWithText("酸奶 · 原味").assertIsDisplayed()
        ui.onNodeWithText("1 袋").assertIsDisplayed()
        ui.onNodeWithText("¥26.3").assertIsDisplayed()
        ui.onNodeWithText("¥16.3").assertIsDisplayed()
        ui.onNodeWithText("16.3 CNY").assertDoesNotExist()
        ui.captureUiPage("购买小票明细")
    }

    @Test fun spendingReconciliationKeepsServiceTotalsWhenTheCandidateListIsEmpty() {
        val groups = ui.activity.assets.open("life-personal-records.json").bufferedReader().use { personalGroups(it.readText()) }
        val action = groups.flatMap { it.actions }.single { it.capability == "money.reconcile_expenses" }
        val result = action.page(JSONObject("""{"items":[],"confirmed_expenses":3,"gross_amount":"100.123450","currency":"USD","candidate_groups":0}"""), 0)
        assertTrue(result.rows.isEmpty())
        assertEquals(listOf("正式支出" to "100.12345 USD", "已确认" to "3 笔", "待核对同额记录" to "0 组"), result.summary)
    }

    @Test fun formChoosersKeepParentsAndVersionsAndDoNotStartUnboundQueries() {
        val groups = ui.activity.assets.open("life-personal-records.json").bufferedReader().use { personalGroups(it.readText()) }
        val labs = groups.single { it.title == "体检项目对照" }
        val reports = requireNotNull(labs.referenceSource("report_id"))
        assertEquals(mapOf("report_id" to "report_foo", "report_revision" to "3"),
            reports.referenceValues("report_id", JSONObject("""{"id":"report_foo","revision":3}""")))
        val health = groups.single { it.title == "路线与训练复盘" }
        assertTrue(requireNotNull(health.referenceSource("workout_id")).referenceValues("workout_id",
            JSONObject("""{"id":"sample_foo","kind":"observation"}""")).isEmpty())
        val travel = groups.single { it.title == "旅行小记与票据" }
        val ticket = travel.actions.single { it.rows == "ticket" }
        assertFalse(ticket.canOpenWithResults(mapOf("trip_id" to "trip_old")))
        assertTrue(ticket.canOpenWithResults(mapOf("trip_id" to "trip_old", "library_item_id" to "library_foo")))
        assertFalse(travel.actions.single { it.capability == "travel.save_diary_entry" }.canOpenWithResults(emptyMap()))
    }
}
