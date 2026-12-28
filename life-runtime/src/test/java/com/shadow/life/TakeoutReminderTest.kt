package com.shadow.life

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime

class TakeoutReminderTest {
    private val mt = "com.sankuai.meituan"
    private val ele = "me.ele"
    private val tb = "com.taobao.taobao"
    private val menu = "淘宝闪购\n甜度\n选择规格\n奶茶 ￥20.5\n配送费￥2\n加入购物车"
    private val cart = "蜂鸟配送\n鸡肉盖饭\n配送费￥2\n已选2份\n小计 ¥35\n去结算"
    private val confirm = "闪购\n确认订单\n餐具份数\n立即配送\n汉堡套餐 ×1\n合计\n￥23.9\n立即支付"
    private val active = defaultTakeoutRule().copy(enabled = true)
    private fun classify(pkg: String, text: String, enabled: Boolean = true, activity: String = ""): TakeoutStage {
        val controls = TakeoutControls()
        text.lines().forEach { controls.visit(it, enabled, false) }
        return takeoutScene(pkg, activity, text, controls).stage
    }

    @Test fun supportedHostsNeedFoodFulfillmentAndARealAction() {
        assertEquals(5, takeoutApps.size)
        for (pkg in takeoutApps.keys) {
            assertEquals(pkg, TakeoutStage.Menu, classify(pkg, menu))
            assertEquals(pkg, TakeoutStage.Cart, classify(pkg, cart))
            assertEquals(pkg, TakeoutStage.Checkout, classify(pkg, confirm))
            assertEquals(pkg, TakeoutStage.Cart, classify(pkg, cart.replace("去结算","去结算（2）")))
            assertEquals(pkg, TakeoutStage.Ignore, classify(pkg, menu, false))
            assertEquals(pkg, TakeoutStage.Ignore, classify(pkg, cart, false))
            assertEquals(pkg, TakeoutStage.Ignore, classify(pkg, confirm, false))
            assertEquals(pkg, TakeoutStage.Ignore, classify(pkg, cart.replace("去结算", "领券去结算更省钱")))
        }
        assertEquals(TakeoutStage.Ignore, classify("com.jingdong.app.mall", confirm))
        assertEquals(TakeoutStage.Ignore, classify("example.app", confirm))
        assertEquals(TakeoutStage.Ignore, classify(tb, confirm.removePrefix("闪购")))
        assertEquals(TakeoutStage.Checkout, classify(ele, confirm.removePrefix("闪购")))
    }

    @Test fun strongExclusionsAlwaysBeatCheckoutAndOffers() {
        for (pkg in listOf(mt, ele, tb)) {
            for (excluded in listOf("订单详情","订单号","我的订单","已支付","联系骑手","退款进度","订单已送达","配送中",
                "售后详情","下单时间","支付密码","确认付款","输入验证码","收银台","付款成功","等待支付","付款码",
                "买药","药品","超市","日用品","便利店","处方药","快递配送","运费险","到店团购",
                "预约明天","预计明日送达","后天","预约时间 12月29日")) {
                assertEquals("$pkg $excluded", TakeoutStage.Ignore, classify(pkg, "$confirm\n$excluded"))
            }
            assertEquals(TakeoutStage.Ignore, classify(pkg, cart, activity = "com.shop.retail.Cart"))
            assertEquals(TakeoutStage.Ignore, classify(pkg, cart + "\n购物车为空"))
            assertEquals(TakeoutStage.Ignore, classify(pkg, "淘宝闪购\n双人套餐\n配送费¥1\n共1份\n去结算"))
            assertEquals(TakeoutStage.Ignore, classify(pkg, "美团外卖\n鸡肉盖饭\n配送费¥2\n选规格\n去结算"))
            assertEquals(TakeoutStage.Ignore, classify(pkg, "首页\n领红包\n猜你喜欢\n天天神券\n选规格\n促销套餐"))
            assertEquals(TakeoutStage.Ignore, classify(pkg, "外卖\n奶茶\n去结算\n味道很好\n共1份\n¥15"))
            assertEquals(TakeoutStage.Ignore, classify(pkg, cart + "\n预约"))
            assertEquals(TakeoutStage.Checkout, classify(pkg, confirm + "\n可预约"))
            assertEquals(TakeoutStage.Cart, classify(pkg, cart + "\n再来一单"))
        }
    }

