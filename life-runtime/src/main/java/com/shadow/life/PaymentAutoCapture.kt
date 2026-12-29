package com.shadow.life

import java.math.BigDecimal
import java.security.MessageDigest

internal fun paymentAutoKey(account:String,pkg:String)="payment_auto:$account:$pkg"
internal data class PaymentAutoRule(val platform:String,val sourceAccount:String)
internal data class PaymentPageResult(val identity:String,val transactionMarker:String?,val complete:Boolean){
    val hasTransaction get()=transactionMarker!=null
}

/** A prefilter for collection. The server remains responsible for interpreting and booking money. */
internal fun paymentResultPage(pkg:String,activity:String,text:String,rule:PaymentAutoRule,previousTransaction:String?=null):PaymentPageResult? {
    if(rule.platform !in setOf("wechat","alipay"))return null
    val lines=text.lineSequence().map(String::trim).filter(String::isNotBlank).toList()
    if(lines.any{it in setOf("账单详情","交易详情","账单列表","全部账单","订单详情","聊天","收款成功","退款成功")})return null
    if(listOf("支付密码","验证码","确认付款","确认支付","待付款","支付失败","交易关闭","退款处理中").any(text::contains))return null
    if(lines.none{it.removePrefix("当前状态：").removePrefix("交易状态：") in setOf("支付成功","付款成功","交易成功")})return null
    val native=billPlatforms[pkg]==rule.platform
    val nativeActivity=when(rule.platform){
        "wechat"->activity.startsWith("com.tencent.mm.")&&listOf("wallet","wxpay","remittance","UIPageFragmentActivity","WxaLiteApp").any{activity.contains(it,true)}
        else->activity.startsWith("com.alipay.")||activity.startsWith("com.eg.android.AlipayGphone.")
    }
    val completed=lines.any{it in setOf("完成","返回商家","返回商户","返回应用","完成付款","继续购物")}
    if(native){if(!nativeActivity||!completed)return null}
    else if(!completed||!(if(rule.platform=="wechat")text.contains("微信支付") else text.contains("支付宝")))return null
    if(activity.contains("detail",true)||activity.contains("history",true))return null
    fun values(labels:Set<String>):List<String> = lines.flatMapIndexed { i,line ->
        labels.flatMap{label->when{line==label||line=="$label："||line=="$label:"->listOfNotNull(lines.getOrNull(i+1));line.startsWith("$label：")||line.startsWith("$label:")->listOf(line.substring(label.length+1).trim());else->emptyList()}}
    }
    val payments = values(paidAmountLabels)
    val income = lines.any(incomeHeading::matches) || payments.any { it.startsWith("+") || it.startsWith("＋") } ||
        values(setOf("收支","收/支","收支类型","收支方向","资金方向","交易方向","交易类型"))
            .any { incomeHeading.matches(it) || it=="收款" }
    val excluded = lines.any { it!="商家可扫码退款或查询交易" && marketing.containsMatchIn(it) }
    val heading = if (native && payments.isEmpty() && !excluded)
        lines.filter { amount.matches(it) && !it.startsWith("-") && !it.startsWith("−") }
    else emptyList()
    val selected = payments.ifEmpty { heading }
    val amounts = selected.mapNotNull { amount.matchEntire(it)?.groupValues?.get(1)?.toBigDecimalOrNull()?.stripTrailingZeros() }
        .distinct().sorted()
    val issuedLabel = if (rule.platform=="wechat") "微信支付单号" else "支付宝交易号"
    val ids = values(setOf("交易单号","交易号",issuedLabel)).filter(transaction::matches).distinct().sorted()
    val orders = values(setOf("订单号","订单编号","商户订单号","商家订单号")).filter(transaction::matches).distinct().sorted()
    val times = values(setOf("支付时间","付款时间","交易时间")).filter(timestamp::matches).distinct().sorted()
    // Do not start a collection from a credit or contradictory result. A late conflict on a
    // result we already saved must reach the same server-side review path as shake capture.
    val conflict = income || amounts.size > 1 || ids.size > 1 || times.size > 1
    val transactionMarker = ids.singleOrNull()?.let { paymentCaptureHash("${rule.platform}:${rule.sourceAccount}:$it") }
    if (conflict && (transactionMarker==null || transactionMarker!=previousTransaction)) return null
    if (amounts.any { it <= BigDecimal.ZERO }) return null
    if (amounts.isEmpty() && !conflict && (!native || ids.isEmpty() || times.isEmpty())) return null
    val currencies = values(setOf("币种","货币","交易币种","交易货币")).map { it.uppercase() }.distinct().sorted()
    val currencyOnAmount = selected.any { amount.matches(it) && (it.contains('¥') || it.contains('￥') || it.endsWith("元")) }
    val foreign = currencies.any { it !in setOf("CNY","RMB","人民币") } || foreignCurrency.containsMatchIn(text)
    val cny = !foreign && (currencyOnAmount || currencies.isNotEmpty())
    val method = values(setOf("支付方式","付款方式","扣款方式")).distinct().sorted()
    // Only material evidence belongs in the key. Never hash the full tree or include ads/clocks.
    val evidence = listOf(rule.platform, rule.sourceAccount, ids, orders, times, amounts, payments.isNotEmpty(),
        currencyOnAmount, currencies, foreign, income, method)
    val complete = !conflict && cny && amounts.size == 1 && ids.size == 1 && times.size == 1
    return PaymentPageResult(paymentCaptureHash(evidence.toString()),transactionMarker,complete)
}
private val transaction = Regex("^[A-Za-z0-9_-]{8,120}$")
private val timestamp = Regex("^\\d{4}[-年]\\d{1,2}[-月]\\d{1,2}日? \\d{1,2}:\\d{2}:\\d{2}$")
private val amount = Regex("^[-−+＋]?\\s*(?:[¥￥]\\s*)?(\\d{1,12}(?:\\.\\d{1,2})?)(?:\\s*元)?$")
private val incomeHeading = Regex("^(?:收入(?:金额)?|收款金额|本人收款|对方已?付款|我已收款|已收款|收款成功|[+＋])\\s*[:：]?\\s*(?:[+＋]?\\s*[¥￥]?\\s*\\d+(?:\\.\\d{1,2})?\\s*元?)?$")
private val marketing = Regex("优惠|券|折扣|抵扣|红包|返现|返利|奖励|积分|订单总额|订单金额|原价|总价|余额|手续费|运费|配送费|退款|已退|立减|满减")
private val foreignCurrency = Regex("\\b(?:USD|HKD|JPY|EUR|GBP|AUD|CAD|SGD|KRW)\\b|美元|港元|港币|日元|欧元|英镑|韩元|新加坡元|澳元|加元|\\$",RegexOption.IGNORE_CASE)
internal fun paymentCaptureHash(value:String)=MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString(""){"%02x".format(it)}

