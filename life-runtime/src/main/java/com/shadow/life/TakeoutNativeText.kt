package com.shadow.life

import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.abs

internal const val TAKEOUT_NODE_LIMIT = 1100

internal interface TakeoutTextNode:CaptureTextNode {
 val bounds:OrderTextBox
 override fun child(index:Int):TakeoutTextNode?
}

private val copiedNumber = Regex("""(\d{8,40})\s*\n\s*复制""")
private val compactAmount = Regex("""(?:总优惠[¥￥]\d+(?:\.\d{1,2})?)?实付[¥￥]\d+(?:\.\d{1,2})?|(?:配送费(?:实付)?|总价)?[¥￥]\d+(?:\.\d{1,2})?(?:原价[¥￥]\d+(?:\.\d{1,2})?)?""")
private val itemDescription = Regex("""([^\n]{1,100})[,，]\s*\n[×xX*]\s*([1-9]\d{0,2})[,，]\s*\n((?:实付)?[¥￥]\d{1,6}(?:\.\d{1,2})?)""")

// One Ali order leaf, including an optional discount badge, a variant and a list price.
// Keep line boundaries strict so two incomplete descriptions never form an item.
private val aliItem = Regex(
 """(?:折\n)?([^¥￥×\r\n]{1,100})[,，]\n(?:([^¥￥×\r\n]{1,80})\n)?""" +
 """[×xX*][ \t]*([1-9]\d{0,2})[,，]\n实付\n([¥￥])\n(\d{1,6}(?:\.\d{1,2})?)""" +
 """(?:\n[,，]原价[¥￥]\d{1,6}(?:\.\d{1,2})?)?"""
)
internal val nonItemTitles=setOf("打包费","包装费","餐盒费","配送费","总计","合计","总价","总优惠","实付","原价","价格明细")

/** Subdivide a single virtual leaf within its actual bounds for the existing Life row format. */
internal fun orderLeaf(box:OrderTextBox,ali:Boolean=true):List<OrderTextBox> {
 val text=box.text
 if('\n' !in text)return listOf(box)
 copiedNumber.matchEntire(text)?.let{return listOf(box.copy(text=it.groupValues[1]))}
 val compact=text.filterNot(Char::isWhitespace)
 if(compactAmount.matches(compact))return listOf(box.copy(text=compact))
 if(box.width<10 || box.height<4)return emptyList()
 val short=itemDescription.matchEntire(text)
 if(short!=null){
  val (title,units,price)=short.destructured
  if(ali && (title.isBlank() || title.trim() in nonItemTitles))return emptyList()
  return itemBoxes(box,title.trim(),units,price,ali)
 }
 if(!ali || "实付" !in text)return emptyList()
 val detail=aliItem.matchEntire(if('\r' in text)text.replace("\r\n","\n") else text)?:return emptyList()
 val (rawTitle,option,units,symbol,paid)=detail.destructured
 val title=rawTitle.trim()
 if(title.isEmpty() || title in nonItemTitles || option.trim() in nonItemTitles)return emptyList()
 val label=if(option.isBlank())title else "${title}（${option.trim()}）"
 return itemBoxes(box,label,units,"实付$symbol$paid",ali=true)
}

internal fun itemBoxes(box:OrderTextBox,name:String,count:String,price:String,ali:Boolean):List<OrderTextBox> {
 val h=box.height/2
 // Rounded leaf bounds may overlap the next price by 1 px. Life uses the
 // quantity bottom as the start of the next row, so inset only that edge.
 val qtyHeight=if(ali)h-minOf(2,h/4) else h
 return listOf(
  box.copy(x=box.x+box.width/5,width=box.width/2,height=h,text=name,itemPart=if(ali)OrderItemPart.Title else null),
  box.copy(x=box.x+box.width*7/10,width=box.width*3/10,height=h,text=price,itemPart=if(ali)OrderItemPart.Price else null),
  box.copy(x=box.x+box.width/5,y=box.y+h,width=box.width/4,height=qtyHeight,text="×$count",itemPart=if(ali)OrderItemPart.Quantity else null)
 )
}

