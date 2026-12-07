package com.shadow.life

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import org.json.JSONObject

class InvestmentShakeTest {
    private fun row(y:Int,vararg cells:String)=cells.mapIndexed { index,value -> OrderTextBox(index*155+10,y,135,24,value) }
    private val owner=ProductSession("account_test","subject_test","https://life.example.com","{}")
    private val fundHeader=row(62,"基金名称","基金代码","持有金额(元)","昨日收益","持有收益率")
    private val fundTitle=row(12,"我的基金")
    private val fundRows=row(118,"成长混合A","009861","1,200.00","-3.21","+1.50%")+
        row(176,"样本债券C","000123","1,200.00","-3.21","-0.50%")

    @Test fun twoFundsKeepLeadingZerosUnitsSignsAndEqualAmountsWithStableEvidenceForTheSameOwnerAndDay(){
        val snapshot=investmentSnapshot(InvestmentScene.Funds.pkg,fundTitle+fundHeader+fundRows)!!
        assertEquals(InvestmentScene.Funds,snapshot.scene)
        assertEquals(listOf("009861","000123"),snapshot.rows.map{it[1]})
        assertEquals(listOf("-3.21","-3.21"),snapshot.rows.map{it[3]})
        val restored=InvestmentEvidence.from(snapshot.json().toString(),"2026-11-23")
        val (command,payload)=restored.command(owner)
        assertEquals(command,restored.command(owner).first)
        assertNotEquals(command,restored.command(owner.copy(subjectId="other_subject")).first)
        assertNotEquals(command,restored.copy(date=LocalDate.parse("2026-11-24")).command(owner).first)
        assertNotEquals(command,restored.copy(rows=restored.rows.drop(1)).command(owner).first)
        assertEquals("note",payload.getString("item_type"))
        val evidence=JSONObject(payload.getJSONObject("source").getString("original_text"))
        assertEquals("持有金额(元)",evidence.getJSONArray("columns").getString(2))
        assertEquals("+1.50%",evidence.getJSONArray("rows").getJSONArray(0).getString(4))
        assertEquals("-0.50%",evidence.getJSONArray("rows").getJSONArray(1).getString(4))
        assertEquals("2026-11-23",payload.getJSONObject("source").getString("captured_on"))
        assertFalse(payload.has("record_expenses"))
    }

    @Test fun twoLineTradesPreserveBuySellTimeQuantityAndDistinctEqualPriceFills(){
        val page=row(8,"历史成交")+row(65,"名称/代码","方向/成交时间","成交价/成交数量")+
            row(120,"试验科技","买入","10.380")+row(150,"000001","09:31:02","100")+
            row(205,"试验科技","卖出","10.380")+row(235,"000001","14:25:00","200")+
            row(290,"半条记录","买入","50.00")
        val snapshot=investmentSnapshot(InvestmentScene.Trades.pkg,page)!!
        assertEquals(listOf("名称","方向","成交价","代码","成交时间","成交数量"),snapshot.columns)
        assertEquals(listOf("试验科技","买入","10.380","000001","09:31:02","100"),snapshot.rows[0])
        assertEquals(listOf("试验科技","卖出","10.380","000001","14:25:00","200"),snapshot.rows[1])
        assertEquals(2,snapshot.rows.size)
    }

    @Test fun capturedTradePreservesASpecialTransactionForReview() {
        val page = row(10, "历史成交") + row(42, "证券代码", "方向", "成交价", "成交股数") +
            row(75, "600001", "证券买入", "13", "100") + row(112, "204001", "国债逆回购", "1.5", "10")
        val snapshot = requireNotNull(investmentSnapshot(InvestmentScene.Trades.pkg, page))
        val evidence = InvestmentEvidence.from(snapshot.json().toString(), "2026-12-07")
        assertEquals(listOf("证券买入", "国债逆回购"), evidence.rows.map { it[1] })
    }

    @Test fun compactHexinTradesReadNativeStackedCellsWithoutBorrowingFromTheNextRow() {
        val scene = InvestmentScene.Trades
        val title = row(221, "当日成交", "历史成交")
        val headings = listOf("成交时间", "成交价", "成交量", "成交额").mapIndexed { i, label ->
            OrderTextBox(listOf(46, 303, 554, 805)[i], 443, 154, 105, label)
        }
        fun trade(top: Int, name: String, time: String, direction: String) = listOf(
            OrderTextBox(46, top, 154, 56, name, "${scene.pkg}:id/stock_name"),
            OrderTextBox(92, top + 56, 199, 56, time, "${scene.pkg}:id/deal_time"),
            OrderTextBox(303, top + 30, 251, 51, "12.340", "${scene.pkg}:id/price"),
            OrderTextBox(554, top + 30, 251, 51, "200", "${scene.pkg}:id/amount"),
            OrderTextBox(805, top, 229, 56, direction, "${scene.pkg}:id/opt_type"),
            OrderTextBox(805, top + 56, 229, 56, "2468.000", "${scene.pkg}:id/deal_money"),
        )
        val first = trade(573, "样本科技", "09:38:42", "买入")
        val clipped = trade(734, "样本制造", "10:21:03", "卖出").dropLast(1)
        val third = trade(895, "样本科技", "14:01:05", "卖出")
        val page = title + headings + first + clipped + third
        val snapshot = requireNotNull(investmentSnapshot(scene.pkg, page))
        assertEquals(listOf("证券名称", "成交时间", "成交价", "成交量", "买卖方向", "成交额"), snapshot.columns)
        assertEquals(listOf(
            listOf("样本科技", "09:38:42", "12.340", "200", "买入", "2468.000"),
            listOf("样本科技", "14:01:05", "12.340", "200", "卖出", "2468.000"),
        ), InvestmentEvidence.from(snapshot.json().toString(), "2026-12-04").rows)
        assertTrue(snapshot.todayTrades)
        assertTrue(requireNotNull(investmentSnapshot(scene.pkg, page.map {
            if (it.text == "当日成交") it.copy(selected = true) else it
        })).todayTrades)
        assertNull(investmentSnapshot(scene.pkg, page.map { it.copy(viewId = null) }))
        assertNull(investmentSnapshot(scene.pkg, headings + first))
        assertNull(investmentSnapshot("com.tencent.mm", page))
    }

