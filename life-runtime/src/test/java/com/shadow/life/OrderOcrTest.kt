package com.shadow.life

import org.junit.Assert.*
import org.junit.Test

class OrderOcrTest {
    private val free = orderLeaf(OrderTextBox(46, 890, 988, 190, "不需要餐具,\n× 1,\n¥0"))
    private val packing = OrderTextBox(46, 1336, 108, 37, "打包费")
    private val packPrice = OrderTextBox(972, 1324, 62, 63, "¥1")
    private val delivery = OrderTextBox(46, 1410, 988, 150, "配送费实付¥0.5原价¥6.5")
    private val total = OrderTextBox(633, 1674, 401, 98, "总优惠¥7实付¥13.80")
    private val native = listOf(OrderTextBox(140, 800, 400, 40, "合成小店")) +
        free + listOf(packPrice, packing, delivery, total, OrderTextBox(46, 1704, 211, 42, "价格明细,收起"))
    private fun gap(boxes: List<OrderTextBox>) = orderOcrGap(boxes, 1080, 2340)
    private val region = requireNotNull(gap(native))
    private val title = OrderOcrLine(27, 5, 373, 42, "合成菜品（大份）", .99f)
    private val price = OrderOcrLine(642, 9, 211, 48, "实付 ¥12.30", .97f)
    private val units = OrderOcrLine(22, 164, 62, 40, "× 2", .94f)
    private val options = OrderOcrLine(27, 65, 520, 36, "大份/加菜/", .98f)
    private val lines = listOf(title, price, units, OrderOcrLine(751, 71, 105, 38, "¥19.30", .99f))
    private fun parse(input: List<OrderOcrLine>) = readOrderSupplement(region, input)

    @Test fun boundedGapRequiresFreeRowUnobstructedSpaceAndUnambiguousFees() {
        assertEquals(1078, region.top)
        assertEquals(packing.y, region.top + region.height)
        assertTrue(region.left > 160 && region.left + region.width <= 1080)
        for (needed in listOf(free[1], free[2], packing, packPrice, delivery, total)) assertNull(gap(native - needed))
        assertNull(gap(native + total))
        assertNull(gap(native + packing.copy(text = "遮挡", y = 1190)))
        assertNull(gap(native + orderLeaf(OrderTextBox(46, 1080, 988, 256, "合成菜品,\n× 2,\n实付¥12.30"))))
        assertNull(gap(native.map { if (it == total) it.copy(text = "实付¥1.50") else it }))
        assertNull(orderOcrGap(native, 1080, 1400))
        assertNull(gap(native.map { if (it == free[2]) it.copy(height = 240) else it }))
    }

    @Test fun sameContainerDoesNotAuthorizeChangedShopOrViewport() {
        assertTrue(sameOrderAnchors(native, native.reversed(), region))
        assertFalse(sameOrderAnchors(native, native.map { it.copy(y = it.y + 80) }, region))
        assertFalse(sameOrderAnchors(native, native.map { if (it == native[0]) it.copy(text = "另一家店") else it }, region))
    }

    @Test fun onePaidLineWithVariantIsAddedOnceWithoutChangingNativeAlignment() {
        val result = requireNotNull(parse(lines + options + options.copy(y = 112, text = "少盐")))
        assertEquals("合成菜品（大份）（大份/加菜/少盐）", result.name)
        val merged = result.merge(native)
        assertTrue(merged.single { it.text == result.price }.y > free.last().bottom)
        assertEquals(listOf(result.name, "实付¥12.30", "×2"), merged.drop(native.size).map { it.text })
        assertTrue(hasPricedTakeoutItem(merged))
        assertFalse(hasPricedTakeoutItem(native))
        assertFalse(takeoutEnded(merged, "eleme"))
        assertSame(merged, result.merge(merged))
        val later = native + orderLeaf(OrderTextBox(46, 1080, 988, 256, "原生菜名,\n× 2,\n实付¥12.30"))
        assertSame(later, result.merge(later))
        val shifted = native.filter { it.y > 1000 }.map { it.copy(y = it.y - 760) }
        val afterSwipe = mergeTakeoutBoxes(native, shifted, 760, 0, 2340)
        assertEquals(1, result.merge(afterSwipe).count { it.text == result.name })
    }

