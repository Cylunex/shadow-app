package com.shadow.life
import org.junit.Test
import org.junit.Assert.*
class TakeoutLayoutTest {
 private fun b(y:Int,text:String,x:Int=200)=OrderTextBox(x,y,200,30,text)
 @Test fun readingLowerContentAlwaysMovesFingerUpward(){
  for(height in listOf(1280,1920,2400)){val (start,end)=takeoutForwardSwipeY(height)
   assertTrue(start>end);assertTrue(start<height*.9f);assertTrue(end>height*.2f)
  }
 }
 @Test fun stationaryBodyIgnoresClockChangesOcrOrderingAndSmallJitter(){
  val old=listOf(b(25,"20:59"),b(60,"订单详情"),b(400,"合成商品甲"),b(600,"合成商品乙"),b(800,"合成商品丙"),b(1000,"合成商品丁"))
  val next=listOf(b(25,"21:00"),b(60,"订单详情"))+old.drop(2).reversed().map{it.copy(y=it.y+3)}
  assertTrue(takeoutViewportUnchanged(old,next,1400))
  assertFalse(takeoutViewportUnchanged(old,next.map{if(it.y>200)it.copy(y=it.y-100)else it},1400))
  assertFalse(takeoutViewportUnchanged(old,next.map{if(it.y>200)it.copy(text="其他内容${it.y}")else it},1400))
  assertFalse(takeoutViewportUnchanged(old.take(2),next.take(2),1400))
 }
 @Test fun stationaryBodyCountsDistinctNormalizedAnchorsAndChecksAllCopies(){
  val old=listOf(b(300,"合成 商品甲"),b(460,"合成商品甲"),b(600,"合成商品乙"),b(800,"合成商品丙"),b(950,"原页面文字"))
  val next=listOf(b(472,"合成商品甲",220),b(600,"合成商品乙"),b(800,"合成商品丙"),b(900,"新页面文字"))
  assertTrue(takeoutViewportUnchanged(old,next,1400))
  assertFalse(takeoutViewportUnchanged(old,next+b(960,"另一行文字"),1400))
  assertFalse(takeoutViewportUnchanged(old,next.drop(1),1400))
  assertFalse(takeoutViewportUnchanged(old.take(3),old.take(3),1400))
 }
 @Test fun finalShortScrollAlignsWithoutUsingFixedHeader(){
  val old=listOf(b(60,"订单详情"),b(700,"合成商品甲"),b(850,"合成商品乙"),b(1000,"价格明细"))
  val next=listOf(old.first())+old.drop(1).map{it.copy(y=it.y-80)}
  assertEquals(80,takeoutScrollOffset(old,next,1400))
  assertNull(takeoutScrollOffset(old,old.map{it.copy(y=it.y+3)},1400))
 }
 @Test fun alignsMovingContentAndIgnoresFixedHeaderAndRepeatedQuantities(){
  val old=listOf(b(50,"订单详情"),b(700,"合成商品甲"),b(740,"×1"),b(900,"合成商品乙"),b(940,"×1"),b(1200,"商品合计"))
  val next=listOf(b(50,"订单详情"))+old.drop(1).map{it.copy(y=it.y-400)}
  assertEquals(400,takeoutScrollOffset(old,next,1400))
  val merged=mergeTakeoutBoxes(old,next,400,0,1400)
  assertEquals(2,merged.count{it.text=="×1"});assertEquals(1,merged.count{it.text=="订单详情"})
 }
 @Test fun refusesUnrelatedPagesAndOneAnchor(){
  assertNull(takeoutScrollOffset(listOf(b(700,"唯一商品")),listOf(b(300,"唯一商品")),1400))
  assertNull(takeoutScrollOffset(listOf(b(700,"旧订单甲"),b(800,"旧订单乙")),listOf(b(300,"新订单甲"),b(400,"新订单乙")),1400))
 }
 @Test fun tiedScrollGroupsUseFirstObservedShiftAndUpperMedian(){
  val old=listOf(b(850,"合成商品甲"),b(820,"合成商品乙"),b(640,"合成商品丙"),b(710,"合成商品丁"))
  val shifts=listOf(400,412,100,112)
  val next=old.mapIndexed{i,box->box.copy(y=box.y-shifts[i])}
  assertEquals(412,takeoutScrollOffset(old,next,1400))
  assertEquals(112,takeoutScrollOffset(old.reversed(),next,1400))
 }
 @Test fun repeatedProductVotesKeepTheirWeightButNeedAnIndependentLabel(){
  val repeated=List(120){b(800,"重复商品")}
  val next=listOf(b(500,"重复商品"),b(495,"重复商品"),b(490,"重复商品"))
  assertNull(takeoutScrollOffset(repeated,next,1400))
  assertEquals(305,takeoutScrollOffset(repeated+b(900,"合成商品乙"),next+b(590,"合成商品乙"),1400))
  val copies=List(120){b(500,"重复商品")}
  assertEquals(300,takeoutScrollOffset(repeated+b(900,"合成商品乙"),copies+b(588,"合成商品乙"),1400))
  assertNull(takeoutScrollOffset(repeated+b(900,"合成商品乙"),copies+b(587,"合成商品乙"),1400))
 }
 @Test fun scrollAlignmentKeepsHorizontalAndVerticalBounds(){
  val old=listOf(b(900,"合成商品甲"),b(980,"合成商品乙"))
  fun offset(shift:Int,x:Int)=takeoutScrollOffset(old,old.map{it.copy(y=it.y-shift,x=x)},1000)
  assertEquals(24,offset(24,219))
  assertEquals(800,offset(800,219))
  assertNull(offset(23,219))
  assertNull(offset(801,219))
  assertNull(offset(400,220))
 }
 @Test fun requiresAnOrderPageAndKeepsIncompleteOrdersVisible(){
  assertFalse(isTakeoutPage(listOf(b(10,"订单列表"),b(50,"闪购"))))
  assertTrue(isTakeoutPage(listOf(b(10,"订单已送到指定位置"),b(50,"闪购"),b(100,"×1"),b(120,"实付¥19.98"))))
  assertFalse(takeoutEnded(listOf(b(10,"订单号"),b(30,"下单时间"))))
  assertTrue(takeoutEnded(listOf(b(10,"订单号"),b(30,"下单时间"),b(50,"支付万式"),b(80,"订单信息"))))
 }
 @Test fun acceptsSplitHeadingAndKnownAppWithoutVisibleBrand(){
  assertTrue(isTakeoutDetailText("订单已送到\n指定位置\n× 1\n实付 ¥19.98",true))
  assertTrue(isTakeoutDetailText("订单详情\n合成商品\nx1\n￥23.26",true))
  assertFalse(isTakeoutDetailText("订单详情\nx1\n￥23.26"))
 }
 @Test fun meituanRequiresBrandOutsideDedicatedAppAndRejectsOrderList(){
  val detail=listOf(b(100,"订单详情"),b(200,"×1"),b(300,"实付￥24"))
  assertTrue(isNativeOrderPage("com.sankuai.meituan.takeoutnew",detail))
  assertFalse(isNativeOrderPage("com.sankuai.meituan",detail))
  assertTrue(isNativeOrderPage("com.sankuai.meituan",detail+b(90,"美 团快送")))
  assertFalse(isNativeOrderPage("com.sankuai.meituan.takeoutnew",detail+b(90,"全部 订单")))
 }
 @Test fun acceptsMiddleAndFooterOfAnOrderWithoutItsTitle(){
  assertTrue(isTakeoutDetailText("打包费 ¥2\n配送费 实付¥0\n价格明细\n实付¥19.98",true))
  assertTrue(isTakeoutDetailText("订单号\n800000000000001\n下单时间\n2026-10-30 19:00:00\n支付方式\n支付宝",true))
  assertFalse(isTakeoutDetailText("订单号\n800000000000001\n下单时间",true))
 }
 @Test fun meituanMetadataBeforeProductsDoesNotEndCollection(){
  val metadata=listOf(b(100,"订单已完成"),b(200,"美团快送"),b(300,"订单号码"),b(340,"300000000000000001"),b(400,"下单时间"),b(440,"2026-11-01 12:20:01"),b(500,"支付方式"),b(540,"在线支付"),b(600,"订单信息"),b(700,"商品费用"))
  assertTrue(isTakeoutPage(metadata));assertFalse(takeoutEnded(metadata))
  assertTrue(takeoutEnded(metadata+listOf(b(800,"合计"),b(800,"¥20.60",900))))
 }
 @Test fun rejectsOrderListsShopMenusAndPaymentPages(){
  assertFalse(isTakeoutDetailText("我的订单\n订单已送达\n×1\n实付¥19.98\n再来一单",true))
  assertFalse(isTakeoutDetailText("全部订单\n订单详情\n×1\n实付¥19.98",true))
  assertFalse(isTakeoutDetailText("闪购\n商家菜单\n×1\n¥19.98\n去结算",true))
  assertFalse(isTakeoutDetailText("支付成功\n实付¥19.98\n订单号800000000000001",true))
  assertFalse(isTakeoutDetailText("订单详情\n闪购",true))
 }
}
