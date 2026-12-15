package com.shadow.app.life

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
import java.time.Duration
import java.time.LocalDate
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ShadowApp::class, instrumentedPackages = ["androidx.security.crypto", "com.shadow.life"],
    shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class, JournalTestKeys::class])
class LifeMealItemsTest {
    @Test fun replacingLinkedFoodKeepsOnlyManualFieldsAndExplicitRenameKeepsTheLink() {
        fun linked() = JSONObject("""{"name":"米饭","food_ref_id":"dish_example","provenance":"reference_snapshot",
            "amount_g":"200","energy_kcal":"230","estimate":true,"evidence_note":"档案"}""")
        val row = linked()
        updateMealDraftFood(row, "amount_g", "150")
        updateMealDraftFood(row, "name", "青菜")
        val result = mealFoodInput(row)
        assertEquals("150", result.getString("amount_g"))
        for (key in listOf("food_ref_id","energy_kcal","provenance","evidence_note","_manual")) assertFalse(result.has(key))
        assertFalse(result.getBoolean("estimate"))
        val rename = linked()
        updateMealDraftFood(rename, "_renameOnly", true)
        updateMealDraftFood(rename, "name", "白米饭")
        assertEquals("dish_example", mealFoodInput(rename).getString("food_ref_id"))
        assertEquals("230", mealFoodInput(rename).getString("energy_kcal"))
    }

    @Test fun quickTransferChecksBoundsBeforeOpeningEditor() {
        assertNull(quickMealTransferError(List(100) { "菜".repeat(200) }))
        assertTrue(quickMealTransferError(List(101) { "菜" })!!.contains("101"))
        assertTrue(quickMealTransferError(listOf("饭", "菜".repeat(201)))!!.contains("第 2"))
    }

    @Test fun validationPathsKeepCorrectionAndPointToTheRightRow() {
        val result = journalSubmission("id", "life.record_dining", "blocked", 1, "validation:quantity:2")
        assertTrue(result.canCorrect)
        assertTrue(result.message.contains("第 3 项的份量"))
    }

    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as ShadowApp
    private val day = LocalDate.parse("2026-11-21")

    @Test fun repeatedMealKeepsOriginalNutrientsAndOnlyAppliesTheNewPercentageOnce() {
        val original = JSONObject("""{"state":"active","meal_id":"meal_example","revision":2,
            "meal_type":"dinner","occurred_on":"2026-10-31","time_zone":"Asia/Shanghai","occurred_at":"2026-10-31T12:30:00Z","note":"旧备注",
            "items":[{"meal_id":"meal_example","id":"food_existing","revision":1,"name":"南瓜饭","amount_g":"200",
            "weight_basis":"measured","grouping_origin":"old","consumed_fraction":"0.5","energy_kcal":"160","protein_g":"0","estimate":false}],
            "payments":[{"record_id":"record_payment","currency":"CNY","amount":"20"}],
            "sources":[{"kind":"image","asset_version_id":"asset_image","role":"meal_photo"}]}""")
        val source = MealDetails.read("meal_example",original)
        val draft = repeatMealDraft(source,day,java.time.ZoneId.of("Asia/Tokyo")).put("type","lunch")
        val food = draft.getJSONArray("foods").getJSONObject(0)
        assertEquals("50",mealConsumptionPercent(food))
        food.put("consumed_percent","75")
        val value = mealItemsCommand(MealAction.Create,draft).input
        assertEquals(setOf("occurred_on","time_zone","meal_type","items"),value.keys().asSequence().toSet())
        assertEquals(day.toString(),value.getString("occurred_on"))
        assertEquals("Asia/Tokyo",value.getString("time_zone"))
        assertEquals("lunch",value.getString("meal_type"))
        val copy = value.getJSONArray("items").getJSONObject(0)
        assertEquals("160",copy.getString("energy_kcal"))
        assertEquals("0",copy.getString("protein_g"))
        assertEquals("0.75",copy.getString("consumed_fraction"))
        assertEquals("120 千卡",mealEnergy(listOf(copy.mealFoodForDisplay()))?.first)
        assertTrue(copy.getBoolean("estimate"))
        assertEquals("estimated",copy.getString("provenance"))
        for (key in listOf("id","meal_id","revision","weight_basis","grouping_origin")) assertFalse(copy.has(key))
        food.put("consumed_percent","0")
        assertThrows(MealFoodError::class.java) { mealItemsCommand(MealAction.Create,draft) }
    }

