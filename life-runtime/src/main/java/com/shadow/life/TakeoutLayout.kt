package com.shadow.life

import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

private val whitespace = Regex("\\s+")
private val orderListTitles = setOf("我的订单","全部订单","订单列表","搜索订单")
private val orderNumberPattern = Regex("订单(?:号码|号|编号)[:：]?\\d{8,40}")
private val quantityPattern = Regex("[×xX*]\\d{1,3}(?!\\d)")
private val moneyPattern = Regex("(?:[¥￥]|实付(?:金额)?[:：]?)\\d")
private val viewportNoise = Regex("^[\\d¥￥.×xX*]+$")
private val scrollNoise = Regex("^[\\d\\s¥￥.×x]+$")

internal val takeoutPackages=mapOf("me.ele" to "eleme","me.ele.mall" to "eleme","com.taobao.taobao" to "eleme","com.jingdong.app.mall" to "jd","com.sankuai.meituan" to "meituan","com.sankuai.meituan.takeoutnew" to "meituan")
// General shopping apps still need visible takeout evidence.
internal val dedicatedTakeoutPackages=setOf("me.ele","me.ele.mall","com.sankuai.meituan.takeoutnew")
// Only set for fields decoded together from a single item. Never serialized to Life.
internal enum class OrderItemPart { Title, Price, Quantity }
internal data class OrderTextBox(val x:Int,val y:Int,val width:Int,val height:Int,val text:String,val viewId:String?=null,
                                 val selected:Boolean=false,val itemPart:OrderItemPart?=null){
 val bottom get()=y+height
 // Every field of a virtual item must be taken from the same viewport.
 val mergeY get()=when(itemPart){
  OrderItemPart.Title,OrderItemPart.Price -> bottom
  OrderItemPart.Quantity -> y
  null -> y+height/2
 }
}
internal fun takeoutText(boxes:List<OrderTextBox>)=boxes.sortedWith(compareBy<OrderTextBox>{it.y}.thenBy{it.x}).joinToString("\n"){it.text}
internal fun isTakeoutPage(boxes:List<OrderTextBox>,knownTakeoutApp:Boolean=false)=isTakeoutDetailText(takeoutText(boxes),knownTakeoutApp)

private val deliveredEarly=Regex("""(?:尊敬的[^，,\n]{1,12}会员[，,])?已提前\d{1,3}分钟送达""")
private fun aliDelivered(line:String)=line=="订单已送达" || line=="订单已送到指定位置" ||
 ("提前" in line && deliveredEarly.matches(line))

// No fee section yet. Require two distinct item rows with explicit positive paid prices.
// A free utensil, a crossed-out price or the order total must not count as a dish.
private fun hasTwoPaidRows(boxes:List<OrderTextBox>):Boolean {
 var firstBottom:Int?=null
 for(box in boxes){
  if(box.itemPart!=OrderItemPart.Price || !box.text.startsWith("实付") || !positiveItemPrice.matches(box.text))continue
  if(firstBottom!=null && box.y>=firstBottom)return true
  firstBottom=box.bottom
 }
 return false
}

private fun checkoutLabel(part:String)=part.startsWith("立即支付") || part.startsWith("去结算") ||
 part=="提交订单" || part=="确认下单" || part=="去支付" || part=="确认订单"

// Called only after an unsuccessful shake in an Ali mini-app. A partially mounted detail
// may expose only its delivery header or a handful of leaves. Never follow a list into a detail.
internal fun openingOrderMaySettle(boxes:List<OrderTextBox>):Boolean {
 if(boxes.isEmpty())return true
 var headers=0
 var evidence=false
 for(box in boxes){
  if(box.itemPart!=null){evidence=true;continue}
  val text=box.text.filterNot(Char::isWhitespace)
  if(text in orderListTitles || checkoutLabel(text) || "快递" in text || "确认收货" in text)return false
  if(aliDelivered(text)){
   headers++
   if(headers>1)return false
  }
  if(text.startsWith("价格明细") || text.startsWith("订单信息") || text=="打赏骑士" || text=="打赏骑手")evidence=true
 }
 return headers==1 || evidence || boxes.size<=2
}