    @Test fun onlyActualChangesToTheBasketExtendTheRound() {
        val buttons = TakeoutControls().apply { basket = true }
        fun scene(text: String) = takeoutScene(mt, "", text, buttons)
        assertEquals(scene(cart + " 还剩2分钟"), scene(cart + " 还剩1分钟"))
        assertNotEquals(scene(cart), scene(cart.replace("已选2份","已选3份")))
        assertNotEquals(scene(cart), scene(cart.replace("35","36")))
        assertEquals(TakeoutStage.Ignore, classify(tb, cart.replace("蜂鸟", "外卖")))
        assertEquals(TakeoutStage.Ignore, classify(tb, cart.replace("蜂鸟", "限时闪购价")))
        assertEquals(TakeoutStage.Ignore, classify(mt, cart.replace("小计 ¥35", "")))
        assertEquals(TakeoutStage.Ignore, classify(mt, cart.replace("已选2份", "")))
        assertEquals(TakeoutStage.Ignore, classify(mt, cart.replace("小计 ¥35", "小计 ¥0.00")))
        assertEquals(TakeoutStage.Cart, classify(mt, cart.replace("已选2份", "").replace("去结算","去结算(2)")))
        assertEquals(TakeoutStage.Checkout, classify(ele, confirm.replace("立即支付","立即支付 ￥23.9")))
        assertEquals(TakeoutStage.Ignore, classify(ele, confirm, activity = "example.CashierActivity"))
    }

    @Test fun selectedFutureOptionAndActiveInputsAreLocalToTheScreenWalk() {
        val c = TakeoutControls().apply { visit("立即支付", true, false); visit("明日", false, true) }
        assertFalse(takeoutScene(ele, "", confirm, c).actionable)
        val typing = TakeoutControls().apply { submit = true; editing = true }
        assertFalse(takeoutScene(ele, "", confirm, typing).actionable)
        assertFalse(takeoutScene(ele, "", confirm, TakeoutControls()).actionable)
    }

    @Test fun captureIsIdenticalAndDoesNotLeakControlsFromHiddenDisabledOrIncompleteNodes() {
        class Node(override val text: String, override val actionable: Boolean = false,
                   override val enabled: Boolean = true, override val visible: Boolean = true,
                   override val secret: Boolean = false, override val editable: Boolean = false,
                   override val focused: Boolean = false, val children: List<Node?> = emptyList()) : CaptureTextNode {
            override val description: String? = null
            override val childCount = children.size
            override fun child(index: Int) = children[index]
        }
        val root = Node("餐具", children = listOf(Node("去结算", true, false), Node("提交订单", true, visible = false),
            Node("提交订单"), Node("加入购物车", true), Node("备注", editable = true, focused = true)))
        val c = TakeoutControls()
        assertEquals(readCompleteCaptureText(root, false), readCompleteCaptureText(root, false, c))
        assertTrue(c.option && c.editing)
        assertFalse(c.basket || c.submit)
        assertNull(readCompleteCaptureText(root, true, TakeoutControls()))
        assertNull(readCompleteCaptureText(Node(cart, children = listOf(null)), false, TakeoutControls()))
        assertNull(readCompleteCaptureText(Node(cart, children = listOf(Node("密码", secret = true))), false, TakeoutControls()))
    }