    @Test fun multiDishValidationIdentifiesTheFirstInvalidRowAndField() {
        val foods = JSONArray().put(JSONObject().put("name", "米饭"))
            .put(JSONObject()).put(JSONObject().put("name", "面条"))
        val draft = JSONObject().put("date", day.toString()).put("zone", "Asia/Shanghai")
            .put("type", "lunch").put("foods", foods)
        val error = assertThrows(MealFoodError::class.java) { mealItemsCommand(MealAction.Create, draft) }
        assertEquals(1, error.row)
        assertEquals("name", error.field)
        assertTrue(error.message.orEmpty().contains("第 2 道菜"))
        assertEquals("面条", foods.getJSONObject(2).getString("name"))
    }

    @Test fun fractionOnlyUsesItsOwnRevisionAndFullCorrectionKeepsNutritionAndProvenance() {
        val item = JSONObject().put("name","青菜").put("quantity","1.5").put("unit","份").put("sodium_mg","0")
            .put("amount_g","150").put("weight_basis","measured_net").put("calcium_mg","4").put("iron_mg","1.7")
            .put("evidence_note","实际称重").put("provenance","estimated").put("estimate",true)
        val draft = JSONObject().put("date",day.toString()).put("zone","Asia/Tokyo").put("meal","meal_original_01").put("revision",17)
            .put("itemId","intake_original_01").put("itemRevision",3).put("originalFood",item.toString())
        val changed = JSONObject(item.toString()).put("protein_g","4.500")
        draft.put("foods",JSONArray().put(changed))
        val replacement = mealItemsCommand(MealAction.EditFood,draft)
        assertEquals("life.correct_intake",replacement.capability)
        assertEquals("intake_original_01",replacement.input.getString("item_id"))
        assertEquals(3,replacement.input.getInt("expected_revision"))
        val food = replacement.input.getJSONObject("item")
        assertEquals("4.5",food.getString("protein_g"))
        for (key in item.keys()) assertEquals(item.get(key), food.get(key))
        changed.remove("calcium_mg")
        assertThrows(IllegalArgumentException::class.java) { mealItemsCommand(MealAction.EditFood,draft) }
        changed.put("calcium_mg","5.2")
        assertEquals("5.2",mealItemsCommand(MealAction.EditFood,draft).input.getJSONObject("item").getString("calcium_mg"))
        changed.put("consumed_fraction","0.50")
        val fraction = mealItemsCommand(MealAction.EditFood,draft.put("fractionOnly",true))
        assertFalse(fraction.input.has("item"))
        assertEquals("0.5",fraction.input.getString("consumed_fraction"))
        assertThrows(IllegalArgumentException::class.java) { mealFoodInput(JSONObject().put("name","米饭").put("quantity","1")) }
        assertThrows(IllegalArgumentException::class.java) { mealFoodInput(JSONObject().put("name","米饭").put("estimate",true)) }
        assertThrows(IllegalArgumentException::class.java) { mealFoodInput(JSONObject().put("name","米饭").put("consumed_fraction","1.1")) }
    }

    @Test fun removingOneFoodUsesItsOwnIdAndRevision() {
        val draft = JSONObject().put("date",day.toString()).put("zone","UTC").put("meal","meal_original_01")
            .put("revision",9).put("itemId","intake_original_01").put("itemRevision",3)
        val command = mealItemsCommand(MealAction.RemoveFood,draft)
        assertEquals("life.remove_intake",command.capability)
        assertEquals("intake_original_01",command.input.getString("item_id"))
        assertEquals(3,command.input.getInt("expected_revision"))
        assertThrows(IllegalArgumentException::class.java) { mealItemsCommand(MealAction.RemoveFood,draft.put("itemRevision",0)) }
    }