internal fun isNativeOrderPage(pkg:String,boxes:List<OrderTextBox>):Boolean {
 val platform=takeoutPackages[pkg] ?: return false
 val checkoutGuard=pkg in takeoutApps
 val ali=platform=="eleme"
 val content=StringBuilder()
 var delivered=false
 var hasItems=false
 val ordered=boxes.sortedWith(compareBy<OrderTextBox>{it.y}.thenBy{it.x})
 for(box in ordered){
  // Dish names and prices cannot supply a delivery heading, brand or checkout total.
  if(ali && box.itemPart!=null){
   hasItems=true
   continue
  }
  val part=box.text.filterNot(Char::isWhitespace)
  if(part in orderListTitles)return false
  if(checkoutGuard && checkoutLabel(part))return false
  if(ali && aliDelivered(part)){
   if(delivered)return false
   delivered=true
  }
  content.append(part)
 }
 val compact=content.toString().replace("支付万式","支付方式")
 if(ali){
  if("快递" in compact || "确认收货" in compact)return false
  if(delivered && "价格明细" in compact && "实付" in compact && "配送费" in compact &&
     ("打包费" in compact || "餐盒费" in compact))return true
  if(delivered && hasItems){
   if("联系商家" in compact && ("打赏骑士" in compact || "打赏骑手" in compact) && hasTwoPaidRows(ordered))return true
   if("价格明细" !in compact && !orderNumberPattern.containsMatchIn(compact))return false
  }
 }
 if(pkg in dedicatedTakeoutPackages)return matchesTakeoutDetail(compact,true)
 val markers=when(platform){
  "eleme"->listOf("闪购","饿了么","蜂鸟")
  "jd"->listOf("京东外卖","京东秒送","达达配送","骑手正在配送")
  else->return matchesTakeoutDetail(compact,false)
 }
 // A full shopping app can show ordinary parcel orders in the same activity.
 return markers.any(compact::contains) && matchesTakeoutDetail(compact,true)
}
/** Classify visible native order text without recognizing pixels. */
internal fun isTakeoutDetailText(raw:String,knownTakeoutApp:Boolean=false):Boolean {
 val content=StringBuilder(raw.length)
 for(line in raw.lineSequence()){
  val part=line.replace(whitespace,"")
  if(part in orderListTitles)return false
  content.append(part)
 }
 return matchesTakeoutDetail(content.toString().replace("支付万式","支付方式"),knownTakeoutApp)
}
private fun matchesTakeoutDetail(text:String,knownTakeoutApp:Boolean):Boolean {
 val platform=knownTakeoutApp||listOf("闪购","饿了么","蜂鸟","美团").any(text::contains)
 if(!platform)return false
 val orderNumber=orderNumberPattern.containsMatchIn(text)
 val footer=listOf("下单时间","支付方式","订单信息","收货信息").count(text::contains)
 if(orderNumber&&footer>=2)return true
 if(!moneyPattern.containsMatchIn(text))return false
 // The first screen of a completed Meituan delivery can precede the fee rows.
 if("美团" in text && "订单已完成" in text && "订单信息" in text && "商品费用" in text &&
    "支付方式" in text && ("骑手" in text || "美团外卖" in text))return true
 val fees=listOf("打包费","包装费","餐盒费","配送费","配迭费").any(text::contains)
 if(text.contains("价格明细")&&fees&&(text.contains("实付")||orderNumber))return true
 val detailHeading=listOf("订单详情","订单已完成","订单已送到","订单已送达","已送达","已完成配送","订单配送中","骑手正在配送","商家正在备餐","订单已取消").any(text::contains)
 return detailHeading&&(fees||orderNumber||quantityPattern.containsMatchIn(text))
}
private val positiveItemPrice=Regex("""(?:实付)?[¥￥](?:[1-9]\d{0,6}(?:\.\d{1,2})?|0\.(?:[1-9]\d?|0[1-9]))""")
internal enum class AliItemStatus { AwaitingFees, Missing, Present }

