package com.shadow.life
import org.junit.Assert.*
import org.junit.Test

class BillShakeTest {
 @Test fun shakeWorksInEveryPhoneOrientationAndCoolsDown(){
   for(gravity in listOf(floatArrayOf(0f,9.8f,0f),floatArrayOf(0f,0f,9.8f),floatArrayOf(5.7f,5.7f,5.7f))){
     val g=BillShakeGesture()
     fun x(t:Long,v:Float)=g.sample(t,gravity[0]+v,gravity[1],gravity[2])
     assertFalse(x(0,0f));assertFalse(x(100,12f));assertFalse(x(115,-12f))
     assertTrue(x(240,-13f));assertFalse(x(400,14f));assertFalse(x(520,-14f))
     assertFalse(x(3100,14f));assertTrue(x(3240,-14f))
   }
 }
 @Test fun restWalkingAndSingleBumpDoNotTrigger(){
   val g=BillShakeGesture()
   for(i in 0..40)assertFalse(g.sample(i*30L,0f,9.8f+(if(i%2==0)2f else -2f),0f))
   assertFalse(g.sample(1600,12f,9.8f,0f))
   for(i in 0..20)assertFalse(g.sample(1650+i*30L,0f,9.8f,0f))
 }
 @Test fun returningShakeMayCrossAxes(){
   val g=BillShakeGesture();assertFalse(g.sample(0,0f,9.8f,0f))
   assertFalse(g.sample(100,10f,17.8f,0f))
   assertTrue(g.sample(250,-8f,-0.2f,0f))
 }
 @Test fun staleFirstPeakDoesNotTrigger(){
   val g=BillShakeGesture();g.sample(0,0f,9.8f,0f)
   assertFalse(g.sample(100,14f,9.8f,0f));assertFalse(g.sample(1000,-14f,9.8f,0f))
 }
 @Test fun onlyBillFieldsQualify(){
   assertFalse(resemblesBillDetail("聊天\n打开交易号看看\n支付成功"))
   assertFalse(resemblesBillDetail("账单列表\n实付金额：12.00"))
   assertFalse(resemblesBillDetail("聊天\n交易单号\n123456\n当前状态：支付成功"))
   assertTrue(resemblesBillDetail("账单详情\n交易单号\n123456\n当前状态：支付成功"))
 }
 @Test fun alipayRefundDetailRequiresTheReceiptAndAnIntentionalShake(){
   val page="返回\n全部账单\n账单详情\n+\n0.44\n退款成功\n查看原账单\n创建时间\n2026-01-10 12:30:00\n退款方式\n退款进度\n银行处理成功\n订单号\nTEST12345678\n商家订单号\nSHOP0001"
   assertTrue(resemblesBillDetail(page,"alipay"))
   assertTrue(resemblesBillDetail(page.replace("+\n0.44","+￥0.44"),"alipay"))
   assertFalse(resemblesBillDetail(page,"wechat"))
   for (label in listOf("查看原账单","退款成功","创建时间","退款方式","0.44","账单详情","\n订单号\n"))
     assertFalse(resemblesBillDetail(page.replace(label,""),"alipay"))
   assertFalse(resemblesBillDetail(page+"\n支付密码","alipay"))
   assertNull(paymentResultPage("com.eg.android.AlipayGphone","com.alipay.Detail",page,PaymentAutoRule("alipay","default")))
 }
}
