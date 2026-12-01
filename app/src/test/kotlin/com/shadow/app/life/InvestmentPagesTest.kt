package com.shadow.app.life

import com.shadow.life.InvestmentEvidence
import com.shadow.life.InvestmentScene
import com.shadow.life.ProductSession
import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = android.app.Application::class)
class InvestmentPagesTest {
    private val owner = ProductSession("account_sample", "subject_sample", "https://life.example.com", "{}")
    private val date = LocalDate.parse("2026-11-23")
    private val columns = listOf("证券代码", "方向", "成交价", "成交数量")
    private fun row(code: String) = listOf(code, "买入", "11.300", "100")
    private fun trades(vararg codes: String) = InvestmentEvidence(InvestmentScene.Trades, columns, codes.map(::row), date)

    @Test fun adjacentScreensRetainTwoIdenticalFillsAndDifferentPageBreaksShareOneCommand() {
        val (a,b,c,d,e) = listOf("000001","000002","000003","000004","000005")
        val first = InvestmentPages(trades(a,b,b,c))
        val second = first.next(trades(b,b,c,d))
        val all = second.next(trades(c,d,e))
        assertEquals(listOf(a,b,b,c,d,e), all.evidence.rows.map { it.first() })
        assertEquals(listOf(InvestmentSlice(0,4), InvestmentSlice(1,4), InvestmentSlice(3,3)), all.screens)
        assertEquals(all, InvestmentPages.restore(all.source().toString()))
        assertSame(all, all.next(trades(c,d,e)))
        val alternate = InvestmentPages(trades(a,b,b,c,d)).next(trades(c,d,e))
        assertEquals(all.command(owner).first, alternate.command(owner).first)
        assertEquals(all.command(owner).first, InvestmentPages(all.evidence).command(owner).first)
        val body = all.command(owner).second
        assertTrue(body.getString("text").contains("共 3 屏 · 6 行"))
        assertEquals(3, JSONObject(body.getJSONObject("source").getString("original_text")).getJSONArray("screens").length())
    }

    @Test fun partialOverlapWithoutVerifiableAnchorOrDifferentSourceNeverChangesPriorDraft() {
        val original = InvestmentPages(trades("000001","000002","000002"))
        assertThrows(IllegalArgumentException::class.java) { original.next(trades("000002","000002","000003")) }
        assertThrows(IllegalArgumentException::class.java) { original.next(trades("000004","000005")) }
        assertThrows(IllegalArgumentException::class.java) { original.next(trades("000002","000003")) }
        listOf(original.evidence.copy(scene = InvestmentScene.Positions), original.evidence.copy(date = date.plusDays(1)),
            original.evidence.copy(columns = columns.reversed())).forEach { wrong ->
            assertThrows(IllegalArgumentException::class.java) { original.next(wrong) }
        }
        assertEquals(1, original.screens.size)
    }

    @Test fun singleStableTradeIdOrFundCodeIdentifiesTheBoundaryWhileEqualPricesStaySeparate() {
        val withIds = listOf("证券代码","方向","成交价","成交数量","成交编号")
        val fills = listOf("ORDER01","ORDER02","ORDER03").map { row("000001") + it }
        val original = InvestmentEvidence(InvestmentScene.Trades, withIds, fills.take(2), date)
        assertEquals(fills, InvestmentPages(original).next(original.copy(rows = fills.drop(1))).evidence.rows)
        val held = listOf("000001","000002","000003").map { listOf(it,"相同名称","11.300") }
        val funds = InvestmentEvidence(InvestmentScene.Funds, listOf("基金代码","基金名称","持有金额"), held.take(2), date)
        assertEquals(held, InvestmentPages(funds).next(funds.copy(rows = held.drop(1))).evidence.rows)
    }

    @Test fun sourceCapacityStopsGrowthBeforeEvidenceIsTruncatedOrDiscarded() {
        val all = (1..301).map { row(it.toString().padStart(6,'0')) }
        val base = InvestmentPages(InvestmentEvidence(InvestmentScene.Trades, columns, all.take(300), date))
        assertThrows(IllegalArgumentException::class.java) { base.next(base.evidence.copy(rows = all.takeLast(3))) }
        assertEquals(300, base.evidence.rows.size)
    }
}