// A long order can span several screens before the first fee. Only then is the
// end of the item section known, so absence of a fee is not evidence of missing food.
internal fun aliItemStatus(boxes:List<OrderTextBox>):AliItemStatus {
 val fees=boxes.asSequence().filter{
  it.itemPart==null && (it.text.startsWith("配送费")||it.text=="打包费"||it.text=="包装费"||it.text=="餐盒费"||it.text.startsWith("价格明细"))
 }.minOfOrNull{it.y}?:return AliItemStatus.AwaitingFees
 if(boxes.any{it.y<fees && it.itemPart==OrderItemPart.Price && positiveItemPrice.matches(it.text)})return AliItemStatus.Present
 val amounts=boxes.filter{it.y<fees && it.itemPart==null && positiveItemPrice.matches(it.text)}
 val paired=boxes.any{q->q.y<fees && q.itemPart==null && quantityPattern.matches(q.text) && amounts.any{p->
  p.x>q.x && p.y<=q.bottom && p.bottom>=q.y-2*q.height
 }}
 return if(paired)AliItemStatus.Present else AliItemStatus.Missing
}
internal fun hasPricedTakeoutItem(boxes:List<OrderTextBox>)=aliItemStatus(boxes)==AliItemStatus.Present
internal fun takeoutEnded(boxes:List<OrderTextBox>,platform:String="meituan"):Boolean {
 // A paid item is not the order total. Only use non-item fields to detect the footer.
 val footer=if(platform=="eleme")boxes.filter{it.itemPart==null} else boxes
 val text=takeoutText(footer).replace(whitespace,"").replace("支付万式","支付方式")
 if(platform=="eleme"){
  if("价格明细,展开" in text || "价格明细，展开" in text || "订单信息,展开" in text || "订单信息，展开" in text)return false
  if(!orderNumberPattern.containsMatchIn(text) || ("下单时间" !in text && "订单时间" !in text))return false
  val summary=footer.firstOrNull{it.text.startsWith("价格明细")}?:return false
  val orderY=footer.firstOrNull{it.text.startsWith("订单号") || it.text.startsWith("订单编号")}?.y?:return false
  // The right-hand amount can be taller than its label and sort ahead of it.
  // Match the row by its center, as Life does, without admitting a delivery fee above it.
  return footer.any{b->
   b.y<orderY && "实付" in b.text &&
    (b.text.startsWith("实付") || b.text.startsWith("总优惠") || b===summary) &&
    (b.y>=summary.y || (b.x>summary.x &&
     abs((b.y+b.height/2f)-(summary.y+summary.height/2f))<minOf(b.height,summary.height)*.6f))
  }
 }
 if(platform!="meituan")return orderNumberPattern.containsMatchIn(text)&&
  (text.contains("下单时间")||text.contains("订单时间"))&&text.contains("实付")
 if(text.contains("商品费用"))return (text.contains("订单号码")||text.contains("订单号"))&&text.contains("下单时间")&&text.contains("支付方式")&&boxes.any{it.text=="合计"||it.text=="实付"}
 return (text.contains("订单号")||text.contains("订单编号"))&&text.contains("下单时间")&&text.contains("支付方式")&&
  (text.contains("安心权益")||text.contains("常见问题")||text.contains("订单信息"))
}
/** Finger moves upward so the next, lower section of the order becomes visible. */
internal fun takeoutForwardSwipeY(height:Int,shortFirstPage:Boolean=false)=
 height*(if(shortFirstPage).72f else .78f) to height*.42f
// Item prices repeat frequently. "实付" should not turn a number into an independent anchor.
private fun OrderTextBox.isAnchor(text:String,noise:Regex):Boolean=when(itemPart){
 OrderItemPart.Price,OrderItemPart.Quantity -> false
 OrderItemPart.Title -> text.length>=2 && !noise.matches(text)
 null -> text.length>=3 && !noise.matches(text)
}
/** Compare stable body anchors; status-bar time and node ordering are not scroll progress. */
internal fun takeoutViewportUnchanged(previous:List<OrderTextBox>,next:List<OrderTextBox>,screenHeight:Int):Boolean {
 val body=(screenHeight*15/100)..(screenHeight*86/100)
 fun anchors(boxes:List<OrderTextBox>):Map<String,List<OrderTextBox>> {
  val groups=mutableMapOf<String,MutableList<OrderTextBox>>()
  for(box in boxes){
   if(box.y !in body)continue
   val text=box.text.replace(whitespace,"")
   if(box.isAnchor(text,viewportNoise))groups.getOrPut(text){mutableListOf()}.add(box)
  }
  return groups
 }
 val before=anchors(previous);val after=anchors(next)
 if(before.size<3||after.size<3)return false
 val matched=before.count{(text,boxes)->
  val candidates=after[text] ?: return@count false
  boxes.any{a->candidates.any{b->abs(a.x-b.x)<=20&&abs(a.y-b.y)<=12}}
 }
 val total=maxOf(before.size,after.size)
 return matched>=3&&matched.toDouble()/total>=.75
}

