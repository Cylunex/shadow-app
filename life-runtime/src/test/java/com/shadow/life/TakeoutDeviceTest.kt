package com.shadow.life

import org.junit.Assert.*
import org.junit.Test

/** Redacted examples of the shapes exposed by the three Android clients. */
class TakeoutDeviceTest {
    private val mt = "com.sankuai.meituan"
    private val ali = listOf("me.ele", "com.taobao.taobao")
    private val shop = "点餐\n月售12\n含配送费约¥1\n购物车，已选择3件商品\n价格,¥25.00券后约19.00，优惠\n去结算"
    private val confirm = "点餐，确认\n共3件\n打包费，¥2\n配送费，¥1\n立即送出，19点10分\n预约配送，选择时间\n立即支付\n¥21.00"
    private fun container(pkg: String) = if (pkg == "me.ele") "example.EleTMSActivity" else "example.TMSActivity"

    @Test fun animationBackoffDoesNotDelayTheFirstReminderOrNavigation() {
        val pace = TakeoutReadPace()
        val cart = TakeoutScene(TakeoutStage.Cart, "已选餐品与结算按钮")
        pace.observed(cart, 1000)
        assertFalse(pace.skip(1010,false,false))
        pace.observed(cart, 2000, handled = true)
        assertFalse(pace.skip(2010,true,false))
        assertTrue(pace.skip(2010,false,false))
        assertFalse(pace.skip(2010,false,true))
        assertFalse(pace.skip(27000,false,false))
        pace.observed(TakeoutScene(TakeoutStage.Ignore, "历史订单或配送"), 30000)
        assertTrue(pace.skip(31000,false,false))
        pace.clear()
        assertFalse(pace.skip(31000,false,false))
    }

    @Test fun narrowContainerAllowlistIsNotAnOrderSignal() {
        for (pkg in ali) {
            assertTrue(takeoutContainer(pkg, container(pkg)))
            assertFalse(takeoutContainer(pkg, "example.Welcome"))
            assertFalse(takeoutContainer(pkg, "example.cashier.TMSActivity"))
            assertFalse(takeoutScene(pkg, container(pkg), "加入购物车\n立即支付\n共2件\n¥30", TakeoutControls()).actionable)
        }
        assertFalse(takeoutContainer(mt, "example.TMSActivity"))
        assertFalse(takeoutContainer("example.app", "example.EleTMSActivity"))
    }

    @Test fun storeNeedsNonemptyCartAndMatchingPrice() {
        for (pkg in ali) {
            fun stage(text: String, enabled: Boolean = true) = takeoutScene(pkg, container(pkg), text,
                TakeoutControls().apply { visit("去结算", enabled, false) }).stage
            assertEquals(TakeoutStage.Cart, stage(shop))
            assertEquals(TakeoutStage.Ignore, stage(shop, false))
            for (line in listOf("超市","购物车是空的","药房","配送中","订单详情","我的订单","预约配送，今天20:30"))
                assertEquals(line, TakeoutStage.Ignore, stage("$shop\n$line"))
            assertEquals(TakeoutStage.Ignore, stage(shop.replace("3件", "0件")))
            assertEquals(TakeoutStage.Ignore, stage(shop.replace("19.00", "0.00")))
            assertEquals(TakeoutStage.Ignore, stage(shop.replace("点餐", "百货")))
        }
    }

    @Test fun unselectedReservationIsNotAReservationOrACompletedOrder() {
        for (pkg in ali) {
            fun stage(now: Boolean, later: Boolean) = takeoutScene(pkg, container(pkg), confirm,
                TakeoutControls().apply {
                    visit("立即支付\n¥21.00", true, false)
                    visit("立即送出，19点10分", true, now)
                    visit("预约配送，选择时间", true, later)
                }).stage
            assertEquals(TakeoutStage.Checkout, stage(true, false))
            assertEquals(TakeoutStage.Ignore, stage(true, true))
            assertEquals(TakeoutStage.Ignore, stage(false, false))
            val boxes = ("淘宝闪购\n价格明细\n实付¥21\n" + confirm).lines().map { OrderTextBox(0,0,100,40,it) }
            assertFalse(isNativeOrderPage(pkg, boxes))
        }
    }

    private fun TakeoutControls.at(text: String, x: Int, y: Int, width: Int, h: Int) {
        visit(text, true, false, OrderTextBox(x,y,width,h,text))
    }

