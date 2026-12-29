package com.shadow.life

internal enum class TakeoutStage { Ignore, Menu, Cart, Checkout }
// Only changes to the selected quantity or subtotal can extend a round within this stage.
internal data class TakeoutScene(val stage: TakeoutStage, val reason: String, val selection: Int = 0) {
    val actionable get() = stage != TakeoutStage.Ignore
}

// Collect only the extra control evidence needed for this frame, during the existing text walk.
// A disabled "去结算" (empty basket) and an ad mentioning checkout are not buttons to act on.
internal class TakeoutControls {
    var basket = false
    var submit = false
    var basketCount: String? = null
    var option = false
    var selectedLater = false
    var editing = false
    var rejected = false

    var immediateSelected = false
    private val footer = linkedSetOf<OrderTextBox>()
    private var checkout: OrderTextBox? = null
    private var pay: OrderTextBox? = null
    private var overflow = false

    // Only exact, enabled controls anchor a price. No cross-frame or whole-page price searches.
    fun visit(label: String, enabled: Boolean, selected: Boolean, box: OrderTextBox? = null) {
        if (label.length > 80) return
        if (selected) {
            if (future.containsMatchIn(label) || label.startsWith("预约")) selectedLater = true
            if (immediate.any(label::startsWith)) immediateSelected = true
        }
        if (box != null && numeric.matches(label)) {
            if (footer.size < 48) footer.add(box) else overflow = true
        }
        if (!enabled || label.length > 36) return
        val button = label.trimEnd('，', ',', ' ').removeSuffix("按钮").trimEnd('，', ',', ' ')
            .filterNot(Char::isWhitespace)
        when (button) {
            "去结算", "去下单", "结算", "去凑单结算" -> { basket = true; if (box != null) checkout = box }
            "提交订单", "确认下单", "立即支付", "去支付", "确认并支付", "提交并支付" -> { submit = true; if (box != null) pay = box }
            "加入购物车", "加入购物袋", "选好了", "确定规格", "加入餐车", "加入购物篮" -> option = true
            else -> {
                checkoutButton.matchEntire(button)?.let {
                    basket = true
                    basketCount = it.groupValues[1]
                }
                if (payButton.matches(button)) submit = true
            }
        }
    }

    fun bottomAmount(): String? {
        val button = (if (submit) pay else checkout) ?: return null
        if (overflow || footer.isEmpty()) return null
        val center = button.y + button.height / 2
        val row = footer.filter { it.x + it.width <= button.x &&
            it.height >= button.height * .32 && it.height <= button.height * 1.6 &&
            kotlin.math.abs(it.y + it.height / 2 - center) <= button.height * .46 }
        return joinTakeoutNumericRuns(row).filter { price.matches(it.text) && it.height >= button.height * .50 }
            .singleOrNull()?.text
    }

    private companion object {
        val numeric = Regex("""[¥￥.\d]{1,11}""")
        val price = Regex("""[¥￥](?:[1-9]\d{0,4}(?:\.\d{1,2})?|0\.(?:[1-9]\d?|0[1-9]))""")
        val checkoutButton = Regex("""(?:去)?结算[（(]([1-9]\d{0,2})[）)]""")
        val payButton = Regex("""(?:立即支付|确认支付|提交订单)[¥￥]\d{1,5}(?:\.\d{1,2})?""")
    }
}

private val future = Regex("明天|明日|后天|后日|次日|明早|明晚")
private val deliveryDate = Regex("""(?:预约|送达|配送|自取)(?:时间)?[：:\s]*(?:20\d\d[年/-])?\d{1,2}[月/-]\d{1,2}|\d{1,2}月\d{1,2}日.{0,12}(?:送达|自取|配送)""")
private val money = Regex("""[¥￥]\s*[0-9]""")
private val quantity = Regex("""(?:[×xX*]\s*[1-9]\d{0,2}(?!\d)|(?:共|已选)\s*[1-9]\d{0,2}\s*[件份杯个])""")
private val cartCount = Regex("""购物车[，,\s]*(?:已添加|已选(?:择)?|共|内有)?\s*([1-9]\d{0,2})\s*件商品""")
private val discounted = Regex("""[¥￥]\d{1,5}(?:\.\d{1,2})?券后约[¥￥]?([1-9]\d{0,4}(?:\.\d{1,2})?|0\.(?:[1-9]\d?|0[1-9]))(?![\d.])""")
private val standardSlot = Regex("""\d{1,2}[:：]\d{2}\s*[-~至–—]\s*\d{1,2}[:：]\d{2}""")
private val booked = Regex("""(?:已预约|预约(?:配送|送达)?[，,：:\s]*(?:今天|今晚|\d{1,2}[:：点]))""")
private val amount = Regex("""(?:合计|应付|小计|已选商品|商品总价|优惠后|实付|立即支付|确认支付|提交订单)[\s:：]{0,6}[¥￥]\s{0,4}(?:[1-9]\d{0,5}(?:\.\d{1,2})?|0\.(?:[1-9]\d?|0[1-9]))""")
private val sensitiveActivity = listOf("cashier", "paypassword", "payresult", "paymentactivity", "payactivity", "authentication")
internal fun isTakeoutPaymentWindow(activity: String) =
    sensitiveActivity.any { activity.contains(it, ignoreCase = true) }

