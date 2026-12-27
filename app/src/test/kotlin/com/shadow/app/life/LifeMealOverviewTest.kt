package com.shadow.app.life

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.app.ShadowCard
import com.shadow.app.appearancePreferences
import com.shadow.app.captureUiPage
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-mdpi", application = Application::class)
class LifeMealOverviewTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private fun food(name: String, vararg values: Pair<String, String>) = JournalFood(name, null, null,
        values.map { (key, value) -> nutrientFields.getValue(key) to value })

    private val meals = listOf(
        JournalMeal("a", "breakfast", listOf(food("全麦面包", "energy_kcal" to "180", "protein_g" to "10",
            "carb_g" to "28", "fat_g" to "6", "consumed_fraction" to "0.5")), null),
        JournalMeal("b", "lunch", listOf(food("菌菇鸡肉饭", "energy_kcal" to "410", "protein_g" to "27.4",
            "carb_g" to "63", "fat_g" to "9.1").copy(estimated = true)), null),
        JournalMeal("c", "lunch", listOf(food("酸奶", "energy_kcal" to "95", "protein_g" to "4",
            "carb_g" to "10", "fat_g" to "3")), null),
    )

    @Test fun macrosApplyFractionsOnceAndKeepZeroMissingAndEstimatedValuesDistinct() {
        val data = listOf(food("a", "protein_g" to "9", "carb_g" to "0", "consumed_fraction" to "0.5"),
            food("b", "protein_g" to "5", "fat_g" to "0.02").copy(estimated = true),
            food("c", "protein_g" to "7", "consumed_fraction" to "1.5"))
        assertEquals(listOf(MealMacro("蛋白质", "9.5", 2, true), MealMacro("碳水", "0", 1, false),
            MealMacro("脂肪", "<0.1", 1, true)), mealMacros(data))
        assertTrue(mealMacros(listOf(food("仅名称"), food("无效", "fat_g" to "-1"))).isEmpty())
        assertNull(mealEnergy(listOf(food("无效", "energy_kcal" to "100", "consumed_fraction" to "bad"))))
    }

    @Test fun energyCountsOnlyValidEstimatesAndRoundsOnceAfterSumming() {
        val servings = listOf(
            food("半份", "energy_kcal" to "11", "consumed_fraction" to "0.5").copy(estimated = true),
            food("全份", "energy_kcal" to "5.5"),
            food("零份", "energy_kcal" to "4", "consumed_fraction" to "0"),
            food("比例错误", "energy_kcal" to "30", "consumed_fraction" to "2").copy(estimated = true),
            food("未知").copy(estimated = true)
        )
        assertEquals("11 千卡" to "按食用比例 · 3/5 项有能量记录 · 其中 1 项估算", mealEnergy(servings))
    }

    private val recorded = mutableListOf<String>()
    private val opened = mutableListOf<String>()
    private val current = mutableStateOf(meals)
    private val offline = mutableStateOf(false)

    private fun render(scale: Float) {
        ui.setContent {
            BotTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                        ShadowCard(padding = 16.dp) {
                            Text("今日餐食", style = MaterialTheme.typography.titleMedium)
                            MealIntakeOverview(current.value, if (offline.value) null else { type -> recorded.add(type) }) {
                                opened.add(it.id)
                            }
                        }
                    }
                }
            }
        }
    }

    @Test fun selectMealTypeRecomputesTotalsAndOpensTheRequestedRecordOrNewEntry() {
        render(1f)
        ui.onNodeWithText("36.4 克").assertIsDisplayed()
        ui.onNodeWithText("90 千卡").assertIsDisplayed()
        ui.captureUiPage("life-meal-overview-dark")
        ui.onNodeWithContentDescription("查看午餐，共 2 条").performClick()
        ui.onNodeWithText("全麦面包").assertDoesNotExist()
        ui.onNodeWithText("31.4 克").assertIsDisplayed()
        ui.onNodeWithText("酸奶").performClick()
        ui.onNodeWithText("再记午餐").performClick()
        ui.onNodeWithContentDescription("记晚餐").performClick()
        ui.onNodeWithText("全麦面包").assertIsDisplayed()
        assertEquals(listOf("c"), opened)
        assertEquals(listOf("lunch", "dinner"), recorded)
        ui.runOnIdle { offline.value = true }
        ui.onNodeWithContentDescription("记晚餐").assertDoesNotExist()
        ui.onNodeWithContentDescription("查看午餐，共 2 条").performClick()
        ui.onNodeWithText("再记午餐").assertDoesNotExist()
        ui.runOnIdle { current.value = emptyList() }
        ui.onNodeWithText("今天还没有记录餐食").assertIsDisplayed()
        ui.onNodeWithText("31.4 克").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi")
    fun largeTextKeepsAllActionsAvailableInLightMode() {
        appearancePreferences(ui.activity).edit().putString("theme", "Light").apply()
        render(1.8f)
        ui.onNodeWithContentDescription("查看早餐，共 1 条").performClick()
        ui.onNodeWithText("再记早餐").performScrollTo().assertIsDisplayed().performClick()
        ui.captureUiPage("life-meal-overview-large-light")
        ui.onNodeWithText("全部餐食").performScrollTo().performClick()
        ui.onNodeWithText("酸奶", substring = true).performScrollTo().performClick()
        assertEquals(listOf("breakfast"), recorded)
        assertEquals(listOf("c"), opened)
    }
}
