package com.shadow.app.life

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], application=android.app.Application::class)
class CaptureConnectionsTest {
    @Test fun onlyConfirmedExpenseAndSelectedFoodReachTheMealCommand() {
        val order=JSONObject("""{"takeout":{"items":[{"name":"合成米饭"},{"name":"配送费"},{"name":"赠品饮料"},{"name":"不辣","option":true},{"name":"示例蔬菜"}]}}""")
        assertEquals(listOf("合成米饭","示例蔬菜"),orderFoodNames(order))
        assertTrue(orderFoodNames(order.put("complete",false)).isEmpty())
        assertFalse(canReviewMeal(JSONObject("""{"takeout":{"complete":false}}""")))
        assertFalse(canReviewMeal(JSONObject("""{"coverage":{"expected_parts":3,"readable_parts":2,"missing_parts":[2]}}""")))
        assertTrue(orderFoodNames(JSONObject()).isEmpty())
        val draft=JSONObject("""{"date":"2026-10-02","type":"lunch","zone":"UTC","foods":[{"name":"合成米饭","consumed_percent":"50"}]}""")
        val expense=JSONObject("""{"record_id":"record_example","revision":3,"state":"confirmed","money_entry":{"record_id":"record_example","amount":"11","currency":"CNY","entry_type":"expense"}}""")
        val ready=withOrderExpense(draft,"record_example",expense)
        val input=mealItemsCommand(MealAction.Create,ready).input
        assertFalse(input.has("payment"))
        assertEquals(3,input.getJSONObject("existing_consumption").getInt("expected_record_revision"))
        assertEquals("0.5",input.getJSONArray("items").getJSONObject(0).getString("consumed_fraction"))
        val linked=mealItemsCommand(MealAction.LinkPayment,ready.put("meal","meal_example"))
        assertEquals("record_example",linked.input.getString("consumption_record_id"))
        assertFalse(linked.input.has("items"))
        assertThrows(IllegalStateException::class.java){ withOrderExpense(draft,"record_other",expense) }
        assertThrows(IllegalStateException::class.java){ withOrderExpense(draft,"record_example",expense.put("state","voided")) }
    }
    @Test fun nearbyRequiresRealTimeAndIncludesMidnight() {
        val row=JSONObject("""{"domain":"money","kind":"money_entry","has_exact_time":true,"happened_at":"2026-10-02T00:02:00Z"}""")
        val at=Instant.parse("2026-10-01T23:58:00Z")
        assertTrue(nearPayment(at,row))
        assertFalse(nearPayment(at.minusSeconds(900),row))
        assertFalse(nearPayment(at,row.put("has_exact_time",false)))
    }
    @Test fun calendarAndVisibilityUseExplicitBoundaries() {
        val day=LocalDate.parse("2026-01-01")
        assertEquals(LocalDate.parse("2025-12-29") to LocalDate.parse("2026-01-05"),momentRange(day,"week"))
        assertEquals(day to LocalDate.parse("2026-02-01"),momentRange(day,"month"))
        assertEquals("未收到完整时段",usageDuration(0))
        val row=JSONObject("""{"id":"source_example","revision":2,"kind":"screen_text"}""")
        val choice=JSONObject("""{"revision":2,"excluded":true}""")
        val input=captureBody(CaptureEdit.Visibility,row,choice,day,ZoneId.of("UTC")).input
        assertTrue(input.getBoolean("excluded"))
        assertEquals(2,input.getInt("expected_revision"))
        assertThrows(IllegalStateException::class.java){captureBody(CaptureEdit.Visibility,row.put("revision",3),choice,day,ZoneId.of("UTC"))}
    }
}