    @Test fun mealPaymentValidationOnlyUsesTheSelectedMode() {
        val draft = JSONObject().put("date", day.toString()).put("zone", "Asia/Tokyo").put("type", "lunch")
            .put("foods", JSONArray().put(JSONObject().put("name", "米饭"))).put("paymentDate", day.toString())
        fun create(mode: String) = mealItemsCommand(MealAction.Create, draft.put("paymentMode", mode)).input
        assertEquals("请先从账本选择一笔支出。", assertThrows(IllegalArgumentException::class.java) { create("existing") }.message)
        assertEquals("请填写实付金额。", assertThrows(IllegalArgumentException::class.java) { create("new") }.message)
        draft.put("amount", "0")
        assertEquals("金额须大于零。", assertThrows(IllegalArgumentException::class.java) { create("new") }.message)
        assertFalse(create("none").has("payment"))
        draft.put("amount", "12.5")
        assertEquals("12.50", create("new").getJSONObject("payment").getString("amount"))
        draft.put("amount", "１２。３４００").put("paymentCurrency", "USD")
        val payment = create("new").getJSONObject("payment")
        assertEquals("USD", payment.getString("currency"))
        assertEquals("12.3400", payment.getString("amount"))
        assertEquals(4, payment.getInt("source_scale"))
        draft.put("meal", "meal_example").put("revision", 2)
        assertEquals(payment.toString(), mealItemsCommand(MealAction.Payment, draft).input.getJSONObject("payment").toString())
        assertFalse(create("none").has("payment"))
    }

    @Test fun selectingLedgerEntryProducesOnlyALinkAndUsesTheChosenMeal() {
        val draft = JSONObject().put("date",day.toString()).put("zone","Asia/Tokyo").put("meal","meal_second_01")
            .put("recordId","record_paid_01").put("recordRevision",3)
        val linked = mealItemsCommand(MealAction.LinkPayment,draft)
        assertEquals("life.link_meal_consumption",linked.capability)
        assertEquals("meal_second_01",linked.input.getString("meal_id"))
        assertEquals(3,linked.input.getInt("expected_record_revision"))
        assertFalse(linked.input.has("payment"))
        val created = mealItemsCommand(MealAction.Create,draft.put("paymentMode","existing").put("type","lunch")
            .put("amount","50").put("foods",JSONArray().put(JSONObject().put("name","米饭"))))
        assertFalse(created.input.has("payment"))
        assertEquals("record_paid_01",created.input.getJSONObject("existing_consumption").getString("record_id"))
    }

    private fun awaitText(value: String) {
        val deadline = System.nanoTime() + 8_000_000_000L
        do {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            if (compose.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()) return
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)
        fail("Missing $value: " + compose.onRoot().printToString())
    }

    private val paymentSchema = """
        {"name":"life.record_meal","input_schema":{"properties":{"payment":{"anyOf":[
            {"properties":{"currency":{"const":"CNY"}}},{"properties":{"source_scale":{"type":"integer"}}}
        ]}}}}
    """

