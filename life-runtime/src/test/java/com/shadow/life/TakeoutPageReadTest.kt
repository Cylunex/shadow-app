package com.shadow.life

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TakeoutPageReadTest {
    private fun row(name: String, y: Int, price: String = "实付¥8") =
        orderLeaf(OrderTextBox(46, y, 988, 190, "$name,\n× 1,\n$price"))
    private val first = row("测试餐品甲", 800) + row("测试餐品乙", 1040) + row("测试餐品丙", 1280)
    private val second = first.map { it.copy(y = it.y - 600) } + row("测试餐品丁", 920)
    private val other = row("不同商品", 800) + row("不同菜品", 1040)
    private val fee = OrderTextBox(46, 1550, 150, 40, "打包费")

    @Test fun longOrderWaitsForFeesBeforeDecidingAndDoesNotFinishOnItemPrices() {
        assertEquals(AliItemStatus.AwaitingFees, aliItemStatus(first))
        assertFalse(hasPricedTakeoutItem(first))
        assertFalse(takeoutEnded(first, "eleme"))
        val merged = mergeTakeoutBoxes(first, second, 600, 0, 2340)
        assertEquals(AliItemStatus.AwaitingFees, aliItemStatus(merged))
        for (label in listOf("打包费", "包装费", "餐盒费", "配送费实付¥0.5", "价格明细,收起")) {
            assertEquals(AliItemStatus.Present, aliItemStatus(merged + fee.copy(text = label)))
        }
        val free = row("不需要餐具", 850, "¥0")
        assertEquals(AliItemStatus.AwaitingFees, aliItemStatus(free))
        assertEquals(AliItemStatus.Missing, aliItemStatus(free + fee + fee.copy(text = "实付¥20", y = 1700)))
        assertEquals(AliItemStatus.Present, aliItemStatus(free + fee + row("交易商品", 1100)))
        assertEquals(AliItemStatus.AwaitingFees, aliItemStatus(row("打包费", 800)))
    }

    @Test fun alignedViewportIsReadExactlyOnce() = runBlocking {
        var reads = 0
        val result = readTakeoutPage(first, 2340, true, { reads++; second }) { error("unexpected wait") }
        assertEquals(TakeoutPageRead.Aligned(second, 600), result)
        assertEquals(1, reads)
    }

    @Test fun missingStaleAndUnalignedSnapshotsGetOneStationaryRecheck() = runBlocking {
        for (bad in listOf(null, emptyList(), first, other)) {
            var reads = 0
            var waits = 0
            val result = readTakeoutPage(first, 2340, true, { if (++reads == 1) bad else second }) { waits++; true }
            assertEquals(2, reads)
            assertEquals(1, waits)
            assertEquals(TakeoutPageRead.Aligned(second, 600), result)
        }
    }

    @Test fun unresolvedViewportNeverGetsAppendedAndManualReadIsBounded() = runBlocking {
        for ((frame, expected) in listOf(
            null to TakeoutPageRead.Unreadable, first to TakeoutPageRead.Stationary,
            other to TakeoutPageRead.Unaligned, second.take(3) to TakeoutPageRead.Unaligned
        )) {
            var reads = 0
            assertEquals(expected, readTakeoutPage(first, 2340, true, { reads++; frame }) { true })
            assertEquals(2, reads)
            assertEquals(expected, readTakeoutPage(first, 2340, false, { reads++; frame }) { error("unexpected wait") })
            assertEquals(3, reads)
        }
        assertEquals(TakeoutPageRead.Aligned(second, 600),
            readTakeoutPage(first, 2340, false, { second }) { error("unexpected wait") })
    }

    @Test fun terminalActionDuringRecoveryPreventsAnotherRead() = runBlocking {
        var reads = 0
        val result = readTakeoutPage(first, 2340, true, { reads++; null }) { false }
        assertEquals(TakeoutPageRead.Unreadable, result)
        assertEquals(1, reads)
    }

    @Test fun whitespaceIsNormalizedOnlyForMatchingAndCannotSupplyTwoAnchors() {
        val wrapped = first.map { if (it.itemPart == OrderItemPart.Title) it.copy(text = "  " + it.text.replace("餐品","餐 品")) else it }
        assertEquals(600, takeoutScrollOffset(wrapped, second, 2340))
        assertTrue(wrapped.first().text.contains("餐 品"))
        val copies = row("重复商品", 800) + row("重复 商品", 1040)
        assertNull(takeoutScrollOffset(copies, copies.map { it.copy(y = it.y - 600) }, 2340))
    }

    @Test fun shortSwipeLeavesMoreOverlapAndStaysAboveTheControls() {
        val (start, end) = takeoutForwardSwipeY(2340, true)
        val (normal, to) = takeoutForwardSwipeY(2340)
        assertTrue(start > end && start < normal && start - end < normal - to)
        assertEquals(2340 * .36f, normal - to, .01f)
    }
}
