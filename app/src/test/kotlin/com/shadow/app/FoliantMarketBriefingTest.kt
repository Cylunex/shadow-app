package com.shadow.app

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import com.shadow.bot.ApiFailure
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FoliantMarketBriefingTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private val saved = JSONObject("""{"saved_at":1700000000,
        "indices":[{"name":"上证指数","value":3201.24,"change_pct":1.2},{"name":"深证成指","value":10010,"change_pct":-0.4},{"name":"样本指数","value":1000,"change_pct":0}],
        "sectors_up":[{"name":"银行","change_pct":2.31,"leader":"样例银行"}],
        "sectors_down":[{"name":"运输","change_pct":-1.2,"leader":null}],
        "candidates":[{"rank":1,"code":"000001","name":"示例股份","price":null,"score":0}]}""")

    @Test fun readsEachSavedMarketSectionAtLargeFontWithoutAdditionalRequests() {
        val calls = mutableListOf<Pair<String, String>>()
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.55f)) {
                BotTheme { FoliantMarketBriefingView({ path, q -> calls += path to q; saved }, { fail(it.message) }) }
            }
        }
        ui.onNodeWithText("2023-11-15 06:13").assertIsDisplayed()
        val list = ui.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("已收录指数 · 3"))
        for (label in listOf("上涨 1", "下跌 1", "持平 1")) ui.onNodeWithText(label).assertIsDisplayed()
        capture("晨报指数分布")
        list.performScrollToNode(hasText("上证指数"))
        ui.onNodeWithContentDescription("涨跌幅 +1.20%").performScrollTo().assertIsDisplayed()
        list.performScrollToNode(hasText("板块"))
        ui.onNodeWithText("板块").performClick()
        ui.onNodeWithText("银行").assertIsDisplayed()
        capture("foliant-market-large")
        list.performScrollToNode(hasText("涨跌幅 -1.20%"))
        ui.onNodeWithText("涨跌幅 -1.20%").assertIsDisplayed()
        list.performScrollToNode(hasText("候选股"))
        ui.onNodeWithText("候选股").performClick()
        ui.onNodeWithText("第1名").assertIsDisplayed()
        ui.onNodeWithText("示例股份").assertIsDisplayed()
        list.performScrollToNode(hasText("记录价格（元） —"))
        ui.onNodeWithText("综合分 0").assertIsDisplayed()
        assertEquals(listOf("market-briefing" to ""), calls)
    }

    private fun bitmap() = ui.runOnIdle {
        val view = ui.activity.window.decorView
        Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }

    private fun capture(name: String) {
        System.getProperty("botScreenshots")?.let { dir ->
            val image = bitmap()
            File(dir).mkdirs()
            File(dir, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
        }
    }

    @Test @Config(qualifiers = "w393dp-h852dp-mdpi") fun gainsAndLossesUseRedAndGreenInBothAppearances() {
        ui.setContent { BotTheme { androidx.compose.material3.Surface {
            FoliantMarketBriefingView({ _, _ -> saved }, { fail(it.message) })
        } } }
        ui.onNodeWithText("板块").performClick()
        for (mode in listOf(com.shadow.life.Appearance.Light, com.shadow.life.Appearance.Dark)) {
            ui.runOnIdle { appearancePreferences(ui.activity).edit().putString("theme", mode.name).apply() }
            ui.onNodeWithText("涨跌幅 +2.31%").assertIsDisplayed()
            ui.onNodeWithText("涨跌幅 -1.20%").assertIsDisplayed()
            val image = bitmap()
            val pixels = IntArray(image.width * image.height)
            image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
            image.recycle()
            val dark = mode == com.shadow.life.Appearance.Dark
            val gain = ShadowTone.Red.inkFor(dark).toArgb()
            val loss = ShadowTone.Green.inkFor(dark).toArgb()
            assertTrue("上涨区应显示红色", pixels.contains(gain))
            assertTrue("下跌区应显示绿色", pixels.contains(loss))
            capture("market-" + mode.name.lowercase())
        }
    }

    @Test fun missingBriefingCanBeReadAgainAndRevokedPermissionRetractsSavedRows() {
        var reads = 0
        var denied = false
        ui.setContent { BotTheme {
            FoliantMarketBriefingView({ _, _ ->
                when (++reads) {
                    1 -> JSONObject().put("saved_at", JSONObject.NULL)
                    2 -> saved
                    else -> throw ApiFailure(403, "授权已撤回")
                }
            }, { denied = true })
        } }
        ui.onNodeWithText("暂时没有已保存的晨报。").assertIsDisplayed()
        val list = ui.onNode(hasScrollToIndexAction())
        list.performTouchInput { swipeDown(startY = height * .12f, endY = height * .92f) }
        ui.onNodeWithText("上证指数").assertIsDisplayed()
        list.performScrollToIndex(0)
        list.performTouchInput { swipeDown(startY = height * .12f, endY = height * .92f) }
        ui.onNodeWithText("授权已撤回").assertIsDisplayed()
        ui.onNodeWithText("上证指数").assertDoesNotExist()
        assertTrue(denied)
    }
}
