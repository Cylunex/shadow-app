package com.shadow.life

import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.abs

internal interface TakeoutTextNode:CaptureTextNode {
 val bounds:OrderTextBox
 override fun child(index:Int):TakeoutTextNode?
}

/** Keep leaf text and coordinates, including repeated quantities and prices. */
internal fun readTakeoutNodeBoxes(root:TakeoutTextNode,width:Int,height:Int):List<OrderTextBox>? {
 val result=mutableListOf<OrderTextBox>();var visited=0;var length=0
 fun visit(node:TakeoutTextNode,depth:Int):Boolean {
  try{
   check(++visited<=600&&depth<=64&&node.childCount<=100)
   check(!node.secret&&!(node.visible&&node.editable))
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
    if(text.length<=300&&!text.contains('\n')&&right>x&&bottom>y&&b.height<=height*.12)
     result+=OrderTextBox(x,y,right-x,bottom-y,text,b.viewId,b.selected)
   }
   return true
  }finally{node.release()}
 }
 return try{visit(root,0);joinTakeoutNumericRuns(result)}catch(_:Exception){null}
}

internal fun readTakeoutNodeBoxes(root:AccessibilityNodeInfo,width:Int,height:Int)=readTakeoutNodeBoxes(AndroidTakeoutNode(root),width,height)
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

/** WebViews sometimes expose currency, integer/fraction and quantity as separate nodes. */
internal fun joinTakeoutNumericRuns(input:List<OrderTextBox>):List<OrderTextBox> {
 val result=input.sortedWith(compareBy<OrderTextBox>{it.y}.thenBy{it.x}).toMutableList()
 for(prefix in result.toList()){
  if(prefix !in result)continue
  if(prefix.text.trim() !in setOf("实付","¥","￥","×","x","X","*"))continue
  var current=prefix;val parts=mutableListOf(prefix)
  repeat(4){
   val next=result.filter{it !in parts&&it.x>=current.x+current.width-2&&it.x-current.x-current.width<=maxOf(16,current.height)&&abs(it.y+it.height/2-prefix.y-prefix.height/2)<maxOf(it.height,prefix.height)*.45}
    .minByOrNull{it.x}
   if(next!=null&&Regex("^(?:[¥￥]|\\d{1,8}(?:[.,]\\d{1,2})?|[.,]\\d{1,2})$").matches(next.text.trim())){parts+=next;current=next}
  }
  val text=parts.joinToString(""){it.text.trim()}
  if(parts.size>1&&Regex("^(?:(?:实付)?[¥￥]\\d{1,8}(?:[.,]\\d{1,2})?|实付\\d{1,8}(?:[.,]\\d{1,2})?|[×xX*]\\d{1,3})$").matches(text)){
   val left=parts.minOf{it.x};val top=parts.minOf{it.y}
   result.removeAll(parts.toSet());result+=OrderTextBox(left,top,parts.maxOf{it.x+it.width}-left,parts.maxOf{it.bottom}-top,text)
  }
 }
 return result
}
