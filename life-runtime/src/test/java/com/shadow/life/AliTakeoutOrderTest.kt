package com.shadow.life

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Synthetic equivalents of the order-detail leaves shared by Eleme and Taobao Flash. */
class AliTakeoutOrderTest {
    private val packages = listOf("me.ele", "me.ele.mall", "com.taobao.taobao")
    private val early = "尊敬的测试会员，已提前12分钟送达"
    private val delivered = "订单已送到指定位置"
    private val discount = "折\n合成餐品,\n大份\n× 2,\n实付\n¥\n12.50\n,原价¥29.90"
    private fun box(text: String, y: Int = 400) = OrderTextBox(46, y, 988, 190, text)
    private fun item(y: Int, name: String = "合成餐品", paid: String = "1.25") =
        orderLeaf(box("$name，\n× 1，\n实付\n￥\n$paid\n，原价￥2.00", y))
    private fun labels(vararg parts: String) =
        parts.mapIndexed { i, v -> OrderTextBox(46, i * 50, 400, 42, v) }
    private val header = labels(delivered, "联系商家", "打赏骑士")
    private val fees = labels("打包费", "配送费实付¥0", "价格明细,收起", "总优惠¥4实付¥8")
    private val twoItems = item(400) + item(589)

    @Test fun oneLeafKeepsVariantQuantityAndActualPriceWithinItsOwnBounds() {
        for (value in listOf(discount, discount.replace("\n", "\r\n"))) {
            val parts = orderLeaf(box(value))
            assertEquals(listOf("合成餐品（大份）", "实付¥12.50", "×2"), parts.map { it.text })
            assertTrue(parts.all { it.x >= 46 && it.x + it.width <= 1034 && it.y >= 400 && it.bottom <= 590 })
        }
        assertEquals(listOf("合成餐品", "实付￥1.25", "×1"), item(400).map { it.text })
        assertEquals("实付¥12.50", orderLeaf(box(discount.substringBefore("\n,原价")))[1].text)
    }

    @Test fun noPriceGuessingOrCombiningRowsAndFeeLabels() {
        val rejected = listOf(
            discount.replace("合成餐品", "餐盒费"), discount.replace("大份", "配送费"),
            discount.replace("合成餐品", "  "), discount.replace("实付", "原价"),
            discount.replace("12.50", ""), discount.replace("12.50", "12.501"),
            discount.replace("× 2", "× 0"), discount.replace("× 2", "× 1000"),
            discount.replace("× 2", "×\n2"), discount.replace("大份", "× 2"),
            "$discount\n立即支付", "$discount\n$discount", "商品,\n× 1,\n原价¥28"
        )
        for (value in rejected) assertTrue(value, orderLeaf(box(value)).isEmpty())
    }

    @Test fun earlyAndDesignatedDeliveryCanUseAFeeSummaryOrStrongLongOrderEvidence() {
        for (pkg in packages) {
            for (title in listOf(early, "已提前3分钟送达", delivered, "订单已送达")) {
                assertTrue(isNativeOrderPage(pkg, labels(title) + fees))
                assertTrue(isNativeOrderPage(pkg, labels(title,"打赏骑手","联系商家") + twoItems))
            }
            assertTrue(isNativeOrderPage(pkg, header + twoItems))
            assertTrue(isNativeOrderPage(pkg, header + twoItems + labels("价格明细,收起")))
            assertFalse(isNativeOrderPage(pkg, header + twoItems + labels("订单已送达")))
        }
        assertFalse(isNativeOrderPage("other.app", header + twoItems))
        assertFalse(isNativeOrderPage("com.taobao.taobao", labels("预计提前5分钟送达") + fees))
    }

    @Test fun longOrderRequiresTwoSeparatePaidItemsAndDeliveryControls() {
        val one = item(400)
        val extras = listOf(
            one, item(401), item(589,"不需要餐具","0.00"),
            labels("×1","实付¥3.00","总优惠¥5实付¥13"), labels("¥11", "×2")
        )
        for (pkg in packages) {
            for (extra in extras) assertFalse("$pkg $extra", isNativeOrderPage(pkg, header + one + extra))
            for (missing in header) assertFalse(isNativeOrderPage(pkg, (header - missing) + twoItems))
            assertFalse(isNativeOrderPage(pkg, labels(early) + item(400,"联系商家") + item(589,"打赏骑手")))
        }
    }