/** Coalesce content changes for one visit, including events after the final read. */
internal class PaymentReadCycle {
    private var generation=0L
    private var target:String?=null
    fun select(key:String):Long {if(key!=target){target=key;generation++};return generation}
    fun start(key:String,reentered:Boolean=false):Long? {
        if(target==key && !reentered)return null
        if(target==key)invalidate()
        return select(key)
    }
    fun current(key:String,token:Long)=target==key&&generation==token
    fun invalidate(){target=null;generation++}
}

internal interface CaptureTextNode {
    val visible:Boolean;val editable:Boolean;val secret:Boolean
    val enabled:Boolean get()=true
    val selected:Boolean get()=false
    val focused:Boolean get()=false
    val actionable:Boolean get()=false
    val text:String?;val description:String?;val childCount:Int
    fun footerBox(value:String):OrderTextBox?=null
    fun child(index:Int):CaptureTextNode?
    fun release(){}
}
/** Reject partial trees: an unread child may contain an authentication input. */
internal fun readCompleteCaptureText(root:CaptureTextNode,strict:Boolean,controls:TakeoutControls?=null):String? {
    val queue=java.util.ArrayDeque<Pair<CaptureTextNode,Int>>();queue.add(root to 0)
    val lines=linkedSetOf<String>();var count=0;var length=0
    fun reject():String? { controls?.rejected=true;return null }
    val limit=if(controls!=null) TAKEOUT_NODE_LIMIT else 600
    try{
        while(queue.isNotEmpty()){
            val (node,depth)=queue.removeFirst()
            try{
                if(++count+queue.size+node.childCount>limit||depth>64||node.childCount>100)return reject()
                if(node.secret||strict&&node.visible&&node.editable)return reject()
                if(controls!=null && node.visible && node.editable && node.focused)controls.editing=true
                if(node.visible&&!node.editable){
                    for(value in listOfNotNull(node.text,node.description).map(String::trim).filter(String::isNotEmpty).distinct()){
                        length+=value.length;if(value.length>2048||length>12000)return reject()
                        lines.add(value)
                        controls?.visit(value, node.enabled && node.actionable, node.selected, node.footerBox(value))
                    }
                }
                for(i in 0 until node.childCount){val child=node.child(i)?:return null;queue.add(child to depth+1)}
            }finally{node.release()}
        }
        return lines.takeIf{it.isNotEmpty()}?.joinToString("\n")
    }finally{queue.forEach{it.first.release()}}
}
