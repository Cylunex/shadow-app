package com.shadow.app.life

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import com.shadow.app.BotTheme
import com.shadow.app.ShadowCard
import com.shadow.app.captureUiPage
import org.robolectric.annotation.GraphicsMode
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h760dp-mdpi")
class LifeHealthMetricPickerTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun selectingASearchResultBringsTheChosenChipIntoView() {
        val selected = mutableStateOf("weight")
        ui.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Column(Modifier.width(320.dp)) {
                    BodyMetricPicker(bodyMetrics, selected.value, {}) { selected.value = it }
                }
            }
        }
        ui.onNodeWithText("全部指标").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("低压")
        ui.onNodeWithText("舒张压").performClick()
        ui.onNodeWithText("舒张压").assertIsSelected().assertIsDisplayed()
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun chartSelectionPreservesSourceIndexEvenWithIdenticalSameDayReadings() {
        val day = LocalDate.parse("2026-12-12")
        val settings = HomeHealthSettings(emptySet(), mapOf("weight" to HomeHealthRange(55.0, 70.0, "kg", "自定参考")))
        ui.setContent {
            BotTheme {
                ShadowCard(padding = 16.dp) {
                    InsightChart(listOf(day to 71.0, day.minusDays(1) to 68.0, day.minusDays(1) to 68.0),
                        settings = settings, metric = "weight", valueUnit = "kg") { index ->
                        Text("来源 $index")
                    }
                }
            }
        }
        ui.onNodeWithText("参考虚线 · 70 kg").assertIsDisplayed()
        val plot = ui.onNodeWithContentDescription("趋势图，3 个观测值")
        plot.performTouchInput { click(percentOffset(.125f, .5f)) }
        ui.onNodeWithText("来源 1").assertIsDisplayed()
        plot.performTouchInput { click(percentOffset(.375f, .5f)) }
        ui.onNodeWithText("来源 2").assertIsDisplayed()
        plot.performTouchInput { click(percentOffset(.75f, .5f)) }
        ui.onNodeWithText("来源 0").assertIsDisplayed()
        ui.captureUiPage("life-health-chart-boundary")
    }
}
