package com.shadow.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [34])
class FoliantHoldingDataTest {
    private fun row(code: String, market: String? = null) = JSONObject().put("code", code).put("mv", market)

    @Test fun fundSortUsesCnyAndLeavesUnknownAmountsLastInBothDirections() {
        val converted = row("A", "1").put("currency", "USD").put("mv_cny", "7.00")
        val missing = row("B", "200").put("currency", "USD")
        val rows = listOf(missing, row("D", "7"), converted, row("C", "6"))
        fun codes(ascending: Boolean) = HoldingSort.MARKET.sorted(rows, ascending, funds = true).map { it.getString("code") }
        assertEquals(listOf("C", "A", "D", "B"), codes(true))
        assertEquals(listOf("A", "D", "C", "B"), codes(false))
    }

    @Test fun stockCostUsesQuantityAndPriceAndFilteringPreservesSortOrder() {
        val one = row("A").put("name", "Alpha").put("quantity", 2).put("cost_price", "2.5")
        val two = row("B").put("name", "Beta").put("quantity", 1).put("cost_price", "4")
        val three = row("C").put("name", "Alpine")
        val rows = listOf(three, two, one)
        val ordered = HoldingSort.COST.sorted(rows, ascending = false)
        assertEquals(listOf(one, two, three), ordered)
        assertEquals(listOf(one, three), ordered.filter { it.matchesHolding("AL") })
        assertEquals(listOf(two), ordered.filter { it.matchesHolding("b") })
        assertEquals(rows, HoldingSort.CODE.sorted(rows, ascending = false))
    }

    @Test fun allocationKeepsStableTiesAndIncludesAllValuedStocksInDenominator() {
        val rows = listOf(row("A", "1"), row("B", "4"), row("C", "4.0"), row("D"), row("E", "5"), row("F", "4"))
        val summary = stockAllocation(rows)
        assertTrue(summary.market)
        assertEquals(5, summary.count)
        assertEquals("18.0", summary.total?.toPlainString())
        assertEquals(listOf("E", "B", "C"), summary.leaders.map { it.row.getString("code") })
    }

    @Test fun costFallbackRequiresCompleteCostsForPercentages() {
        val known = row("known", "0").put("quantity", 3).put("cost_price", "0.11")
        val partial = stockAllocation(listOf(row("missing"), known))
        assertFalse(partial.market)
        assertEquals(2, partial.count)
        assertEquals(known, partial.leaders.first().row)
        assertNull(partial.total)
        assertEquals("0.33", stockAllocation(listOf(known)).total?.toPlainString())
        assertTrue(stockAllocation(emptyList()).leaders.isEmpty())
    }
}
