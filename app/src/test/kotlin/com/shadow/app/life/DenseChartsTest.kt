package com.shadow.app.life

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.app.DatedInvestmentChart
import com.shadow.app.PortfolioOverview
import com.shadow.app.ShadowCard
import com.shadow.app.allocationShare
import com.shadow.app.captureUiPage
import com.shadow.app.trendWindow
import java.time.Instant
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DenseChartsTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val start = Instant.parse("2026-11-30T22:00:00Z")
    private val first = LocalDate.parse("2026-12-01")

    private fun render(scale: Float = 1f, content: @Composable ColumnScope.() -> Unit) {
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                BotTheme { Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), content = content) }
            }
        }
    }

    @Test fun denseSleep() {
        val stages = JSONArray((0 until 144).map { i ->
            JSONObject().put("stage", listOf("light", "deep", "rem", "light", "awake")[i % 5])
                .put("start", start.plusSeconds(200L * i).toString())
                .put("end", start.plusSeconds(200L * (i + 1)).toString())
        })
        val record = sleepRecording(JSONObject().put("time_zone", "UTC").put("stage_intervals", stages))
        render(1.3f) { SleepRecordingChart(record) }
        ui.captureUiPage("sleep")
        ui.onNodeWithText("放大时段").performClick()
        ui.onNodeWithContentDescription("睡眠阶段时间图").performTouchInput { click(centerRight) }
        ui.onNodeWithText("22:43:20", substring = true).assertIsDisplayed()
        ui.captureUiPage("sleep-zoom")
        ui.onNodeWithContentDescription("下一个时段").performClick()
        ui.onNodeWithText("22:50:00", substring = true).assertIsDisplayed()
        ui.onNodeWithText("查看全段").performClick()
        ui.onNodeWithText("22:46:40", substring = true).assertIsDisplayed()
    }

    @Test fun denseWorkout() {
        val samples = JSONArray((0 until 1800).map { i ->
            JSONObject().put("at", start.plusSeconds(i.toLong()).toString())
                .put("speed_mps", 2.5)
                .put("heart_rate", 115 + 14 * kotlin.math.sin(i * .024) + i * 17 % 13)
        })
        val record = workoutRecording(JSONObject().put("time_zone", "UTC").put("exercise_samples", samples))
        render { WorkoutRecordingChart(record) }
        ui.captureUiPage("workout")
        val caption = ui.onNodeWithText("实线为分段均值", substring = true)
        caption.assertIsDisplayed()
        ui.onNodeWithText("放大时段").performClick()
        caption.assertDoesNotExist()
        ui.onNode(hasContentDescription("次/分", substring = true)).performTouchInput { swipeRight(endX = right) }
        ui.onNodeWithText("22:00:13\n119.3 次/分").assertIsDisplayed()
        ui.captureUiPage("workout-zoom")
        ui.onNodeWithContentDescription("下一个采样点").performClick()
        ui.onNode(hasText("22:00:14", substring = true) and hasText("次/分", substring = true)).assertIsDisplayed()
        ui.onNodeWithText("查看全段").performClick()
        ui.onNode(hasText("22:00:14", substring = true) and hasText("次/分", substring = true)).assertIsDisplayed()
        ui.onNodeWithContentDescription("查看采样点").performSemanticsAction(SemanticsActions.SetProgress) { org.junit.Assert.assertTrue(it(1799f)) }
        ui.onNode(hasText("22:29:59", substring = true) and hasText("次/分", substring = true)).assertIsDisplayed()
        ui.onNodeWithText("速度").performClick()
        ui.onNodeWithText("放大时段").performClick()
        ui.onNode(hasText("22:00:00", substring = true) and hasText("9 km/h", substring = true)).assertIsDisplayed()
    }

    @Test fun narrowHome() {
        val days = listOf(12345, 9999, 0, null, 8675, null, 25800).mapIndexed { index, n ->
            HomePoint(first.plusDays(index.toLong()), n?.toDouble(), failed = index == 5)
        }
        render(1.24f) { ShadowCard(padding = 16.dp) { HomeWeek(days, "步") } }
        ui.captureUiPage("week")
        listOf("12345 步", "25800 步", "0 步", "未记录", "读取失败").forEach {
            ui.onNodeWithText(it).assertIsDisplayed()
        }
    }

    @Test fun largeLedger() {
        val days = (0..30).map { i ->
            JSONObject().put("on", first.plusDays(i.toLong()).toString()).put("net_spending", (i - 4).toString())
        }
        var opened: LocalDate? = null
        render(1.6f) { LedgerDayBreakdown(days, "CNY") { opened = it } }
        ui.captureUiPage("ledger")
        ui.onNodeWithContentDescription("下一个记账日").assertIsNotEnabled()
        ui.onNodeWithText("查看当日收支明细").assertIsDisplayed()
        ui.onNodeWithContentDescription("上一个记账日").performClick()
        ui.onNodeWithText("2026-12-30").assertIsDisplayed()
        ui.onNodeWithText("查看当日收支明细").performClick()
        assertEquals(first.plusDays(29), opened)
    }

    @Test fun largeAllocation() {
        val holdings = JSONArray((1..100).map { i ->
            JSONObject().put("code", "stock$i").put("name", "示例证券$i").put("mv", if (i == 1) "999999" else "1")
        })
        val data = JSONObject().put("holdings", holdings).put("holdings_count", 100)
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.65f)) {
                BotTheme { PortfolioOverview(data, emptySet(), {}, {}, null) }
            }
        }
        ui.onNodeWithText("市值构成").performScrollTo()
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(1)
        ui.captureUiPage("allocation")
        ui.onNodeWithText(">99.9%").assertIsDisplayed()
        ui.onAllNodesWithText("<0.1%").assertCountEquals(3)
        assertEquals("0%", allocationShare(0.toBigDecimal(), 100.toBigDecimal()))
        assertEquals("100%", allocationShare(100.toBigDecimal(), 100.toBigDecimal()))
    }

    @Test fun longInvestmentHistory() {
        val points = (0..364).map { i ->
            first.minusDays(364L - i) to (100000 + i * 12 + (i * 31 % 43) * 10).toBigDecimal()
        }
        render(1.3f) { DatedInvestmentChart(points, "市值", " 元") }
        ui.captureUiPage("investment")
        val chart = ui.onNode(hasContentDescription("市值趋势", substring = true))
        ui.onNodeWithText("放大时段").performClick()
        chart.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "2026-12-01 · 市值 104,548 元"))
        ui.captureUiPage("investment-zoom")
        ui.onNodeWithContentDescription("上一个数据点").performClick()
        ui.onNodeWithText("查看全段").performClick()
        chart.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "2026-11-30 · 市值 104,656 元"))
    }

    @Test fun zoomKeepsSmallDifferencesAndMissingValuationsVisible() {
        val points = (0..29).map { i ->
            first.plusDays(i.toLong()) to (10000000 + i).toBigDecimal().movePointLeft(2).takeUnless { i == 28 }
        }
        render(1.6f) { DatedInvestmentChart(points, "市值", " 元") }
        ui.onNodeWithText("放大时段").performClick()
        ui.onAllNodesWithText("100,000.29 元").assertCountEquals(2)
        ui.onNodeWithText("100,000.2 元").assertIsDisplayed()
        ui.onNodeWithText("虚线跨过该指标无数值的记录").assertIsDisplayed()
        ui.captureUiPage("investment-small-change")
        ui.onNodeWithContentDescription("上一个数据点").performClick()
        ui.onNode(hasContentDescription("市值趋势", substring = true)).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "2026-12-28 · 市值 100,000.27 元"))
    }

    @Test fun stableWindowsCoverEveryReadingExactlyOnce() {
        for (count in listOf(1, 24, 25, 28, 29, 144, 1800)) {
            assertEquals(0 until count, trendWindow(count, count - 1, false))
            var firstIndex = 0
            while (firstIndex < count) {
                val page = trendWindow(count, firstIndex, true)
                assertEquals(firstIndex, page.first)
                if (count > 24) assertTrue(page.count() in 2..14) else assertEquals(count, page.count())
                for (index in page) assertEquals(page, trendWindow(count, index, true))
                firstIndex = page.last + 1
            }
            assertEquals(count, firstIndex)
        }
    }
}
