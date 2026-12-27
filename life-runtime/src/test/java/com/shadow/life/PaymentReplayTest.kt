package com.shadow.life

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class PaymentReplayTest {
    private val input = Json.parseToJsonElement(javaClass.getResourceAsStream("/payment-cases.json")!!.bufferedReader().use { it.readText() }).jsonObject
    private fun case(id: Int) = input.getValue("cases").jsonArray[id - 1].jsonObject
    private fun frame(id: Int, index: Int = 0) = case(id).getValue("frames").jsonArray[index].jsonObject.getValue("text").jsonPrimitive.content
    private fun result(id: Int, index: Int = 0, suffix: String = ""): PaymentPageResult? {
        val platform = case(id).getValue("platform").jsonPrimitive.content
        val pkg = input.getValue("defaults").jsonObject.getValue("packages").jsonObject.getValue(platform).jsonPrimitive.content
        return paymentResultPage(pkg, "$pkg.wallet.PayResultUI", frame(id,index)+suffix, PaymentAutoRule(platform,"default"))
    }
    @Test fun couponsAndReceiptsNeverCompletePayments() {
        assertFalse(result(1)?.complete == true)
        assertTrue(result(1,1)!!.complete)
        assertNull(result(2))
        assertNull(result(2,1))
        assertNull(result(9))
    }
    @Test fun currencyAndIdentityCanArriveLate() {
        for (id in 3..4) {
            assertFalse(result(id)!!.complete)
            assertTrue(result(id,1)!!.complete)
            assertNotEquals(result(id)!!.identity,result(id,1)!!.identity)
        }
        assertFalse(result(4)!!.hasTransaction)
        assertEquals(result(3,1)!!.identity,result(3,2,"\n12:34\n广告")!!.identity)
    }
    @Test fun aliasesAndCleanResultsRemainUsable() {
        for (id in 5..8) assertTrue(result(id)!!.complete)
        assertEquals(result(5)!!.identity,result(5,1)!!.identity)
    }
    @Test fun refundsCanBeSavedAsSingleBillMaterial() {
        for (i in 1..3) assertTrue(resemblesBillDetail(frame(7,i)))
    }
    @Test fun onlyPaymentEvidenceChangesTheMarker() {
        val success = result(3,1)!!
        assertEquals(success.identity, result(3,1,"\n返回应用\n领取优惠券20元\n12:34:56")!!.identity)
        assertNotEquals(success.identity, result(3,1,"\n付款方式：招商银行信用卡(1234)")!!.identity)
        assertTrue(result(3,0,"\n币种：人民币")!!.complete)
        assertFalse(result(3,1,"\n币种：USD")!!.complete)
        assertNull(result(3,1,"\n收入"))
        assertNull(result(3,1,"\n收支方向：收入"))
        assertNull(result(3,1,"\n交易方向：对方付款"))
        assertNull(result(3,1,"\n+￥12.50"))
        assertNull(result(3,1,"\n+\n￥12.50"))
        assertNull(result(3,1,"\n收入金额：12.50元"))
        assertNull(result(3,1,"\n对方已付款"))
        assertTrue(result(8,0,"\n商家可扫码退款或查询交易")!!.complete)
        assertTrue(result(3,1,"\n收款方全称\n商家可扫码退款或查询交易")!!.complete)
        val changed = paymentResultPage("com.tencent.mm","com.tencent.mm.wallet.PayResultUI",
            frame(3,1)+"\n收入",PaymentAutoRule("wechat","default"),success.transactionMarker)!!
        assertNull(paymentResultPage("com.tencent.mm","com.tencent.mm.wallet.PayResultUI",
            frame(8)+"\n收入",PaymentAutoRule("wechat","default"),success.transactionMarker))
        assertFalse(changed.complete)
        assertNotEquals(success.identity,changed.identity)
        val mismatched = frame(3,1).replace("交易单号","支付宝交易号")
        assertFalse(paymentResultPage("com.tencent.mm","com.tencent.mm.wallet.PayResultUI",
            mismatched,PaymentAutoRule("wechat","default"))!!.hasTransaction)
        assertNull(paymentResultPage("com.tencent.mm","com.tencent.mm.wallet.PayResultUI",
            frame(3,1).replace("￥12.50","+￥12.50"),PaymentAutoRule("wechat","default")))
        for (word in listOf("红包","返现","返利","奖励","订单总额","积分","可用余额","原价")) {
            val coupon = frame(1).replace("优惠券",word)
            assertFalse(paymentResultPage("com.tencent.mm","com.tencent.mm.wallet.PayResultUI",
                coupon,PaymentAutoRule("wechat","default"))!!.complete)
        }
    }
    @Test fun aVisitFinishesEvenUnderContinuousUpdates() {
        val cycle = PaymentReadCycle()
        val first = cycle.start("owner:source:window")!!
        repeat(100) { assertNull(cycle.start("owner:source:window")) }
        val next = cycle.start("owner:source:window",reentered=true)!!
        assertFalse(cycle.current("owner:source:window",first))
        assertTrue(cycle.current("owner:source:window",next))
        val other = cycle.start("other:source:window")!!
        assertFalse(cycle.current("owner:source:window",next))
        assertTrue(cycle.current("other:source:window",other))
        cycle.invalidate()
        assertFalse(cycle.current("other:source:window",other))
        assertNotNull(cycle.start("other:source:window"))
    }
}
