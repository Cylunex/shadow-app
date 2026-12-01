package com.shadow.app.life

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk=[34])
class LifeRecordVoidTest {
    private val meal=VoidSource("meal_record1",3,"active","午餐",LocalDate.parse("2026-11-30"),true)
    @Test fun linkedMealsRequireADifferentRetainedMealAndBindTheOriginalRevision() {
        assertThrows(IllegalArgumentException::class.java){voidCommand(VoidKind.Meal,meal,"重复",null)}
        assertThrows(IllegalArgumentException::class.java){voidCommand(VoidKind.Meal,meal,"重复",meal.id)}
        val input=voidCommand(VoidKind.Meal,meal," 重复 ","meal_record2").input
        assertEquals("meal_record2",input.getString("retained_meal_id"))
        assertEquals("重复",input.getString("reason"))
        assertEquals(3,input.getInt("expected_revision"))
        assertThrows(IllegalArgumentException::class.java){voidCommand(VoidKind.Meal,meal.copy(state="voided"),"重复","meal_record2")}
    }

    @Test fun nativeEntryChecksTheEntityAndUnderlyingRecordAndNeverVoidsLinkedPurchasesAsCashOnly() {
        val dual=JSONObject("""{"record_id":"record_original","occurred_on":"2026-11-30","state":"confirmed","revision":4,
            "purchase":{"id":"purchase_item1","record_id":"record_original","currency":"USD","amount":"20","merchant":"合成商户"},
            "money_entry":{"id":"money_charge1","record_id":"record_original","currency":"USD","amount":"20"}}""")
        val asMoney=voidSource(VoidKind.Money,"money_charge1",dual)
        assertEquals("purchase_item1",asMoney.purchaseId)
        assertThrows(IllegalArgumentException::class.java){voidCommand(VoidKind.Money,asMoney,"更正",null)}
        assertThrows(IllegalStateException::class.java){voidSource(VoidKind.Money,"record_foreign",dual)}
        val purchase=voidSource(VoidKind.Purchase,"purchase_item1",dual)
        assertEquals("record_original",voidCommand(VoidKind.Purchase,purchase,"重复",null).input.getString("record_id"))
        val reply=JSONObject("""{"protocol":"shadow.execution-result","command_id":"command_123","status":"committed","capability":"life.void_purchase",
            "resources":[{"id":"record_original","revision":5,"type":"consumption_record"}],"actual_values":{"record_id":"record_original","revision":5,"state":"voided"}}""")
        assertEquals(5,voidReceipt(VoidKind.Purchase,"command_123","record_original",4,reply))
        assertThrows(IllegalStateException::class.java){voidReceipt(VoidKind.Purchase,"command_stale","record_original",4,reply)}
        assertThrows(IllegalStateException::class.java){voidReceipt(VoidKind.Purchase,"command_123","record_original",5,reply)}
    }
}
