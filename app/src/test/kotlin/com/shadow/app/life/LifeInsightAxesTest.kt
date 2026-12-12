package com.shadow.app.life

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], qualifiers="w360dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LifeInsightAxesTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val day = LocalDate.parse("2026-11-30")
    private val ink = Color(0xff007722)

    private fun chart(vararg points: Pair<LocalDate,Double>) {
        ui.setContent { MaterialTheme(colorScheme = lightColorScheme(primary = ink)) {
            Box(Modifier.width(300.dp)) { InsightChart(points.toList(), daily = true) }
        } }
    }

    private fun plot(count: Int) = ui.onNodeWithContentDescription("趋势图，$count 个观测值")
    private fun labelCenter(text: String) = ui.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.center

    private fun plotPixel(count: Int, fraction: Float): Int {
        val bounds = plot(count).fetchSemanticsNode().boundsInRoot
        return ui.runOnUiThread {
            val content = ui.activity.findViewById<View>(android.R.id.content)
            val bitmap = Bitmap.createBitmap(content.width, content.height, Bitmap.Config.ARGB_8888)
            try {
                content.draw(Canvas(bitmap))
                bitmap.getPixel((bounds.left + bounds.width * fraction).toInt(), bounds.center.y.toInt())
            } finally { bitmap.recycle() }
        }
    }

    @Test fun onePointHasBothLabelsCenteredOnItsInk() {
        chart(day to 37.5)
        val center = plot(1).fetchSemanticsNode().boundsInRoot.center
        assertEquals(center.y, labelCenter("37.5").y, 1f)
        assertEquals(center.x, labelCenter(day.toString()).x, 1f)
        assertEquals(ink.toArgb(), plotPixel(1, .5f))
    }

    @Test fun aSingleDateWithDifferentValuesKeepsOneCenteredDateAndTwoSeparatedTicks() {
        chart(day to 88.0, day to 71.0)
        val center = plot(2).fetchSemanticsNode().boundsInRoot.center
        assertEquals(center.x, labelCenter(day.toString()).x, 1f)
        assertTrue(labelCenter("88").y < center.y)
        assertTrue(labelCenter("71").y > center.y)
        ui.onAllNodesWithText(day.toString()).assertCountEquals(1)
    }

    @Test fun equalReadingsOnEitherSideOfAMissingDayAlignTheTickButLeaveTheMissingSegmentOpen() {
        chart(day to 43.0, day.plusDays(1) to 43.0, day.plusDays(3) to 43.0)
        val center = plot(3).fetchSemanticsNode().boundsInRoot.center
        assertEquals(center.y, labelCenter("43").y, 1f)
        assertTrue(labelCenter(day.toString()).x < center.x)
        assertTrue(labelCenter(day.plusDays(3).toString()).x > center.x)
        assertEquals(ink.toArgb(), plotPixel(3, 1f / 6))
        assertNotEquals(ink.toArgb(), plotPixel(3, 2f / 3))
    }

    @Test fun eachChartInAMultiSeriesViewAlignsWithItsOwnScale() {
        val later = day.plusDays(5)
        ui.setContent {
            MaterialTheme {
                Column(Modifier.width(300.dp)) {
                    InsightChart(listOf(day to 12.0))
                    InsightChart(listOf(later to 180.0, later to 203.0))
                }
            }
        }
        val first = plot(1).fetchSemanticsNode().boundsInRoot.center
        val second = plot(2).fetchSemanticsNode().boundsInRoot.center
        assertTrue(first.y < second.y)
        assertEquals(first.y, labelCenter("12").y, 1f)
        assertEquals(first.x, labelCenter(day.toString()).x, 1f)
        assertEquals(second.x, labelCenter(later.toString()).x, 1f)
        assertTrue(labelCenter("180").y > second.y && labelCenter("203").y < second.y)
    }

    @Test fun emptySeriesDrawsNoPlotOrAxis() {
        chart()
        ui.onAllNodes(hasContentDescription("趋势图", substring=true)).assertCountEquals(0)
        ui.onAllNodes(hasText("0")).assertCountEquals(0)
    }

    @Test fun selectingBetweenSameDayMeasurementsKeepsClosestSourceAtBothEdgesAndInside() {
        ui.setContent {
            MaterialTheme {
                Box(Modifier.width(300.dp)) {
                    InsightChart(listOf(day to 10.0, day to 20.0, day to 30.0))
                }
            }
        }
        for ((fraction, value) in listOf(.01f to 10, .41f to 20, .99f to 30)) {
            plot(3).performTouchInput { click(percentOffset(fraction, .5f)) }
            ui.onNodeWithText("11月30日 · $value").assertIsDisplayed()
        }
    }

    @Test fun lowPointUsesMatchingLegendAndAnnouncesItsAssessmentOnSelection() {
        ui.setContent { MaterialTheme(colorScheme = lightColorScheme(primary = ink)) {
            Column(Modifier.width(300.dp)) {
                InsightChart(listOf(day to 390.0), daily = true, metric = "sleep_minutes", valueUnit = "分钟",
                    settings = HomeHealthSettings(emptySet(), emptyMap()))
            }
        } }
        ui.onNodeWithText("不足").assertIsDisplayed()
        assertEquals(HealthStatus.Insufficient.tone.inkFor(false).toArgb(), plotPixel(1, .5f))
        plot(1).performTouchInput { click(center) }
        ui.onNodeWithText("11月30日 · 390 分钟 · 不足").assertIsDisplayed()
    }
}