    @Test fun explicitExclusionsWinEvenWithBrandAndPlausibleDeliveryRows() {
        for (pkg in packages) {
            val long = header + twoItems + labels("淘宝闪购")
            for (bad in listOf("全部 订单","搜索订单","订单列表","我的订单","去结算","立即支付¥21",
                "确认订单","提交订单","快递配送","确认收货")) {
                assertFalse(bad, isNativeOrderPage(pkg, long + labels(bad)))
                assertFalse(bad, isNativeOrderPage(pkg, long + fees + labels(bad)))
            }
        }
    }

    @Test fun utensilAndFeeDoNotCompleteAnOrderAndItemPriceIsNotAnOrderTotal() {
        val fee = box("打包费", 900)
        val footer = labels("订单号","123456789012","下单时间").map { it.copy(y = it.y + 1200) }
        val utensil = orderLeaf(box("不需要餐具,\n× 1,\n¥0"))
        assertFalse(hasPricedTakeoutItem(utensil + fee + box("实付¥12", 850)))
        assertFalse(hasPricedTakeoutItem(item(400, paid = "0.00") + fee))
        assertFalse(hasPricedTakeoutItem(twoItems))
        assertTrue(hasPricedTakeoutItem(twoItems + fee))
        assertFalse(takeoutEnded(twoItems + footer + fee, "eleme"))
        assertFalse(takeoutEnded(twoItems + footer + fees.dropLast(1), "eleme"))
        assertFalse(takeoutEnded(twoItems + footer + fees + labels("订单信息，展开"), "eleme"))
        assertFalse(takeoutEnded(twoItems + footer + fees.dropLast(1) + box("实付¥10",1500), "eleme"))
        assertTrue(takeoutEnded(twoItems + footer + fees, "eleme"))
    }

    @Test fun tallerTotalOnTheRightCanStartAboveItsSummaryLabel() {
        val summary = OrderTextBox(46,689,180,42,"价格明细,收起")
        val paid = OrderTextBox(646,659,388,97,"总优惠¥2实付¥10")
        val order = labels("订单号","123456789012","下单时间").map { it.copy(y = it.y + 1000) }
        val body = order + summary + OrderTextBox(46,216,988,151,"配送费实付¥1原价¥3")
        assertTrue(takeoutEnded(body + paid, "eleme"))
        assertFalse(takeoutEnded(body + paid.copy(y = 520), "eleme"))
        assertFalse(takeoutEnded(body + paid.copy(text = "配送费实付¥1"), "eleme"))
        assertFalse(takeoutEnded(body + paid.copy(y = 1150), "eleme"))
    }

    @Test fun repeatedPaidPricesCannotAlignUnrelatedProducts() {
        val first = item(800,"米饭") + item(989,"面条","2.00")
        val other = item(400,"豆浆") + item(589,"油条","2.00")
        assertNull(takeoutScrollOffset(first, other, 1400))
        val oneName = item(400,"米饭") + item(589,"油条","2.00")
        assertNull(takeoutScrollOffset(first, oneName, 1400))
        val moved = item(400,"米饭") + item(589,"面条","2.00")
        assertEquals(400,takeoutScrollOffset(first, moved, 1400))
    }

    @Test fun adjacentBoundsAndScrollJitterKeepTwelveCompleteRowsIncludingDuplicates() {
        val rows = (0 until 12).map { i ->
            item(730 + i * 189, if (i == 4 || i == 5) "重复商品" else "合成餐品$i")
        }
        val first = rows.take(8).flatten()
        val second = rows.drop(3).flatten().map { it.copy(y = it.y - 1200) }
        assertEquals(1200, takeoutScrollOffset(first, second, 2340))
        // Item 5 is centered on the cut at y=1770. Adjacent full bounds overlap by 1 px.
        for (jitter in listOf(-1,0,1)) {
            val next = second.map { it.copy(y = it.y + jitter) }
            val merged = mergeTakeoutBoxes(first, next, 1200, 0, 2340)
            assertEquals(rows.flatten().map { it.text }, merged.map { it.text })
            val byRow = merged.chunked(3)
            assertTrue(byRow.all { it[0].y == it[1].y && it[1].bottom == it[2].y })
            assertTrue(byRow.zipWithNext().all { (a,b) -> a[2].bottom <= b[1].y })
            val data = takeoutEnvelope("eleme",1080,3540,merged,false)
            val blocks = JSONObject(data.substringAfter('\n')).getJSONArray("blocks")
            assertEquals(36, blocks.length())
            assertTrue((0 until 36).all { blocks.getJSONArray(it).length() == 5 })
        }
    }
}
