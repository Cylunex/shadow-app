package com.shadow.app.life

import android.net.Uri
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class LifeDailySupplyTest {
    @Test fun searchAndReplenishmentKeepPagingAndSmallPositiveQuantities() {
        val uri=Uri.parse(supplyPath(SupplyView.Low,"纸巾 & 洗衣液","60"))
        assertEquals("纸巾 & 洗衣液",uri.getQueryParameter("q"))
        assertEquals("replenish",uri.getQueryParameter("balance_status"))
        assertEquals("60",uri.getQueryParameter("offset"))
        val row=JSONObject("""{"initial_quantity":"100","remaining_quantity":"0.5"}""")
        assertEquals("剩余 < 1%",supplyPercent(row))
        assertEquals("剩余约 0%",supplyPercent(row.put("remaining_quantity","0")))
    }
    @Test fun openingUsesBatchZoneAndPreservesRevisionAndManualThreshold(){
        val row=JSONObject("""{"id":"cycle_paper","revision":8,"item_name":"纸巾","time_zone":"Pacific/Kiritimati",
          "match_mode":"none","usage_state":"pending","started_on":"2026-11-28","state":"active",
          "initial_quantity":"12","quantity_unit":"count","quantity_label":"卷","replenish_threshold":"2"}""")
        val now=java.time.Instant.parse("2026-11-30T11:00:00Z")
        val draft=requireNotNull(supplyOpeningDraft(row,now))
        val input=financeCommand(FinanceEdit.Supply,draft).input
        assertEquals("2026-12-01",input.getString("started_on"))
        assertEquals("in_use",input.getString("usage_state"))
        assertEquals("Pacific/Kiritimati",input.getString("time_zone"))
        assertEquals(8,input.getInt("expected_revision"))
        assertEquals("2",input.getString("replenish_threshold"))
        assertTrue(financeCommand(FinanceEdit.Supply,draft.put("reminder_enabled",true)).input.getBoolean("reminder_enabled"))
        assertNull(supplyOpeningDraft(row.put("usage_state","in_use"),now))
    }
    @Test fun totalsNeverMixCurrenciesAndRequireAuthorization(){
        val body=JSONObject("""{"coverage":{"money_authorized":true},"monthly":[
          {"spend":[{"currency":"USD","gross":"0.15","refund":"0.20","net":"-0.05"},
          {"currency":"CNY","gross":"10","refund":"0","net":"10"}]},
          {"spend":[{"currency":"USD","gross":"0.03","refund":"0","net":"0.03"}]}]}""")
        assertEquals(SpendingTotals("0.18","0.2","-0.02"),spendingTotals(body,"USD"))
        assertNull(spendingTotals(body,"JPY"))
        assertTrue(FinanceStatsOptions(currency="USD").parameters().contains("currency=USD"))
        body.getJSONObject("coverage").put("money_authorized",false)
        assertNull(spendingTotals(body,"USD"))
    }
    @Test fun homeLinksRetainTheirKindsAndSessionsDoNotCompleteOtherPlans(){
        val rows=householdLines(JSONObject("""{"supplies":2,"cards":1,"urgent":[
          {"id":"supply_1","name":"纸巾","kind":"depleted"},{"id":"card_supply_1","name":"洗车","kind":"card"}]}"""))
        assertEquals("use_cycle",rows[1].target?.kind)
        assertEquals("service_card",rows[2].target?.kind)
        val card=trainingCard(JSONObject("""{"on":"2026-12-30","training":{"days_ahead":0,"sessions":2,"plans":[
          {"id":"plan_supply_1","title":"力量","theme":"胸","recorded":true},{"id":"plan_supply_2","title":"跑步","recorded":false}]}}"""))
        assertEquals("力量 · 胸 · 已记录",card.lines[0].text)
        assertEquals("跑步 · 待开始",card.lines[1].text)
    }
}
