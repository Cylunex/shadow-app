package com.shadow.app

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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
        "indices":[{"name":"上证指数","value":3201.24,"change_pct":1.2}],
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
        ui.onNodeWithText("上证指数").assertIsDisplayed()
        ui.onNodeWithText("涨跌幅 +1.2%").performScrollTo().assertIsDisplayed()
        val list = ui.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("板块"))
        ui.onNodeWithText("板块").performClick()
        ui.onNodeWithText("银行").assertIsDisplayed()
        System.getProperty("botScreenshots")?.let { dir ->
            val bitmap = ui.runOnIdle {
                val view = ui.activity.window.decorView
                Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
            }
            File(dir).mkdirs()
            File(dir, "foliant-market-large.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
        list.performScrollToNode(hasText("涨跌幅 -1.2%"))
        ui.onNodeWithText("涨跌幅 -1.2%").assertIsDisplayed()
        list.performScrollToNode(hasText("候选股"))
        ui.onNodeWithText("候选股").performClick()
        ui.onNodeWithText("第1名").assertIsDisplayed()
        ui.onNodeWithText("示例股份").assertIsDisplayed()
        list.performScrollToNode(hasText("记录价格（元） —"))
        ui.onNodeWithText("综合分 0").assertIsDisplayed()
        assertEquals(listOf("market-briefing" to ""), calls)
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
        ui.onNodeWithText("重新读取晨报").performClick()
        ui.onNodeWithText("上证指数").assertIsDisplayed()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("重新读取晨报"))
        ui.onNodeWithText("重新读取晨报").performClick()
        ui.onNodeWithText("授权已撤回").assertIsDisplayed()
        ui.onNodeWithText("上证指数").assertDoesNotExist()
        assertTrue(denied)
    }
}
