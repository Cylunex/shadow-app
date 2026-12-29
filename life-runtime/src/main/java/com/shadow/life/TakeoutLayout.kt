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
internal data class OrderTextBox(val x:Int,val y:Int,val width:Int,val height:Int,val text:String,val viewId:String?=null,
                                 val selected:Boolean=false){val bottom get()=y+height}
internal fun takeoutText(boxes:List<OrderTextBox>)=boxes.sortedWith(compareBy<OrderTextBox>{it.y}.thenBy{it.x}).joinToString("\n"){it.text}
internal fun isTakeoutPage(boxes:List<OrderTextBox>,knownTakeoutApp:Boolean=false)=isTakeoutDetailText(takeoutText(boxes),knownTakeoutApp)
internal fun isNativeOrderPage(pkg:String,boxes:List<OrderTextBox>):Boolean {
 val platform=takeoutPackages[pkg] ?: return false
 val text=takeoutText(boxes)
 if(pkg in takeoutApps && boxes.any { box ->
     box.text.trim().let { it.startsWith("立即支付") || it.startsWith("去结算") ||
      it=="提交订单" || it=="确认下单" || it=="去支付" || it=="确认订单" }
    })return false
 val compact=text.replace(whitespace,"")
 if(platform=="eleme" && "订单已送达" in compact && "价格明细" in compact &&
    "实付" in compact && "配送费" in compact && ("打包费" in compact || "餐盒费" in compact) &&
    "快递" !in compact && "确认收货" !in compact)return isTakeoutDetailText(text,true)
 if(pkg in dedicatedTakeoutPackages)return isTakeoutDetailText(text,true)
 val markers=when(platform){
  "eleme"->listOf("闪购","饿了么","蜂鸟")
  "jd"->listOf("京东外卖","京东秒送","达达配送","骑手正在配送")
  else->return isTakeoutDetailText(text)
 }
 // A full shopping app can show ordinary parcel orders in the same activity.
 if(markers.none(compact::contains))return false
 return isTakeoutDetailText(text,true)
}
/** Classify visible native order text without recognizing pixels. */
internal fun isTakeoutDetailText(raw:String,knownTakeoutApp:Boolean=false):Boolean {
 val content=StringBuilder(raw.length)
 for(line in raw.lineSequence()){
  val part=line.replace(whitespace,"")
  if(part in orderListTitles)return false
  content.append(part)
 }
 val text=content.toString().replace("支付万式","支付方式")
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
internal fun hasPricedTakeoutItem(boxes:List<OrderTextBox>):Boolean {
 val fees=boxes.filter{it.text.startsWith("配送费")||it.text=="打包费"||it.text.startsWith("价格明细")}.minOfOrNull{it.y}?:return false
 val amounts=boxes.filter{it.y<fees && positiveItemPrice.matches(it.text)}
 return boxes.any{q->q.y<fees && quantityPattern.matches(q.text) && amounts.any{p->
  p.x>q.x && p.y<=q.bottom && p.bottom>=q.y-2*q.height
 }}
}
internal fun takeoutEnded(boxes:List<OrderTextBox>,platform:String="meituan"):Boolean {
 val text=takeoutText(boxes).replace(whitespace,"").replace("支付万式","支付方式")
 if(platform=="eleme" && ("价格明细,展开" in text || "价格明细，展开" in text))return false
 if(platform!="meituan")return orderNumberPattern.containsMatchIn(text)&&
  (text.contains("下单时间")||text.contains("订单时间"))&&text.contains("实付")
 if(text.contains("商品费用"))return (text.contains("订单号码")||text.contains("订单号"))&&text.contains("下单时间")&&text.contains("支付方式")&&boxes.any{it.text=="合计"||it.text=="实付"}
 return (text.contains("订单号")||text.contains("订单编号"))&&text.contains("下单时间")&&text.contains("支付方式")&&
  (text.contains("安心权益")||text.contains("常见问题")||text.contains("订单信息"))
}
/** Finger moves upward so the next, lower section of the order becomes visible. */
internal fun takeoutForwardSwipeY(height:Int)=height*.78f to height*.42f
/** Compare stable body anchors; status-bar time and node ordering are not scroll progress. */
internal fun takeoutViewportUnchanged(previous:List<OrderTextBox>,next:List<OrderTextBox>,screenHeight:Int):Boolean {
 val body=(screenHeight*15/100)..(screenHeight*86/100)
 fun anchors(boxes:List<OrderTextBox>):Map<String,List<OrderTextBox>> {
  val groups=mutableMapOf<String,MutableList<OrderTextBox>>()
  for(box in boxes){
   if(box.y !in body)continue
   val text=box.text.replace(whitespace,"")
   if(text.length>=3&&!viewportNoise.matches(text))groups.getOrPut(text){mutableListOf()}.add(box)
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
 val byText=next.groupBy{it.text}
 val allowed=24..(screenHeight*4/5)
 // Keep the first observed shift on ties, even when a product appears many times.
 val votes=linkedMapOf<Int,OffsetVotes>()
 for(a in previous){
  if(a.text.length<3||scrollNoise.matches(a.text))continue
  for(b in byText[a.text] ?: continue){
   val shift=a.y-b.y
   if(shift !in allowed||abs(a.x-b.x)>=20)continue
   val bin=votes.getOrPut(shift){OffsetVotes(a.text)}
   bin.count++
   if(a.text!=bin.firstText)bin.multipleTexts=true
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
 val cut=(offset+previousOffset+screenHeight)/2
 return old.filter{it.y+it.height/2<cut}+next.map{it.copy(y=it.y+offset)}.filter{it.y+it.height/2>=cut}
}
internal fun takeoutEnvelope(platform:String,width:Int,height:Int,boxes:List<OrderTextBox>,complete:Boolean):String{
 val blocks=JSONArray();boxes.forEach{blocks.put(JSONArray().put(it.x).put(it.y).put(it.width).put(it.height).put(it.text))}
 val text="life.takeout.v1\n"+JSONObject().put("platform",platform).put("width",width).put("height",height).put("complete",complete).put("blocks",blocks)
 check(text.length<=12000&&boxes.size<=500){"订单内容过长，请减少采集屏数后重试"};return text
}