private class OffsetVotes(val firstText:String) {
 var count=0
 var multipleTexts=false
}

/** Align by independent text anchors, not global string deduplication. Fixed toolbars have zero shift. */
internal fun takeoutScrollOffset(previous:List<OrderTextBox>,next:List<OrderTextBox>,screenHeight:Int):Int? {
 // A wrapped variant may gain or lose spaces. Normalize for voting only, never
 // change the saved item text or count the same label twice as independent evidence.
 fun key(box:OrderTextBox)=if(box.text.any(Char::isWhitespace))box.text.filterNot(Char::isWhitespace) else box.text
 val byText=mutableMapOf<String,MutableList<OrderTextBox>>()
 for(b in next){
  val text=key(b)
  if(b.isAnchor(text,scrollNoise))byText.getOrPut(text){mutableListOf()}.add(b)
 }
 val allowed=24..(screenHeight*4/5)
 // Keep the first observed shift on ties, even when a product appears many times.
 val votes=linkedMapOf<Int,OffsetVotes>()
 for(a in previous){
  val text=key(a)
  if(!a.isAnchor(text,scrollNoise))continue
  for(b in byText[text] ?: continue){
   val shift=a.y-b.y
   if(shift !in allowed||abs(a.x-b.x)>=20)continue
   val bin=votes.getOrPut(shift){OffsetVotes(text)}
   bin.count++
   if(text!=bin.firstText)bin.multipleTexts=true
  }
 }
 fun neighbors(shift:Int)=(shift-12)..(shift+12)
 val best=votes.keys.maxByOrNull{shift->neighbors(shift).sumOf{votes[it]?.count ?: 0}} ?: return null
 val anchor=votes.getValue(best).firstText
 var independent=false
 var middle=neighbors(best).sumOf{votes[it]?.count ?: 0}/2
 var median:Int?=null
 for(shift in neighbors(best)){
  val bin=votes[shift] ?: continue
  if(bin.multipleTexts||bin.firstText!=anchor)independent=true
  middle-=bin.count
  if(middle<0&&median==null)median=shift
 }
 return if(independent)median else null
}
internal fun mergeTakeoutBoxes(old:List<OrderTextBox>,next:List<OrderTextBox>,offset:Int,previousOffset:Int,screenHeight:Int):List<OrderTextBox>{
 val middle=(offset+previousOffset+screenHeight)/2
 // Avoid a cut on a virtual row's midpoint. Minor differences in scroll
 // alignment could otherwise count the whole row twice or drop it entirely.
 val cut=old.firstOrNull{it.itemPart==OrderItemPart.Quantity && abs(it.y-middle)<=12}
  ?.bottom ?: middle
 return buildList {
  for(box in old)if(box.mergeY<cut)add(box)
  for(box in next)if(box.mergeY+offset>=cut)add(box.copy(y=box.y+offset))
 }
}
internal fun takeoutEnvelope(platform:String,width:Int,height:Int,boxes:List<OrderTextBox>,complete:Boolean):String{
 // Flash can insert a recommendation carousel above the merchant. A loose banner
 // price there must not replace the first grouped item's ¥0 when Life pairs rows.
 val firstItem=if(platform=="eleme")boxes.filter{it.itemPart==OrderItemPart.Title}.minOfOrNull{it.y} else null
 val groupedStart=firstItem?.takeUnless{start->boxes.any{it.y<start && quantityPattern.matches(it.text)}}
 val blocks=JSONArray()
 for(box in boxes){
  if(groupedStart!=null && box.itemPart==null && box.bottom<=groupedStart &&
     (box.text.startsWith("¥") || box.text.startsWith("￥")) && positiveItemPrice.matches(box.text))continue
  blocks.put(JSONArray().put(box.x).put(box.y).put(box.width).put(box.height).put(box.text))
 }
 val text="life.takeout.v1\n"+JSONObject().put("platform",platform).put("width",width).put("height",height).put("complete",complete).put("blocks",blocks)
 check(text.length<=12000&&boxes.size<=500){"订单内容过长，请减少采集屏数后重试"};return text
}
