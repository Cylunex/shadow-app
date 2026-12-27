package com.shadow.app

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.runBlocking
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
@Config(sdk = [34], qualifiers = "w393dp-h852dp-mdpi", application = Application::class)
class PortfolioSummaryTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private val reply = """{"currency":"CNY","total":"158251.44","total_scope":"cash_and_securities","components":[
        {"kind":"stocks","amount":"102581.35","position_count":5,"daily_pnl_count":4,"daily_pnl":"345.62","daily_pnl_on":"2026-12-11"},
        {"kind":"funds","amount":"42170.09","position_count":3,"daily_pnl_count":3,"daily_pnl":"-52.04","daily_pnl_on":"2026-12-10"},
        {"kind":"cash","amount":"13500.00","reason":"confirmed","as_of_to":"2026-12-09"}]}"""

    private fun render(large: Boolean = false): MutableList<String> {
        val opened = mutableListOf<String>()
        val active = runBlocking {
            investmentReading({ path, _ ->
                check(path == COMBINED_ASSET_PATH)
                JSONObject(reply)
            }, setOf(COMBINED_ASSET_VIEW))
        }
        val partial = JSONObject(reply).put("total", JSONObject.NULL).put("total_scope", JSONObject.NULL)
            .put("known_total", "144751.44")
        partial.getJSONArray("components").getJSONObject(2).put("amount", JSONObject.NULL).put("reason","missing")
        ui.setContent {
            BotTheme {
                CompositionLocalProvider(LocalDensity provides Density(1f, if (large) 1.55f else 1f)) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            PortfolioSummary(requireNotNull(active.assets)) { opened.add(it) }
                            PortfolioSummary(requireNotNull(partial.combinedAssetSummary())) { opened.add(it) }
                        }
                    }
                }
            }
        }
        return opened
    }

    @Test fun groupedAssetsKeepSeparateReturnDatesCoverageAndLinks() {
        val opened = render()
        ui.onAllNodes(hasText("12月11日 · 4/5 只", substring = true) and hasText("现持仓较昨收变动 +345.62 元")).onFirst().assertIsDisplayed()
        ui.onAllNodes(hasText("12月10日", substring = true) and hasText("盈亏 -52.04 元")).onFirst().assertIsDisplayed()
        ui.onNodeWithText("已知资产合计").assertIsDisplayed()
        ui.onNodeWithText("未记录").assertIsDisplayed()
        ui.onNodeWithText("¥0.00").assertDoesNotExist()
        ui.captureUiPage("portfolio-summary-dark")
        for (label in listOf("合并总资产", "股票", "基金", "现金")) {
            ui.onAllNodesWithText(label).onFirst().performClick()
        }
        assertEquals(listOf("overview", "stocks", "funds", "cash"), opened)
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi")
    fun largeTextKeepsUnknownCashReachable() {
        val opened = render(large = true)
        ui.onNodeWithText("未记录").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(listOf("cash"), opened)
        ui.captureUiPage("portfolio-summary-large")
    }
}
