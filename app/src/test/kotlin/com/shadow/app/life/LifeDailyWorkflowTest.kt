package com.shadow.app.life

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.shadow.app.Destination
import com.shadow.app.ScreenState
import com.shadow.app.workspaceIntent
import com.shadow.bot.BotState
import com.shadow.bot.ResourcePage
import com.shadow.bot.ResourceRef
import com.shadow.life.ProductSession
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LifeDailyWorkflowTest {
    @get:Rule val compose = createComposeRule()
    private val date = LocalDate.parse("2026-11-26")
    private val owner = ProductSession("mobile", "subject_fixture", "https://life.example.com", "{}",
        issuer = "https://identity.example.com", environmentId = "test")

    @Test fun searchOpensTheSelectedFactAcrossDomainsAndAvoidsBlankRequests() {
        var opened: CollectionRow? = null
        val queries = mutableListOf<String>()
        val result = JSONObject().put("items", JSONArray()
            .put(JSONObject().put("domain", "travel").put("kind", "reservation").put("id", "reservation_late")
                .put("record_id", "trip_weekend").put("title", "回程车票"))
            .put(JSONObject().put("domain", "library").put("kind", "library_item").put("id", "library_ticket")
                .put("title", "纸质票根")))
        compose.setContent { MaterialTheme { CollectionList(LifeCollection.Search, load = { q, _ ->
            queries += q
            LifeCollection.Search.page(result, q)
        }) { opened = it } } }
        assertTrue(queries.isEmpty())
        compose.onNodeWithContentDescription("搜索生活记录").performTextInput("票")
        compose.onNodeWithContentDescription("搜索").performClick()
        compose.onNodeWithText("回程车票").performClick()
        assertEquals(listOf("票"), queries)
        assertEquals(DayRecordTarget("travel", "reservation", "reservation_late", "trip_weekend"), opened?.target)
        compose.onNodeWithText("纸质票根").performClick()
        assertEquals("library_ticket", opened?.id)
        assertEquals(true, opened?.library)
    }

    @Test fun nestedCardKeepsItsParentWhenReturningToTheOriginalConversation() {
        val scope = requireNotNull(owner.cardScope())
        val target = DayRecordTarget("travel", "visit", "visit_market", "trip_weekend")
        val card = requireNotNull(target.cardRef()).copy(lifeSourceScope = scope)
        val state = ScreenState(bot = BotState(selected = "contact"), destination = Destination.Resource(card, Destination.Chat))
        val ticket = LifeReturn.launch(state, "gateway_1", true).copy(card = card, returned = true)
        val back = requireNotNull(LifeReturn.read(ticket.bundle()))
        assertEquals(ticket, back)
        val result = lifeCardResult(card, scope, "gateway_1")
        assertEquals(target.parentId, result.getStringExtra(LifeWorkspaceActivity.CARD_PARENT))
        val context = RuntimeEnvironment.getApplication()
        val page = ResourcePage(card, "菜市", "", fields = emptyList())
        val opened = page.workspaceIntent(context, owner)
        assertEquals(LifeDayDetailActivity::class.java.name, opened.component?.className)
        assertEquals(target.id, opened.getStringExtra("id"))
        assertEquals(target.parentId, opened.getStringExtra("parent"))
        assertThrows(IllegalArgumentException::class.java) { page.workspaceIntent(context, owner.copy(subjectId = "different")) }
        assertEquals("life.standalone_visit", DayRecordTarget("travel", "visit", "visit_market", null).cardRef()?.kind)
        assertNull(DayRecordTarget("money", "money_entry", "money_coffee", "record_coffee").cardRef()?.parentId)
    }

    @Test fun preciseRefundsAndReceiptsStayBoundToTheOriginalEntryOrTrip() {
        val refund = DailyEntryInput(date, "Asia/Shanghai", amount = "12.3250")
        assertEquals("12.3250", refund.command(DailyEntry.Refund, "money_expense", "USD").input.getString("amount"))
        assertEquals("CNH", refund.command(DailyEntry.Refund, "money_expense", "CNH").input.getString("currency"))
        assertThrows(IllegalArgumentException::class.java) { refund.command(DailyEntry.Refund, "trip_others", "USD") }
        assertThrows(IllegalArgumentException::class.java) { refund.command(DailyEntry.Refund, "money_expense", "CNY") }
        val receipt = JSONObject().put("protocol", "shadow.execution-result").put("command_id", "submitted")
            .put("status", "committed").put("resources", JSONArray().put(JSONObject().put("type", "visit").put("id", "visit_result")))
        val target = DailyEntry.Visit.receiptTarget(receipt, "submitted", "trip_first")
        assertEquals("/api/travel/trips/trip_first", target?.path)
        assertNull(DailyEntry.Visit.receiptTarget(receipt, "other", "trip_first"))
        assertEquals("/api/travel/visits/visit_result", DailyEntry.Visit.receiptTarget(receipt, "submitted", null)?.path)
    }

    @Test fun aPurchaseNeedsNoPaymentAndTripDatesStayInTheChosenTimeZone() {
        val purchase = DailyEntryInput(date, "Asia/Shanghai", name = "市场", lines = "豆腐\n牛奶").command(DailyEntry.Purchase, null, null)
        assertEquals(2, purchase.input.getJSONArray("items").length())
        assertFalse(purchase.input.has("payment"))
        val foreign = DailyEntryInput(date, "Asia/Shanghai", name = "市场", amount = "15.1234", purchaseCurrency = "USD")
        val payment = foreign.command(DailyEntry.Purchase, null, null).input.getJSONObject("payment")
        assertEquals("USD", payment.getString("currency"))
        assertEquals("15.1234", payment.getString("amount"))
        assertEquals(4, payment.getInt("source_scale"))
        assertThrows(IllegalArgumentException::class.java) {
            foreign.copy(purchaseCurrency = "CNY").command(DailyEntry.Purchase, null, null)
        }
        val trip = DailyEntryInput(date, "Europe/Paris", name = "周末", end = date.plusDays(2))
        assertEquals("Europe/Paris", trip.command(DailyEntry.Trip, null, null).input.getString("time_zone"))
        assertThrows(IllegalArgumentException::class.java) { trip.copy(end = date.minusDays(1)).command(DailyEntry.Trip, null, null) }
        val library = DailyEntryInput(date, "UTC", name = "正文", note = "第一行\n第二行")
        assertEquals("第一行\n第二行", library.command(DailyEntry.Library, null, null).input.getString("text"))
        assertThrows(IllegalArgumentException::class.java) { library.copy(url = "file:///private/data").command(DailyEntry.Library, null, null) }
    }

    @Test fun aMealFromARecipeKeepsTheChosenRevisionDateAndActualShare() {
        val date = java.time.LocalDate.parse("2026-11-30")
        val draft = DailyEntryInput(date,"Asia/Shanghai",amount="25",choice="lunch",mealSourceRevision=3)
        val recorded = draft.command(DailyEntry.RecipeMeal,"recipe_lunch",null)
        assertEquals("life.record_meal_from_recipe",recorded.capability)
        assertEquals("0.25",recorded.input.getString("consumed_fraction"))
        assertEquals("lunch",recorded.input.getString("meal_type"))
        assertEquals(3,recorded.input.getInt("expected_recipe_revision"))
        assertEquals("recipe_lunch",recorded.input.getString("recipe_id"))
        assertEquals(date.toString(),recorded.input.getString("occurred_on"))
        for (bad in listOf("0","100.01","1e2")) assertThrows(IllegalArgumentException::class.java) {
            draft.copy(amount=bad).command(DailyEntry.RecipeMeal,"recipe_lunch",null)
        }
    }

    @Test fun templateSearchMatchesAllTermsAcrossFoodsAndSeparatesArchives() {
        val row = MealTemplate("template_oats", 1, "Ａ餐", listOf(JSONObject().put("name", "燕麦"), JSONObject().put("name", "MILK")))
        assertTrue(row.matches("燕麦　a milk", false))
        assertFalse(row.matches("燕麦 糖", false))
        assertFalse(row.matches("", true))
        assertTrue(row.copy(state = "archived").matches("a 餐", true))
        assertFalse(row.copy(state = "archived").matches("", false))
    }

    @Test fun aMealTemplateKeepsFoodEvidenceAndUsesTheRevisionThatWasShown() {
        val food = JSONObject().put("name", "燕麦").put("amount_g", "70").put("consumed_fraction", "0.5")
            .put("estimate", true).put("evidence_note", "按份量估算").put("provenance", "estimated")
            .put("id", "intake_original").put("payment", "8.00")
        val template = MealTemplate("template_oats", 2, "早饭", listOf(food))
        val saved = saveMealTemplate(" 常吃燕麦 ", template.foods, template).input
        val copy = saved.getJSONArray("items").getJSONObject(0)
        assertEquals("0.5", copy.getString("consumed_fraction"))
        assertEquals("按份量估算", copy.getString("evidence_note"))
        assertFalse(copy.has("id"))
        assertFalse(copy.has("payment"))
        assertEquals(2, saved.getInt("expected_revision"))
        val entry = DailyEntryInput(date, "Asia/Shanghai", choice = "breakfast", mealSourceRevision = template.revision)
            .command(DailyEntry.TemplateMeal, template.id, null).input
        assertEquals(template.id, entry.getString("template_id"))
        assertEquals(2, entry.getInt("expected_template_revision"))
        assertEquals("breakfast", entry.getString("meal_type"))
        assertFalse(entry.has("payment"))
        val paid = DailyEntryInput(date, "Asia/Shanghai", choice = "breakfast", mealSourceRevision = 2,
            amount = "12.3400", purchaseCurrency = "USD", templatePaymentDate = date.minusDays(1))
        fun payment(input: DailyEntryInput) = input.command(DailyEntry.TemplateMeal, template.id, null).input.getJSONObject("payment")
        val foreign = payment(paid)
        assertEquals("USD", foreign.getString("currency"))
        assertEquals("12.3400", foreign.getString("amount"))
        assertEquals(4, foreign.getInt("source_scale"))
        assertEquals(date.minusDays(1).toString(), foreign.getString("occurred_on"))
        assertEquals("12.00", payment(paid.copy(amount = "12", purchaseCurrency = "CNY")).getString("amount"))
        assertThrows(IllegalArgumentException::class.java) { payment(paid.copy(amount = "")) }
    }

    @Test fun visitCorrectionDistinguishesClearedAndUnspecifiedNotes() {
        val target = DayRecordTarget("travel", "visit", "visit_sample", null)
        val record = JSONObject("""{"id":"visit_sample","revision":1,"place_name":"公园","note":"个人备注","can_edit":true}""")
        val form = requireNotNull(visitCorrection(target, record))
        val fields = form.defaults + ("reason" to "核对")
        assertEquals("个人备注", form.command(fields).input.getString("note"))
        assertEquals("", form.command(fields + ("note" to "  ")).input.getString("note"))
        assertFalse(form.command(fields - "note").input.has("note"))
        assertNull(visitCorrection(target, record.put("can_edit", false)))
    }

    @Test fun editingAnImportRuleKeepsTheSourceMatchAndVersionSeparateFromTheReplacement() {
        val base = JSONObject().put("id", "import_rule_fixture").put("match_value", " 原始商户 ").put("revision", 3)
        val fields = JSONObject().put("counterparty", " 自定义商户 ").put("payment_method", "alipay").put("enabled", false)
        val input = importRuleCommand("原始商户", fields, base).input
        assertEquals("原始商户", input.getString("match_value"))
        assertEquals("自定义商户", input.getJSONObject("replacements").getString("counterparty"))
        assertEquals("alipay", input.getJSONObject("replacements").getString("payment_method"))
        assertEquals(3, input.getInt("expected_revision"))
        assertEquals("disabled", input.getString("state"))
        assertThrows(IllegalStateException::class.java) { importRuleCommand("另一商户", fields, base) }
    }
}