    @Test fun mealPaymentCanRetryWithoutLosingAmountAndStopsAfterDowngrade() {
        val response = java.util.concurrent.atomic.AtomicReference(503 to "{}")
        withLifeTestServer({ path ->
            if (path == "/api/capabilities/life.record_meal") response.get() else 404 to "{}"
        }) { server ->
            val owner = testLifeSession(app, "meal-check").copy(apiBase = server)
            app.sessions.save(owner)
            val intent = LifeMealItemsActivity.intent(app, owner.accountId, owner.subjectId, owner.generation, day)
                .putStringArrayListExtra("names", arrayListOf("面条"))
            ActivityScenario.launch<LifeMealItemsActivity>(intent).use { scene ->
                awaitText("保存这餐")
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("新增实付"))
                compose.onNodeWithText("新增实付").performScrollTo().performClick()
                awaitText("重新检查原币支持")
                compose.onNodeWithText("实付金额（元）").performScrollTo().performTextInput("15.12")
                compose.onNodeWithText("保存这餐").assertIsEnabled()
                response.set(200 to paymentSchema)
                compose.onNodeWithText("重新检查原币支持").performScrollTo().performClick()
                awaitText("实付币种 · CNY")
                compose.onNodeWithText("实付币种 · CNY").performScrollTo().performClick()
                compose.onNodeWithText("USD").performClick()
                compose.onNodeWithText("应用").performClick()
                compose.onNodeWithText("15.12").assertExists()
                response.set(200 to paymentSchema.replace("source_scale", "other"))
                scene.recreate()
                awaitText("当前服务不支持原币实付。")
                compose.onNodeWithText("保存这餐").assertIsNotEnabled()
                response.set(503 to "{}")
                compose.onNodeWithText("重新检查原币支持").performScrollTo().performClick()
                awaitText("暂时无法核实原币支持，请重新检查。")
                compose.onNodeWithText("保存这餐").assertIsNotEnabled()
                compose.onNodeWithText("15.12").assertExists()
                compose.onNodeWithText("改用人民币并重填").performScrollTo().performClick()
                compose.onNodeWithText("15.12").assertDoesNotExist()
                compose.onNodeWithText("保存这餐").assertIsNotEnabled()
            }
        }
    }

    @Test fun newMealUsesAdvertisedCurrencyAndRestoresSelection() {
        val offline = java.util.concurrent.atomic.AtomicBoolean(false)
        withLifeTestServer({ path ->
            when {
                path != "/api/capabilities/life.record_meal" -> 404 to "{}"
                offline.get() -> 503 to "{}"
                else -> 200 to paymentSchema
            }
        }) { server ->
            val owner = testLifeSession(app, "meal-currency").copy(apiBase = server)
            app.sessions.save(owner)
            val intent = LifeMealItemsActivity.intent(app, owner.accountId, owner.subjectId, owner.generation, day)
                .putStringArrayListExtra("names", arrayListOf("面条"))
            ActivityScenario.launch<LifeMealItemsActivity>(intent).use { scene ->
                awaitText("保存这餐")
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("新增实付"))
                compose.onNodeWithText("新增实付").performScrollTo().performClick()
                awaitText("实付币种 · CNY")
                compose.onNodeWithText("实付币种 · CNY").performScrollTo().performClick()
                compose.onNodeWithText("USD").performClick()
                compose.onNodeWithText("应用").performClick()
                compose.onNodeWithText("实付金额（USD）").performScrollTo().performTextInput("１５。１２３４")
                offline.set(true)
                scene.recreate()
                awaitText("实付币种 · USD")
                compose.onNodeWithText("暂时无法联网核实，沿用本次已确认的原币设置。").assertExists()
                compose.onNodeWithText("保存这餐").assertIsEnabled().performClick()
                awaitText("完成")
                val row = runBlocking {
                    val saved = AndroidLifeJournalStore(app).submissions(owner).first { it.isNotEmpty() }.single()
                    requireNotNull(app.database.commands().command(saved.commandId))
                }
                val payment = JSONObject(app.queue.commandBody(row)).getJSONObject("input").getJSONObject("payment")
                assertEquals("USD", payment.getString("currency"))
                assertEquals("15.1234", payment.getString("amount"))
                assertEquals(4, payment.getInt("source_scale"))
            }
        }
    }

    @Test fun detailedMealSurvivesRecreationAndQueuesExactlyTheSelectedDayAndDishes() {
        val owner = testLifeSession(app,"structured-meal")
        val store = AndroidLifeJournalStore(app)
        assertTrue(runBlocking { store.submissions(owner).first() }.isEmpty())
        val commandId = journalCommandId(UUID.randomUUID().toString())
        val intent = LifeMealItemsActivity.intent(app,owner.accountId,owner.subjectId,owner.generation,day)
            .putStringArrayListExtra("names",arrayListOf("青菜","米饭")).putExtra("initialNote","少盐").putExtra("initialType","dinner").putExtra("command",commandId)
        ActivityScenario.launch<LifeMealItemsActivity>(intent).use { scenario ->
            awaitText("晚餐")
            scenario.recreate()
            awaitText("晚餐")
            compose.onNodeWithText("保存这餐").assertIsDisplayed().performClick()
            awaitText("完成")
            val row = runBlocking { app.database.commands().command(commandId)!! }
            val input = JSONObject(app.queue.commandBody(row)).getJSONObject("input")
            assertEquals("dinner",input.getString("meal_type"))
            assertEquals(day.toString(),input.getString("occurred_on"))
            assertEquals("少盐",input.getString("note"))
            assertEquals(listOf("青菜","米饭"),input.getJSONArray("items").mealRows().map { it.getString("name") })
            scenario.recreate()
            awaitText("完成")
            assertEquals(listOf(commandId),runBlocking { store.submissions(owner).first() }.map { it.commandId })
        }
    }
}