private val flash = listOf("淘宝闪购", "饿了么", "蜂鸟", "闪购外卖", "闪购配送", "闪购准时达")
private val emptyCart = listOf("购物车是空的","购物车为空","未选购商品","还差起送价","未达到起送价","未达起送价")
private val confirmation = listOf("确认订单","送达时间","餐具份数","订单备注","配送时间","餐具选择","配送地址")
private val immediate = listOf("立即配送","尽快送达","立即送出","立即送达","立即送餐","现在下单立即送达")
private val options = listOf("请选择规格","已选","选择规格","选择口味","必选","加料","辣度","甜度")

private val blocked = listOf("收银台","支付密码","确认付款","指纹支付","刷脸支付","免密支付中","输入验证码",
    "短信验证码","付款码","付款成功","支付成功","支付完成","已付款","已支付","等待支付","待支付","订单已提交",
    "继续支付","待付款","银行卡验证","支付验证","人脸验证","安全验证","选择支付方式","支付倒计时")
private val history = listOf("订单详情","订单号","订单编号","下单时间","退款进度","申请退款","退款成功",
    "售后详情","申请售后","联系骑手","骑手正在","商家正在备餐","订单已完成","订单已送达","订单已取消",
    "等待商家接单","取消订单","配送中","物流详情","已签收","我的订单","全部订单","催单","评价订单")
private val retail = listOf("药房","药店","药品","购药","买药","处方","医疗器械","超市","便利店","日用百货",
    "日用品","商超","买菜","鲜花速递","快递包邮","快递配送","运费险","确认收货","跨店满减","到店团购",
    "堂食点餐","到店用餐","快递免邮","家用电器","美妆护肤","宠物用品","处方笺","成人用品")
private val dish = listOf("餐具","餐盒费","菜品","加辣","辣度","少冰","甜度","主食","小吃","饮品","汉堡",
    "奶茶","咖啡","米饭","盖饭","面食","快餐","简餐","甜品","炒饭","米线","烧烤","麻辣烫","炸鸡","披萨",
    "拉面","拌面","牛肉面","煲仔饭","炒面","饺子","馄饨","馒头","包子","小炒","卤肉饭","寿司","烤串","沙拉")
private val fulfillment = listOf("配送费","起送","送达时间","骑手配送","外卖配送","立即配送","预计送达","尽快送达",
    "到店自取","商家配送","蜂鸟","美团专送","美团快送","打包费","餐盒费")

private fun String.containsOne(tokens: List<String>) = tokens.any(::contains)
private fun ignore(reason: String) = TakeoutScene(TakeoutStage.Ignore, reason)

/** Pure, conservative evidence from a single foreground window. Never carry cart facts across pages. */
internal fun takeoutScene(pkg: String, activity: String, text: String, controls: TakeoutControls): TakeoutScene {
    val platform = takeoutApps[pkg] ?: return ignore("非提醒应用")
    if (text.length !in 4..12000 || controls.editing || text.containsOne(blocked) ||
        isTakeoutPaymentWindow(activity)) return ignore("支付或输入页面")
    if (text.containsOne(history)) return ignore("历史订单或配送")
    if (activity.contains(".retail.") || text.containsOne(retail)) return ignore("非餐饮页面")
    val count = cartCount.find(text)?.groupValues?.get(1)
    val ali = takeoutContainer(pkg, activity)
    val aliShop = ali && "点餐" in text && "月售" in text && "配送费" in text
    val aliConfirm = ali && controls.submit && controls.immediateSelected &&
        "点餐" in text && "打包费" in text && "配送费" in text && "共" in text
    val offer = if (aliShop && count != null && controls.basket) discounted.find(text)?.groupValues?.get(1) else null
    if (platform == TakeoutPlatform.Taobao && !text.containsOne(flash) && text.lineSequence().none { it == "闪购" }
        && offer == null && !aliConfirm) return ignore("普通淘宝购物")
    val footer = if (platform == TakeoutPlatform.Meituan) controls.bottomAmount() else null
    if (!text.containsOne(fulfillment) || (footer == null && !money.containsMatchIn(text)))
        return ignore("缺少配送或价格依据")
    val mtShop = platform == TakeoutPlatform.Meituan && "点菜" in text && "月售" in text && "配送费" in text
    val food = aliShop || mtShop || text.containsOne(dish) ||
        ("口味" in text && ("打包费" in text || "配送费" in text)) ||
        ("点餐" in text && ("打包费" in text || "餐盒费" in text))
    if (!food) return ignore("缺少餐饮依据")
    val mtConfirm = platform == TakeoutPlatform.Meituan && activity.endsWith(".OrderConfirmActivity") &&
        "标准配送" in text && standardSlot.containsMatchIn(text) &&
        ("选择时段" in text || "选择时间" in text) && "餐具" in text && "打包费" in text
    if (controls.selectedLater || future.containsMatchIn(text) || deliveryDate.containsMatchIn(text) ||
        booked.containsMatchIn(text) || ("预约" in text && !text.containsOne(immediate) && !mtConfirm))
        return ignore("预约或送达日不明")
    val units = count ?: quantity.find(text)?.value ?: controls.basketCount
    val total = offer ?: footer ?: amount.find(text)?.value
    val selection = 31 * units.hashCode() + total.hashCode()
    if (controls.submit && (aliConfirm || mtConfirm || text.containsOne(confirmation)) && units != null && total != null)
        return TakeoutScene(TakeoutStage.Checkout, "餐品明细与提交按钮", selection)
    if (!controls.submit && controls.basket && units != null && total != null && !text.containsOne(emptyCart))
        return TakeoutScene(TakeoutStage.Cart, "已选餐品与结算按钮", selection)
    if (!controls.submit && controls.option && text.containsOne(options))
        return TakeoutScene(TakeoutStage.Menu, "正在选择规格", selection)
    return ignore("未见明确点餐动作")
}