    @Test fun workNightUsesAnchorDayAndCalendarOverrides() {
        fun at(value: String, rule: TakeoutRule = active) = rule.applies(mt, LocalDateTime.parse(value))
        assertFalse(at("2026-12-28T19:59"))
        assertTrue(at("2026-12-28T20:00"))
        assertTrue(at("2026-12-26T01:59")) // Friday evening
        assertFalse(at("2026-12-26T02:00"))
        assertFalse(at("2026-12-26T22:00"))
        assertFalse(at("2026-12-28T01:00"))
        assertFalse(at("2027-01-01T22:00"))
        assertTrue(at("2027-01-01T01:00"))
        assertTrue(at("2026-09-20T21:00"))
        assertTrue(at("2027-01-31T21:00"))
        assertFalse(at("2027-01-31T21:00", active.copy(chinaHolidays = false)))
        assertFalse(at("2027-02-01T01:00", active.copy(restDates = listOf("2027-01-31"))))
        assertTrue(at("2027-01-01T21:00", active.copy(workDates = listOf("2027-01-01"))))
        assertFalse(at("2026-12-28T20:00", defaultTakeoutRule()))
        assertFalse(at("2026-12-28T20:00", active.copy(platforms = listOf(TakeoutPlatform.Eleme))))
        assertTrue(at("2026-12-29T05:59", active.copy(endMinute = 360)))
        assertFalse(at("2026-12-29T06:00", active.copy(endMinute = 360)))
        assertFalse(at("2026-12-29T00:00", active.copy(endMinute = 0)))
        assertTrue(active.isWorkNight(LocalDate.parse("2028-05-08")))
    }

    @Test fun weekdayEveningEndsOnTheSameDayWithoutReopeningAfterMidnight() {
        val rule = active.copy(startMinute = 1110, endMinute = 1290)
        for (pkg in takeoutApps.keys) {
            fun at(date: String) = rule.applies(pkg, LocalDateTime.parse(date))
            assertFalse(at("2026-12-28T18:29:59"))
            assertTrue(at("2026-12-28T18:30"))
            assertTrue(at("2026-12-28T21:29:59"))
            assertFalse(at("2026-12-28T21:30"))
            assertFalse(at("2026-12-28T23:59"))
            assertFalse(at("2026-12-29T00:01"))
            assertFalse(at("2026-12-26T19:00"))
            assertFalse(at("2027-01-01T19:00"))
            assertTrue(at("2027-01-31T19:00"))
        }
        assertFalse(rule.copy(endMinute = 1110).applies(mt, LocalDateTime.parse("2026-12-28T19:00")))
    }

    @Test fun oneDecisionAcrossVendorsAndTwoRoundsAtMost() {
        val start = 42L
        val first = TakeoutRounds("2026-12-28").shown(start)
        assertTrue(first.suppressed(start + 9_000))
        val more = first.continued(start + 8 * 60_000)
        assertTrue(more.suppressed(start + ROUND_MS))
        assertFalse(more.suppressed(more.lastAction + ROUND_MS))
        assertTrue(more.shown(more.lastAction + ROUND_MS).suppressed(start + 12 * ROUND_MS))
        assertTrue(first.copy(paused = true).suppressed(start + 20 * ROUND_MS))
        assertTrue(first.suppressed(start - 1))
        assertEquals(first, first.continued(start + ROUND_MS))
        assertEquals(8000L, MENU_DWELL_MS)
    }

    @Test fun onlyFreshEvidenceForThisNightAndZoneChangesTheWarning() {
        val json = """{"revision":2,"date":"2026-12-28","time_zone":"Asia/Shanghai","as_of":"2026-12-28T13:02:00.000Z",
            "dinner_recorded":true,"rule":{"enabled":true,"platforms":["meituan","eleme","taobao"],"start_minute":1200,
            "end_minute":120,"weekdays":[1,2,3,4,5],"china_holidays":true,"work_dates":[],"rest_dates":[]}}"""
        val context = decodeTakeoutContext(json)
        assertEquals(active, context.rule)
        val now = Instant.parse(context.asOf).toEpochMilli()
        fun known(c: TakeoutContextDto, offset: Long = 0) = c.hasFreshDinner(context.date, context.timeZone, now + offset)
        assertTrue(known(context))
        assertFalse(known(context, 180_001))
        assertFalse(known(context, -31_000))
        assertFalse(known(context.copy(timeZone = "UTC")))
        assertFalse(known(context.copy(date = "2026-12-29")))
        assertFalse(known(context.copy(dinnerRecorded = null)))
        assertFalse(known(context.copy(dinnerRecorded = false)))
        assertTrue("夜宵" in takeoutAdvice(TakeoutStage.Checkout, true, 1200).first)
        assertFalse("已有晚餐" in takeoutAdvice(TakeoutStage.Checkout, false, 1200).second)
    }
}