    @Test fun clippedOptionsNeverEnterTheReceipt() {
        for (bad in listOf(options.copy(text = "大份/加..."), options.copy(text = "大份…"), options.copy(score = .41f))) {
            val result = requireNotNull(parse(lines + bad))
            assertEquals(title.text, result.name)
            assertTrue(result.omittedOptions)
        }
    }

    @Test fun recommendationAboveTheMerchantCannotPriceFreeUtensils() {
        val ad = OrderTextBox(810, 650, 104, 43, "¥89.50")
        val boxes = requireNotNull(parse(lines)).merge(native + ad)
        val text = takeoutEnvelope("eleme", 1080, 2340, boxes, false)
        assertFalse(text.contains(ad.text))
        assertTrue(text.contains("¥0") && text.contains("实付¥12.30") && text.contains("¥1"))
        assertTrue(takeoutEnvelope("meituan", 1080, 2340, boxes, false).contains(ad.text))
        val ungrouped = boxes + ad.copy(text = "×1", y = 710)
        assertTrue(takeoutEnvelope("eleme", 1080, 2340, ungrouped, false).contains(ad.text))
    }

    @Test fun requiresPaidLabelQuantityAlignmentConfidenceAndExactReconciliation() {
        for (bad in listOf("¥12.30","实付¥0","实付¥12.3O","实付¥12.31","实付¥-12.30","实付12.30","实付¥12,30","实付¥12.300")) {
            assertNull(bad, parse(lines - price + price.copy(text = bad)))
        }
        for (necessary in listOf(title, price, units)) {
            assertNull(parse(lines - necessary))
            assertNull(parse(lines + necessary))
            assertNull(parse(lines - necessary + necessary.copy(score = .5f)))
        }
        assertNull(parse(lines - title + title.copy(text = "打包费")))
        assertNull(parse(lines - title + title.copy(text = "合成菜品…")))
        assertNull(parse(lines - title + title.copy(y = 65)))
        assertNull(parse(lines - price + price.copy(x = 16)))
        assertNull(parse(lines - units + units.copy(text = "×0")))
        assertNull(parse(lines - units + units.copy(text = "2")))
        assertNull(parse(lines - units + units.copy(x = 672)))
    }

    @Test fun tightRetryCannotChangeNumbersPositionsOrSigns() {
        val letter = price.copy(text = "实付v12.30")
        val tight = price.copy(x = 650, width = 195, text = "实付￥12.30")
        assertTrue(retryCurrency(letter.text))
        assertFalse(retryCurrency("x2"))
        assertFalse(retryCurrency("实付v12.3O"))
        assertFalse(retryCurrency(price.text))
        assertEquals(tight.text, verifiedCurrency(letter, tight).text)
        for (bad in listOf("实付¥12.3", "实付¥1230", "实付¥12.31", "实付-¥12.30", "实付x12.30")) {
            assertSame(letter, verifiedCurrency(letter, tight.copy(text = bad)))
        }
        assertSame(letter, verifiedCurrency(letter, tight.copy(y = 15)))
        assertSame(letter, verifiedCurrency(letter, tight.copy(score = .6f)))
    }

    @Test fun uncertainQuantityNeedsAnIndependentMatchingReadAtTheSameLocation() {
        val first = units.copy(score = .86f)
        val tight = units.copy(x = units.x + 3, width = units.width - 6, text = "x2")
        assertTrue(retryQuantity(first))
        assertFalse(retryQuantity(units))
        assertNotNull(parse(lines - units + verifiedQuantity(first, tight)))
        for (bad in listOf(tight.copy(text = "×1"), tight.copy(x = 770), tight.copy(score = .70f), tight.copy(text = "2"))) {
            assertNull(parse(lines - units + verifiedQuantity(first, bad)))
        }
    }
}