    @Test fun hexinHistoryUsesEachRowsPackedDateAndTime() {
        val scene = InvestmentScene.Trades
        val tabs = row(221, "当日成交", "历史成交")
        val filter = OrderTextBox(47, 445, 242, 128, "2026-11-27", "${scene.pkg}:id/qc_start_time")
        val headings = listOf(
            OrderTextBox(46, 574, 155, 105, "成交时间"),
            OrderTextBox(437, 596, 117, 60, "成交价"),
            OrderTextBox(602, 574, 179, 105, "成交量"),
            OrderTextBox(829, 574, 180, 105, "成交额"),
        )
        fun fill(offset: Int, timestamp: String) = listOf(
            OrderTextBox(46, 701 + offset, 317, 67, "样本科技"),
            OrderTextBox(92, 768 + offset, 271, 50, timestamp),
            OrderTextBox(375, 680 + offset, 227, 160, "12.340"),
            OrderTextBox(602, 680 + offset, 227, 160, "200"),
            OrderTextBox(829, 701 + offset, 205, 67, "卖出"),
            OrderTextBox(829, 768 + offset, 205, 50, "2468.000"),
        )
        val page = tabs + filter + headings + fill(0, "20261203 14:51:18") +
            fill(160, "20261201 09:38:42") + fill(320, "20261131 09:38:42")
        val snapshot = requireNotNull(investmentSnapshot(scene.pkg, page))
        assertFalse(snapshot.todayTrades)
        assertEquals("成交日期", snapshot.columns.last())
        assertEquals(listOf("2026-12-03", "2026-12-01"), snapshot.rows.map { it.last() })
        assertEquals(listOf("14:51:18", "09:38:42"), snapshot.rows.map { it[1] })
        assertEquals(snapshot.rows, InvestmentEvidence.from(snapshot.json().toString(), "2026-12-04").rows)
    }

    @Test fun repeatedFundCardsKeepTheirOwnHoldingAmountsAndIgnoreFooter(){
        val page=row(10,"基金持仓")+row(50,"沪深指数A")+row(80,"持有金额","昨日收益","持有收益")+
            row(115,"230.05","+12.11","-18")+row(175,"试验债券C")+row(209,"持有金额","昨日收益","持有收益")+
            row(245,"420.10","-1.1","+23")+row(300,"合计")+row(336,"650.15","11.01","+5")
        val data=investmentSnapshot(InvestmentScene.Funds.pkg,page)!!
        assertEquals(listOf("沪深指数A","试验债券C"),data.rows.map{it[0]})
        assertEquals("420.10",data.rows[1][1])
    }

    @Test fun watchlistKeepsNavAndDailyChangeSeparateFromFundHoldings() {
        val values=row(75,"试验成长混合A","000001","1.0450","-0.53%","11-23")
        val headings=row(42,"基金名称","基金代码","最新净值","日涨跌幅","净值日期")
        val snapshot=investmentSnapshot(InvestmentScene.Watchlist.pkg,row(10,"自选基金")+headings+values)!!
        assertEquals(InvestmentScene.Watchlist,snapshot.scene)
        assertEquals("1.0450",snapshot.rows.single()[2])
        assertNull(investmentSnapshot(InvestmentScene.Funds.pkg,fundTitle+headings+values))
        assertNull(investmentSnapshot(InvestmentScene.Watchlist.pkg,row(10,"基金自选")+headings+
            row(75,"试验成长混合A","000001","1.0450","-0.53%","02-30")))
        val tradeHeader=row(10,"历史成交")+row(42,"证券代码","方向","成交价","成交股数")
        assertNull(investmentSnapshot(InvestmentScene.Trades.pkg,tradeHeader+row(75,"600001","卖出","13%","100")))
        assertNull(investmentSnapshot(InvestmentScene.Trades.pkg,tradeHeader+row(75,"600001","买入","13","100%")))
    }

    @Test fun onlyAnExplicitInvestmentPageWithCompleteRowsAndSupportedHeadersIsEligible(){
        val holding=row(10,"持仓")+row(55,"证券名称","证券代码","市值","股票余额","持仓盈亏")+
            row(110,"样本制造","600001","12500.00","1200","-305.00")
        assertEquals(InvestmentScene.Positions,investmentSnapshot(InvestmentScene.Positions.pkg,holding)?.scene)
        assertNull(investmentSnapshot("com.tencent.mm",holding))
        assertNull(investmentSnapshot(InvestmentScene.Funds.pkg,fundHeader+fundRows))
        assertNull(investmentSnapshot(InvestmentScene.Trades.pkg,row(12,"历史成交")+row(40,"证券代码","方向","成交价","成交股数")+
            row(76,"600001","未成交","12.00","100")))
        assertNull(investmentSnapshot(InvestmentScene.Funds.pkg,fundTitle+fundHeader+fundRows.filter{it.x>170}))
        assertNull(investmentSnapshot(InvestmentScene.Funds.pkg,row(10,"交易详情")+row(45,"持有金额","当前资产")))
    }
}
