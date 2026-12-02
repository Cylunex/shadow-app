package com.shadow.app.life

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.time.Duration
import java.time.LocalDate
import kotlin.concurrent.thread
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h700dp-mdpi", application = ShadowApp::class,
    instrumentedPackages = ["androidx.security.crypto"], shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LifeValueDisplayTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val day = LocalDate.of(2026,11,16)
    private val app get() = RuntimeEnvironment.getApplication() as ShadowApp

    private fun waitForText(text: String) = ui.waitUntil(15_000) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(24))
        ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun <A : Activity> screenshot(scenario: ActivityScenario<A>, name: String) {
        val directory = System.getProperty("botScreenshots")?.let(::File) ?: return
        scenario.onActivity { activity ->
            val view = activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            directory.mkdirs()
            File(directory,name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
            bitmap.recycle()
        }
    }

    private fun withLife(response: (Uri) -> JSONObject?, run: (ProductSession) -> Unit) {
        ServerSocket(0,8,InetAddress.getByName("127.0.0.1")).use { server ->
            val owner = testLifeSession(app,"value-fixture").copy(apiBase = "http://127.0.0.1:${server.localPort}")
            app.sessions.save(owner)
            val worker = thread(isDaemon=true) {
                try { while (!server.isClosed) server.accept().use { client ->
                    val reader = client.getInputStream().bufferedReader()
                    val uri = Uri.parse(reader.readLine().substringAfter(' ').substringBefore(' '))
                    while (!reader.readLine().isNullOrEmpty()) Unit
                    val body = response(uri)
                    val bytes = body?.toString().orEmpty().toByteArray()
                    client.getOutputStream().apply {
                        write("HTTP/1.1 ${if (body == null) "404 Not Found" else "200 OK"}\r\nConnection: close\r\nContent-Length: ${bytes.size}\r\n\r\n".toByteArray())
                        write(bytes)
                    }
                } } catch (e: SocketException) { if (!server.isClosed) throw e }
            }
            try { run(owner) } finally { server.close(); worker.join(2000) }
        }
    }

    @Test fun summaryUsesCurrencyMinorUnitsAndMealClockUsesTheOffsetAtTheTimeOfTheMeal() {
        assertEquals("¥0.00", ledgerAmount("-0.001", "CNY"))
        assertEquals("$105.13", ledgerAmount("105.125", "USD"))
        assertEquals("106", ledgerAmount("105.50", "JPY", symbol = false))
        assertEquals("1.235", ledgerAmount("1.2345", "KWD", symbol = false))
        val meal = MealSnapshot("meal", 1, day, "2026-11-16T04:10:00Z", "Asia/Shanghai", "lunch", null)
        assertEquals("12:10", meal.recordedTime(java.time.ZoneId.of("Asia/Shanghai")))
        assertEquals("12:10 UTC+08:00", meal.recordedTime(java.time.ZoneId.of("America/New_York")))
        val east = meal.copy(zone = "America/New_York", occurredAt = "2026-07-01T16:10:00Z", date = LocalDate.of(2026,7,1))
        assertEquals("12:10", east.recordedTime(java.time.ZoneOffset.ofHours(-4)))
        assertEquals("12:10 UTC-04:00", east.recordedTime(java.time.ZoneOffset.ofHours(-5)))
    }

    @Test fun separateCurrenciesShowExactOverBudgetAndOpenTheOriginalBudget() {
        RuntimeEnvironment.setFontScale(1.3f)
        val budget = JSONObject("""{"id":"budget_books","revision":2,"category":"阅读","currency":"USD","amount":"100.00","spent":"105.123456"}""")
        withLife({ uri -> when (uri.path) {
            "/api/money/summary" -> JSONObject("""{"totals":[{"currency":"CNY","gross_expense":"135.00","refund":"5.00","net_spending":"130.00","income":"300","net_cashflow":"170"},{"currency":"USD","gross_expense":"105.123456","refund":"0","net_spending":"105.123456","income":"0"}],"categories":[{"currency":"CNY","category":"餐饮","gross_expense":"120.00"},{"currency":"USD","category":"阅读","gross_expense":"105.123456"}]}""")
            "/api/money/planning" -> JSONObject().put("budgets", JSONArray().put(budget))
            else -> null
        } }) { owner ->
            ActivityScenario.launch<LifeFinanceActivity>(LifeFinanceActivity.intent(app,owner,date=day)).use { scenario ->
                waitForText("本月净支出 · CNY")
                ui.onNodeWithText("¥130.00").assertIsDisplayed()
                screenshot(scenario,"life-ledger-currencies.png")
                ui.onNodeWithText("本月净支出 · USD").performScrollTo().assertIsDisplayed()
                ui.onNode(hasText("$105.12") and hasAnySibling(hasText("本月净支出 · USD"))).performScrollTo().assertIsDisplayed()
                ui.onNodeWithText("预算").performScrollTo().performClick()
                scenario.onActivity {
                    val intent = shadowOf(it).nextStartedActivity
                    assertEquals(LifeFinanceSection.Budgets.name,intent.getStringExtra("section"))
                    assertEquals("2026-11-01",intent.getStringExtra("date"))
                }
            }
            ActivityScenario.launch<LifeFinanceActivity>(LifeFinanceActivity.intent(app,owner,LifeFinanceSection.Budgets,date=day)).use { scenario ->
                waitForText("超出预算 5.123456 USD")
                ui.onNodeWithText("已用 105.123456 / 100.00 USD").assertIsDisplayed()
                screenshot(scenario,"life-budget-limit.png")
                ui.onNodeWithText("超出预算 5.123456 USD").performClick()
                scenario.onActivity { assertEquals("budget_books",shadowOf(it).nextStartedActivity.getStringExtra("id")) }
            }
        }
    }

    @Test fun dishPortionsKeepUnknownNutrientsAbsentAndOpenEvidenceForTheSameMeal() {
        RuntimeEnvironment.setFontScale(1.4f)
        withLife({ uri ->
            if (uri.path == "/api/life/merchant-menu" && uri.getQueryParameter("food_id") == "food_fixture") JSONObject("""
                {"merchant":"社区厨房","items":[{"id":"food_fixture","dish":"烤南瓜","evidence":[{"meal_id":"meal_fixture"}],
                 "profile":{"portion":{"quantity":"1","unit":"碗","grams":"180","estimated":true,"basis":"本店标准碗",
                 "nutrients":{"energy_kcal":"120","protein_g":"4.5","sodium_mg":"80"}}}}]}
            """) else null
        }) { owner ->
            ActivityScenario.launch<LifeDiningActivity>(LifeDiningActivity.intent(app, owner,date=day,foodId="food_fixture")).use { scenario ->
                waitForText("每份用量 · 估算")
                ui.onNodeWithText("1碗 · 180 克").assertIsDisplayed()
                ui.onNodeWithText("4.5 克").assertExists()
                ui.onNodeWithText("脂肪").assertDoesNotExist()
                screenshot(scenario,"life-dish-portion.png")
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("查看来源餐食"))
                ui.onNodeWithText("查看来源餐食").performClick()
                scenario.onActivity { assertEquals("meal_fixture",shadowOf(it).nextStartedActivity.getStringExtra("id")) }
            }
        }
    }
    @Test fun spendingTabsReadMonthlyTotalsAndTimeBucketsAndRetainProductDrilldown() {
        withLife({ uri -> if (uri.path == "/api/life/consumption-stats") JSONObject("""
            {"coverage":{"orders":4,"merchant_known":3,"payment_known":3},"time_distribution":[
             {"bucket":"lunch","orders":3,"confirmed_meals":2},{"bucket":"unknown","orders":1,"confirmed_meals":0}],
             "monthly":[{"month":"2026-11","orders":4,"confirmed_meals":2,"spend":[{"currency":"USD","net":"18.12"}]}],
             "merchants":[{"canonical_name":"街角餐馆","orders":4,"spend":[{"currency":"CNY","net":"32.00"}]}],
             "items":[{"canonical_name":"米饭","purchased_orders":3,"confirmed_consumptions":2,"line_spend":[{"currency":"CNY","amount":"6.50"}]}]}
        """) else null }) { owner ->
            ActivityScenario.launch<LifeFinanceActivity>(LifeFinanceActivity.intent(app,owner,LifeFinanceSection.Stats,date=day)).use { scene ->
                waitForText("街角餐馆")
                ui.onNodeWithText("时段").performScrollTo().performClick()
                ui.onNodeWithText("午间").performScrollTo().assertIsDisplayed()
                screenshot(scene,"life-spending-times.png")
                ui.onNodeWithText("月份").performScrollTo().performClick()
                ui.onNodeWithText("18.12 USD").performScrollTo().assertIsDisplayed()
                ui.onNode(hasText("净支出") and hasText("18.12 USD")).assertExists()
                ui.onNodeWithText("商品排行").performScrollTo().performClick()
                ui.onNodeWithText("米饭").performScrollTo().performClick()
                scene.onActivity {
                    val intent = shadowOf(it).nextStartedActivity
                    assertEquals(LifeFinanceSection.Prices.name,intent.getStringExtra("section"))
                    assertEquals("米饭",intent.getStringExtra("parent"))
                }
            }
        }
    }

    @Test fun mealShowsOnlyKnownEnergyAfterFractionAndTheOriginalForeignPaymentPrecision() {
        RuntimeEnvironment.setFontScale(1.4f)
        val detail = JSONObject("""
            {"state":"active","meal_id":"meal_fixture","revision":2,"occurred_on":"2026-11-16","occurred_at":"2026-11-16T04:10:00Z",
             "time_zone":"Asia/Shanghai","meal_type":"lunch","note":null,"items":[
             {"meal_id":"meal_fixture","id":"intake_fixture_a","revision":1,"name":"南瓜饭","quantity":"1","unit":"碗",
              "amount_g":"200","energy_kcal":"123.45","protein_g":"0","consumed_fraction":"0.5","estimate":true,"evidence_note":"按标准份估算"},
             {"meal_id":"meal_fixture","id":"intake_fixture_b","revision":1,"name":"配菜"}],"payments":[
             {"record_id":"record_payment","occurred_on":"2026-11-16","amount":"12.300000","currency":"USD","source_scale":6,"payment_method":"cash"}]}
        """)
        withLife({ uri -> if (uri.path == "/api/life/records/meal_fixture") detail else null }) { owner ->
            val intent = LifeMealItemsActivity.intent(app,owner.accountId,owner.subjectId,owner.generation,day,"meal_fixture")
            ActivityScenario.launch<LifeMealItemsActivity>(intent).use { scene ->
                waitForText("62 千卡")
                ui.onNodeWithText("按食用比例 · 1/2 项有能量记录 · 其中 1 项估算").assertIsDisplayed()
                screenshot(scene,"life-meal-consumed.png")
                val list = ui.onNode(hasScrollToIndexAction())
                list.performScrollToNode(hasText("食用 50%"))
                list.performScrollToNode(hasText("依据 · 按标准份估算"))
                list.performScrollToNode(hasText("12.300000 USD"))
                ui.onNodeWithText("12.300000 USD").performClick()
                scene.onActivity { assertEquals("record_payment", shadowOf(it).nextStartedActivity.getStringExtra("id")) }
            }
        }
        assertNull(mealEnergy(listOf(JSONObject("""{"name":"配菜"}""").mealFoodForDisplay())))
        assertEquals("0 千卡",mealEnergy(listOf(JSONObject("""{"name":"米汤","energy_kcal":"20","consumed_fraction":"0"}""").mealFoodForDisplay()))?.first)
    }

    @Test
    @Config(instrumentedPackages = ["androidx.security.crypto","com.shadow.life"],
        shadows = [TestLifeMasterKeys::class,TestLifeEncryptedPreferences::class,JournalTestKeys::class])
    fun dailyMealOpensItsExactFoodsAndKeepsReadOnlyPortionsWhenOffline() {
        val row = JSONObject("""
            {"id":"meal_fixture","revision":3,"occurred_on":"2026-11-16","time_zone":"Asia/Shanghai",
            "occurred_at":"2026-11-16T04:10:00Z","meal_type":"lunch","note":"少辣",
            "items":[{"name":"小碗面","quantity":"1","unit":"碗","energy_kcal":"80","consumed_fraction":"0.5"}]}
        """)
        lateinit var offline: ProductSession
        withLife({ uri -> when(uri.path) {
            "/api/meals" -> JSONObject().put("items",if (uri.getQueryParameter("occurred_on") == day.toString()) JSONArray().put(row) else JSONArray())
            "/api/health/trend" -> JSONObject().put("metric_key","weight").put("points",JSONArray())
            else -> null
        } }) { owner ->
            offline = owner
            ActivityScenario.launch<LifeWorkspaceActivity>(LifeWorkspaceActivity.mealsOn(app,day,owner)).use { scene ->
                waitForText("小碗面")
                ui.onNodeWithText("小碗面").performClick()
                waitForText("40 千卡")
                ui.onNodeWithText("按食用比例 · 1/1 项有能量记录").assertIsDisplayed()
                screenshot(scene,"life-journal-meal.png")
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("菜品、营养与付款"))
                ui.onNodeWithText("菜品、营养与付款").performClick()
                scene.onActivity { assertEquals("meal_fixture",shadowOf(it).nextStartedActivity.getStringExtra("mealId")) }
            }
        }
        ActivityScenario.launch<LifeWorkspaceActivity>(LifeWorkspaceActivity.mealIntent(app,day,"meal_fixture",offline)).use {
            waitForText("40 千卡")
            ui.onNodeWithText("离线副本",substring = true).assertExists()
            val list = ui.onNode(hasScrollToIndexAction())
            list.performScrollToNode(hasText("少辣"))
            ui.onNodeWithText("菜品、营养与付款").assertDoesNotExist()
        }
    }

}