    @Test fun onlyPriceInTheEnabledCheckoutBarCounts() {
        val page = "点菜\n月售 100\n免配送费\n购物车，已添加4件商品，展开\n¥\n29\n.30\n去结算"
        fun stage(y: Int, enabled: Boolean, duplicated: Boolean = false): TakeoutStage {
            val c = TakeoutControls().apply {
                visit("去结算", enabled, false, OrderTextBox(803,2158,244,105,"去结算"))
                at("¥",293,y+19,22,44)
                at("29",316,y,68,63)
                at(".30",385,y+2,60,58)
                if (duplicated) at("¥12.10", 495, y, 106, 58)
                at("¥2",190,2226,32,35)
            }
            return takeoutScene(mt,"shop.WMRestaurantActivity",page,c).stage
        }
        assertEquals(TakeoutStage.Cart, stage(2154,true))
        assertEquals(TakeoutStage.Ignore, stage(2154,false))
        assertEquals(TakeoutStage.Ignore, stage(1780,true))
        assertEquals(TakeoutStage.Ignore, stage(2154,true,true))
    }

    @Test fun standardDeliveryHasAPlaceholderAndAnActualTimeRange() {
        val page = "标准配送\n18:30-18:55\n预约配送\n选择时段\n餐具\n共4件\n配送费¥2\n打包费\n立即支付"
        val c = TakeoutControls().apply {
            at("立即支付",810,2188,160,57)
            at("¥18.99",103,2160,152,75)
        }
        fun stage(text:String) = takeoutScene(mt,"shop.OrderConfirmActivity",text,c).stage
        assertEquals(TakeoutStage.Checkout, stage(page))
        assertEquals(TakeoutStage.Ignore, stage(page.replace("选择时段", "今晚19:30")))
        assertEquals(TakeoutStage.Ignore, stage("$page\n明日"))
        assertEquals(TakeoutStage.Ignore, stage("$page\n输入验证码"))
    }

    @Test fun extraCapacityOnlyForCompleteTakeoutTrees() {
        class Node(val items: List<Node> = emptyList(), override val secret: Boolean = false): CaptureTextNode {
            override val visible = true
            override val editable = false
            override val text = "菜品"
            override val description: String? = null
            override val childCount get() = items.size
            override fun child(index: Int) = items[index]
        }
        val branch = Node(List(80) { Node() })
        val branches = List(10) { branch }
        assertNull(readCompleteCaptureText(Node(branches),false))
        assertEquals("菜品",readCompleteCaptureText(Node(branches),false,TakeoutControls()))
        assertNull(readCompleteCaptureText(Node(branches + Node(secret=true)),false,TakeoutControls()))
        assertNull(readCompleteCaptureText(Node(branches + branches),false,TakeoutControls()))
        assertNull(readCompleteCaptureText(Node(List(101) { Node() }),false,TakeoutControls()))
    }

    @Test fun onlyRecognizedMultilineFieldsOfOneOrderAreSplit() {
        fun leaf(value: String) = orderLeaf(OrderTextBox(40,300,960,160,value))
        val item = leaf("合成餐品,\n× 2,\n实付¥25.5")
        assertEquals(listOf("合成餐品","实付¥25.5","×2"),item.map{it.text})
        assertTrue(item.all {it.x>=40 && it.x+it.width<=1000 && it.y>=300 && it.bottom<=460})
        assertTrue(leaf("商品甲\n商品乙\n¥39").isEmpty())
        assertTrue(leaf("合成餐品,\n× 0,\n¥0").isEmpty())
        assertEquals("123456789012",leaf("123456789012\n复制").single().text)
        assertEquals("总优惠¥8实付¥17",leaf("总优惠¥8\n实付¥17").single().text)
        assertEquals("配送费实付¥1.5原价¥3",leaf("配送费\n实付\n¥\n1.5\n原价¥3").single().text)
        val fee = OrderTextBox(40,690,160,60,"打包费")
        assertTrue(hasPricedTakeoutItem(item + fee))
        assertFalse(hasPricedTakeoutItem(leaf("不需要餐具,\n× 1,\n¥0") + fee))
    }

    @Test fun completedOrdersAndCheckoutCannotBeConfused() {
        fun boxes(vararg lines: String) = lines.mapIndexed { i, line -> OrderTextBox(20,60*i,180,44,line) }
        val paid = boxes("订单已送达","打包费","配送费实付¥1","价格明细,收起","总优惠¥5实付¥21","订单号","123456789012","下单时间")
        for (pkg in ali) {
            assertTrue(isNativeOrderPage(pkg,paid))
            assertFalse(isNativeOrderPage(pkg,paid + boxes("确认订单","立即支付")))
        }
        assertTrue(takeoutEnded(paid,"eleme"))
        assertFalse(takeoutEnded(paid + boxes("价格明细,展开"),"eleme"))
        assertFalse(isNativeOrderPage("com.taobao.taobao", paid + boxes("快递配送")))
        val receipt = boxes("美团外卖","订单已完成","订单信息","支付方式","商品费用","¥18")
        assertTrue(isNativeOrderPage(mt, receipt))
        assertFalse(isNativeOrderPage(mt, receipt + boxes("全部订单")))
        assertFalse(isNativeOrderPage(mt, receipt + boxes("去结算")))
    }
}
