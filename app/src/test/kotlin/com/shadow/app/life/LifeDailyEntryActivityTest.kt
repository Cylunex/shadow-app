package com.shadow.app.life

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.ShadowApp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ShadowApp::class, qualifiers = "w360dp-h740dp-mdpi",
    instrumentedPackages = ["androidx.security.crypto", "com.shadow.life"],
    shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class, JournalTestKeys::class])
class LifeDailyEntryActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    private fun awaitText(value: String) {
        compose.waitUntil(10000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            compose.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun purchaseKeepsTheSelectedDayAndOpensOnlyItsConfirmedReceiptAfterRotation() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val owner = testLifeSession(app, "purchase")
        val day = LocalDate.parse("2026-08-12")
        val store = AndroidLifeJournalStore(app)
        ActivityScenario.launch<LifeDailyEntryActivity>(LifeDailyEntryActivity.intent(app, owner, DailyEntry.Purchase, date = day)).use { scene ->
            awaitText("商户（选填）")
            compose.onNodeWithText("商户（选填）").performTextInput("文具店")
            compose.onNodeWithText("商品名称，每行一种").performTextInput("铅笔\n橡皮")
            compose.onNodeWithText("实付金额（人民币，选填）").performTextInput("23.50")
            scene.recreate()
            awaitText("文具店")
            compose.onNodeWithText("23.50").assertExists()
            System.getProperty("botScreenshots")?.let { directory ->
                scene.onActivity { host ->
                    val view = host.window.decorView
                    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                    view.draw(Canvas(bitmap))
                    File(directory).mkdirs()
                    File(directory, "life-purchase.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    bitmap.recycle()
                }
            }
            compose.onNode(hasScrollAction()).performScrollToNode(hasText("保存记录"))
            compose.onNodeWithText("保存记录").performClick()
            val row = runBlocking {
                val submission = store.submissions(owner).first { it.isNotEmpty() }.single()
                requireNotNull(app.database.commands().command(submission.commandId))
            }
            val input = JSONObject(app.queue.commandBody(row)).getJSONObject("input")
            assertEquals(day.toString(), input.getString("occurred_on"))
            assertEquals("23.50", input.getJSONObject("payment").getString("amount"))
            val receipt = JSONObject().put("protocol", "shadow.execution-result").put("status", "committed")
                .put("command_id", row.commandId).put("execution_id", "execution_purchase")
                .put("resources", JSONArray().put(JSONObject().put("type", "purchase").put("id", "purchase_stationery")))
            runBlocking { app.queue.commit(row, receipt.toString()) }
            scene.recreate()
            awaitText("查看已保存记录")
            compose.onNodeWithText("查看已保存记录").performClick()
            scene.onActivity {
                val opened = requireNotNull(shadowOf(it).nextStartedActivity)
                assertEquals(LifeDayDetailActivity::class.java.name, opened.component?.className)
                assertEquals("purchase_stationery", opened.getStringExtra("id"))
            }
            assertEquals(1, runBlocking { store.submissions(owner).first() }.size)
        }
    }
}
