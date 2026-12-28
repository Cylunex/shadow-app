package com.shadow.life

internal val billPlatforms = mapOf("com.tencent.mm" to "wechat", "com.eg.android.AlipayGphone" to "alipay")
internal fun shakeKey(account: String, pkg: String) = "bill_shake:${account}:${pkg}"

internal val paidAmountLabels = setOf("实付金额","实付","实付款","实际支付","实际付款","支付金额","付款金额")

// Remove gravity before comparing motion vectors, so the same wrist motion works
// with the phone upright, flat or tilted. Require a reversal, not a single bump.
internal class BillShakeGesture {
    private var gravity:FloatArray?=null
    private var first:FloatArray?=null
    private var firstAt = -1L
    private var quietUntil = 0L
    fun sample(ms: Long, x: Float, y: Float, z: Float): Boolean {
        val raw=floatArrayOf(x,y,z)
        val g=gravity?:run{gravity=raw;return false}
        val motion=FloatArray(3){i->g[i]=0.8f*g[i]+0.2f*raw[i];raw[i]-g[i]}
        if(ms<quietUntil)return false
        val size=kotlin.math.sqrt(motion.sumOf{(it*it).toDouble()}).toFloat()
        if(size<7f)return false
        val direction=FloatArray(3){motion[it]/size}
        val previous=first
        if(previous!=null && ms-firstAt in 70..700 && (0..2).sumOf{(previous[it]*direction[it]).toDouble()} < -0.3){
            first=null;firstAt=-1;quietUntil=ms+2500;return true
        }
        if(previous==null || ms-firstAt>700){first=direction;firstAt=ms}
        return false
    }
}

// A gesture in a chat, a wallet home page or a list is not a request to upload its text.
internal fun resemblesBillDetail(text: String, platform: String? = null): Boolean {
    val lines = text.lineSequence().map(String::trim).toList()
    fun hasLabel(vararg labels: String) = lines.any { line ->
        labels.any { line == it || line.startsWith("$it：") || line.startsWith("$it:") }
    }
    val detail = lines.any { it in setOf("账单详情","交易详情","订单详情","支付详情","账单明细") }
    // This Alipay receipt uses an unlabelled credit and 创建时间 instead of 支付时间.
    if (platform == "alipay" && "账单详情" in lines && "退款成功" in lines &&
        "查看原账单" in lines && hasLabel("创建时间") && hasLabel("退款方式") &&
        hasLabel("订单号", "原交易号", "原交易单号") &&
        lines.any { Regex("""[+＋]?\s*[¥￥]?\s*\d{1,12}\.\d{1,2}元?""").matches(it) }) {
        return lines.none { it == "聊天" || it == "账单列表" || it.contains("验证码") || it.contains("支付密码") }
    }
    return detail && hasLabel("交易号","交易单号","微信支付单号","支付宝交易号","订单号","订单编号","原交易号","原交易单号") &&
        hasLabel("支付时间","付款时间","交易时间",*paidAmountLabels.toTypedArray(),"退款金额","已退金额",
            "已退款金额","累计已退","累计已退金额","累计退款","累计退款金额","累计已退款","累计已退款金额","退款总额",
            "本次退款","本次退款金额","本次已退","单次退款金额","本笔退款金额","当前状态","交易状态")
}