/** Keep leaf text and coordinates, including repeated quantities and prices. */
internal fun readTakeoutNodeBoxes(root:TakeoutTextNode,width:Int,height:Int,orderPlatform:String?=null,
                                 onRestricted:()->Unit={}):List<OrderTextBox>? {
 val result=mutableListOf<OrderTextBox>();var visited=0;var length=0
 fun visit(node:TakeoutTextNode,depth:Int):Boolean {
  try{
   check(++visited<=(if(orderPlatform!=null) TAKEOUT_NODE_LIMIT else 600)&&depth<=64&&node.childCount<=100)
   if(node.secret || (node.visible && node.editable)){
    onRestricted()
    error("Restricted order node")
   }
   var descendants=false
   for(i in 0 until node.childCount){val child=node.child(i)?:error("Incomplete accessibility tree");if(visit(child,depth+1))descendants=true}
   if(!node.visible)return descendants
   val text=(node.text?.trim()?.takeIf{it.isNotEmpty()}?:node.description?.trim()).orEmpty()
   length+=text.length;check(text.length<=2048&&length<=12000)
   if(text.isEmpty())return descendants
   if(!descendants){
    val b=node.bounds;val x=b.x.coerceAtLeast(0);val y=b.y.coerceAtLeast(0)
    val right=(b.x+b.width).coerceAtMost(width);val bottom=b.bottom.coerceAtMost(height)
    // A whole card's description has no reliable per-line geometry; do not invent positions.
    if(text.length<=300&&right>x&&bottom>y&&b.height<=height*.12){
     val box=OrderTextBox(x,y,right-x,bottom-y,text,b.viewId,b.selected)
     if('\n' !in text)result+=box
     else if(orderPlatform!=null)result+=orderLeaf(box,ali=orderPlatform=="eleme")
    }
   }
   return true
  }finally{node.release()}
 }
 return try{visit(root,0);joinTakeoutNumericRuns(result)}catch(_:Exception){null}
}

internal fun readTakeoutNodeBoxes(root:AccessibilityNodeInfo,width:Int,height:Int,orderPlatform:String?=null,
                                 onRestricted:()->Unit={})=readTakeoutNodeBoxes(AndroidTakeoutNode(root),width,height,orderPlatform,onRestricted)
private class AndroidTakeoutNode(private val node:AccessibilityNodeInfo):TakeoutTextNode {
 override val visible get()=node.isVisibleToUser
 override val editable get()=node.isEditable
 override val secret get()=node.isPassword||(Build.VERSION.SDK_INT>=34&&node.isAccessibilityDataSensitive)
 override val text get()=node.text?.toString()
 override val description get()=node.contentDescription?.toString()
 override val childCount get()=node.childCount
 override val bounds get()=Rect().also(node::getBoundsInScreen).let{
  @Suppress("DEPRECATION")
  val checked = if (Build.VERSION.SDK_INT >= 36) node.getChecked() == AccessibilityNodeInfo.CHECKED_STATE_TRUE
    else node.isChecked
  OrderTextBox(it.left, it.top, it.width(), it.height(), "", node.viewIdResourceName, node.isSelected || checked)
 }
 override fun child(index:Int)=node.getChild(index)?.let(::AndroidTakeoutNode)
 override fun release() = node.releaseNode()
}

private val numericPrefix = setOf("实付","¥","￥","×","x","X","*")
private val numericPart = Regex("""[¥￥]|\d{1,8}(?:[.,]\d{1,2})?|[.,]\d{0,2}""")
private val joinedNumber = Regex("""(?:实付)?[¥￥]\d{1,8}(?:[.,]\d{1,2})?|实付\d{1,8}(?:[.,]\d{1,2})?|[×xX*]\d{1,3}""")

/** WebViews sometimes expose currency, integer/fraction and quantity as separate nodes. */
internal fun joinTakeoutNumericRuns(input:List<OrderTextBox>):List<OrderTextBox> {
 val result=input.sortedWith(compareBy<OrderTextBox>{it.y}.thenBy{it.x}).toMutableList()
 for(prefix in result.toList()){
  if(prefix.text.trim() !in numericPrefix || prefix !in result)continue
  var current=prefix;val parts=mutableListOf(prefix)
  for(step in 1..4){
   val next=result.filter{it !in parts&&it.x>=current.x+current.width-2&&it.x-current.x-current.width<=maxOf(16,current.height)&&abs(it.y+it.height/2-prefix.y-prefix.height/2)<maxOf(it.height,prefix.height)*.45}
    .minByOrNull{it.x}
   if(next==null || !numericPart.matches(next.text.trim()))break
   parts+=next;current=next
  }
  val text=parts.joinToString(""){it.text.trim()}
  if(parts.size>1&&joinedNumber.matches(text)){
   val left=parts.minOf{it.x};val top=parts.minOf{it.y}
   result.removeAll(parts.toSet());result+=OrderTextBox(left,top,parts.maxOf{it.x+it.width}-left,parts.maxOf{it.bottom}-top,text)
  }
 }
 return result
}
