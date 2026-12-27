package com.shadow.app

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import com.shadow.life.Appearance
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FeatureDirectoryTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private val events = mutableListOf<String>()
    private fun show(module: ShadowModule?, scale: Float = 1f) {
        val launcher = ModuleLauncher(moduleFeatures(ui.activity), defaultPins, emptyList(),
            savePins = { events.add("pin") }, open = { events.add(it) }, pick = {})
        ui.setContent {
            BotTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        FeatureDirectory(module, launcher) { events.add("close") }
                    }
                }
            }
        }
    }

    @Test fun filteringByTabClearsWithoutLosingTheQueryOrInvokingAnAction() {
        show(ShadowModule.Investment)
        ui.captureUiPage("directory-investment")
        ui.onNode(hasText("研究") and hasClickAction()).performClick()
        ui.onNodeWithText("周度对照").assertIsDisplayed()
        ui.onNodeWithText("基金持仓").assertDoesNotExist()
        ui.onNode(hasSetTextAction()).performTextInput("定投")
        ui.onNodeWithText("取消分类筛选").assertIsDisplayed().performClick()
        ui.onNodeWithText("投资 · 基金").assertIsDisplayed()
        ui.onNodeWithContentDescription("从首页移除基金定投").performClick()
        assertEquals(listOf("pin"), events)
        ui.onNodeWithText("基金定投").performClick()
        assertEquals(listOf("pin", "close", "invest/plans"), events)
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi")
    fun sharedFeatureUsesChosenModuleOnNarrowLightScreens() {
        appearancePreferences(ui.activity).edit().putString("theme", Appearance.Light.name).apply()
        show(null, 1.6f)
        ui.onNode(hasText("采集") and hasClickAction()).performClick()
        ui.onNode(hasSetTextAction()).performTextInput("同步")
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("设备同步"))
        ui.onNodeWithText("采集 · 来源").assertIsDisplayed()
        ui.captureUiPage("directory-capture-large-light")
        ui.onNodeWithText("设备同步").performClick()
        assertEquals(listOf("close", "devices"), events)
    }
}
