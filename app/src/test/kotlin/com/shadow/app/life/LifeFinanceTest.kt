package com.shadow.app.life

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class LifeFinanceTest{
    private val day=LocalDate.parse("2026-11-28")
    private val period=YearMonth.from(day)
    private val zone=ZoneId.of("Asia/Tokyo")
    private fun draft(mode:FinanceEdit,base:JSONObject?=null,use:JSONObject?=null)=financeDraft(mode,period,day,zone,base,use)
    @Test fun householdCardsAndCustomPlansUseTheAuthoritativeDatesAndRules() {
        val card=JSONObject().put("time_zone","Pacific/Kiritimati").put("expires_on","2026-12-01").put("balance_status","active")
        assertEquals("今天到期",expiryLabel(card,"2026-11-30T11:00:00Z"))
        assertEquals("2026-12-01 到期",expiryLabel(card.put("balance_status","closed"),"2026-11-30T11:00:00Z"))
        val rule="FREQ=MONTHLY;INTERVAL=3;BYMONTHDAY=-1"
        val plan=JSONObject().put("cadence","monthly").put("recurrence_rule",rule).put("title","季付").put("currency","CNY")
            .put("amount","9.990000").put("next_due_on",day.toString()).put("state","paused").put("revision",2).put("id","plan_test")
        assertEquals("每 3 个月",recurringCadence(plan))
        val input=financeCommand(FinanceEdit.Recurring,draft(FinanceEdit.Recurring,plan)).input
        assertEquals(rule,input.getString("recurrence_rule"))
        assertEquals("9.99",input.getString("amount"))
        assertThrows(IllegalArgumentException::class.java){financeCommand(FinanceEdit.Recurring,draft(FinanceEdit.Recurring,plan.put("currency","USD")))}
    }

    @Test fun foreignSettlementAndSharesTrackTheOwnersOriginalFactsAndMonetaryRankHasOneCurrency() {
        val source=JSONObject().put("id","money_foreign_currency").put("revision",4).put("currency","HKD").put("occurred_on",day.toString())
        val share=JSONObject().put("id","allocation_source1").put("participant_label","同伴").put("revision",3).put("state","unsettled")
        val d=draft(FinanceEdit.Foreign).put("amount","10.150").put("currency","HKD").put("rate","0.9").put("base_amount","9.135")
            .put("allocations",org.json.JSONArray().put(JSONObject().put("participant_label","同伴").put("original_amount","3")))
        val created=financeCommand(FinanceEdit.Foreign,d).input
        assertEquals(3,created.getInt("source_scale"));assertEquals("9.135",created.getJSONObject("conversion").getString("base_amount"))
        val set=draft(FinanceEdit.Settlement,source).put("amount","9.20")
        assertEquals("9.20",financeCommand(FinanceEdit.Settlement,set).input.getString("amount"))
        assertThrows(IllegalArgumentException::class.java){financeCommand(FinanceEdit.Settlement,set.put("settled_on",day.minusDays(1).toString()))}
        val alloc=draft(FinanceEdit.Allocation,source,share).put("state","waived")
        val input=financeCommand(FinanceEdit.Allocation,alloc).input
        assertEquals(3,input.getInt("expected_revision"));assertFalse(input.has("settled_on"))
        assertEquals("allocation_source1",input.getString("allocation_id"))
        assertTrue(FinanceStatsOptions(12,"physical_retail","net_spend","line_spend").parameters().contains("currency=CNY"))
        assertTrue(FinanceStatsOptions(12,"physical_retail","net_spend","line_spend", "JPY").parameters().contains("currency=JPY"))
        assertFalse(FinanceStatsOptions().parameters().contains("currency="))
    }
    @Test fun wishesIncludeUndatedAndDropLinksWhenReturningToPlanned(){
        val path=android.net.Uri.parse(wishlistPath(null," 相机 & 50% ","30","undated","planned",day))
        assertEquals("undated",path.getQueryParameter("scope"))
        assertEquals("相机 & 50%",path.getQueryParameter("q"))
        assertEquals("30",path.getQueryParameter("offset"))
        assertEquals("/api/money/spending-intents?id=plan_existing&limit=1",wishlistPath("plan_existing","x","30","month","cancelled",day))
        val newWish=draft(FinanceEdit.Wish).put("title","耳机")
        assertFalse(newWish.has("intended_on"))
        assertFalse(financeCommand(FinanceEdit.Wish,newWish.put("linked_record_id","record_old")).input.has("linked_record_id"))
        newWish.put("state","purchased").remove("linked_record_id")
        assertThrows(IllegalArgumentException::class.java){financeCommand(FinanceEdit.Wish,newWish)}
    }

    @Test fun budgetCreatesCannotOverwriteAndForeignWishesKeepTheOriginalCurrencyAndPayment(){
        val fresh=financeCommand(FinanceEdit.Budget,draft(FinanceEdit.Budget).put("amount","29.90"))
        assertTrue(fresh.input.getBoolean("if_absent"))
        val budget=JSONObject().put("id","budget_existing").put("revision",3).put("amount","35").put("category","午餐").put("currency","CNY")
        val update=financeCommand(FinanceEdit.Budget,draft(FinanceEdit.Budget,budget))
        assertEquals(3,update.input.getInt("expected_revision"));assertFalse(update.input.has("if_absent"))
        assertEquals("CNY", update.input.getString("currency"))
        val foreign = draft(FinanceEdit.Budget, JSONObject(budget.toString()).put("currency", "USD"))
        assertEquals("USD", foreign.getString("currency"))
        assertThrows(IllegalArgumentException::class.java) { financeCommand(FinanceEdit.Budget, foreign) }
        foreign.remove("currency")
        assertThrows(IllegalArgumentException::class.java) { financeCommand(FinanceEdit.Budget, foreign) }
        val wish=JSONObject().put("id","plan_existing").put("revision",2).put("title","读本").put("expected_amount","8.7").put("currency","EUR")
            .put("state","purchased").put("linked_record_id","record_original")
        val changed=financeCommand(FinanceEdit.Wish,draft(FinanceEdit.Wish,wish).put("title","读本第二卷"))
        assertEquals("EUR",changed.input.getString("currency"));assertFalse(changed.input.has("intended_on"))
        assertEquals("record_original",changed.input.getString("linked_record_id"));assertEquals("8.7",changed.input.getString("expected_amount"))
    }
    @Test fun correctionsRetainSourceMatchingAndUseTheParentRevisionForUsage(){
        val supply=JSONObject().put("id","cycle_example").put("revision",8).put("item_name","燕麦").put("started_on","2025-07-10")
            .put("state","active").put("usage_state","in_use").put("time_zone","Europe/Berlin").put("match_mode","food_ref")
            .put("match_value","food_original").put("quantity_unit","g").put("initial_quantity","500").put("replenish_threshold","70")
            .put("purchase_record_id","record_existing").put("purchase_item_id","item_existing").put("reminder_enabled",true)
        val result=financeCommand(FinanceEdit.Supply,draft(FinanceEdit.Supply,supply).put("note","补充备注")).input
        for(key in listOf("time_zone","match_mode","match_value","purchase_record_id","purchase_item_id","reminder_enabled"))assertEquals(supply.get(key),result.get(key))
        val card=JSONObject().put("id","card_existing").put("revision",7)
        val use=JSONObject().put("id","use_existing").put("revision",2).put("occurred_on","2026-11-09").put("units",4).put("state","active")
        val original=financeCommand(FinanceEdit.Redeem,draft(FinanceEdit.Redeem,card,use).put("units",2)).input
        assertEquals(7,original.getInt("expected_revision"));assertEquals("use_existing",original.getString("use_id"));assertEquals(2,original.getInt("units"))
    }
    @Test fun editingARecurringPlanPreservesItsOriginalRuleAndChangingAnOccurrenceDoesNotCreateAnExpense(){
        val original=JSONObject().put("id","plan_original").put("revision",3).put("title","年度会员").put("time_zone","Europe/Paris")
            .put("state","active").put("next_due_on","2027-02-28").put("anchor_on","2024-02-29").put("cadence","yearly")
            .put("recurrence_rule","FREQ=YEARLY;BYMONTH=2;BYMONTHDAY=-1").put("local_time","10:30:00").put("missing_date_policy","last_day")
        val plan=financeCommand(FinanceEdit.Recurring,draft(FinanceEdit.Recurring,original).put("title","会员"))
        for(key in listOf("time_zone","anchor_on","recurrence_rule","local_time","missing_date_policy"))assertEquals(original.getString(key),plan.input.getString(key))
        val o=JSONObject().put("id","occurrence_original").put("revision",7).put("effective_due_on","2026-11-28").put("feedback",JSONObject().put("retained",true)).put("state","pending")
        val change=financeCommand(FinanceEdit.Occurrence,draft(FinanceEdit.Occurrence,o).put("state","handled"))
        assertEquals("money.set_occurrence_state",change.capability);assertFalse(change.input.has("amount"));assertTrue(change.input.getJSONObject("feedback").getBoolean("retained"))
    }
}
