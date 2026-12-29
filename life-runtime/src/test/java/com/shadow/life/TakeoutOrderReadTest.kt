package com.shadow.life

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TakeoutOrderReadTest {
    private val pkg = "com.taobao.taobao"
    private val activity = "test.TMSActivity"
    private fun label(text: String, y: Int) = OrderTextBox(46, y, 450, 40, text)
    private val delivered = label("订单已送达", 100)
    private val merchant = label("合成小店", 800)
    private val detail = label("价格明细,收起", 1704)
    private val total = label("总优惠¥7实付¥13.80", 1674)
    private val first = listOf(delivered, merchant) +
        orderLeaf(OrderTextBox(46, 890, 988, 190, "不需要餐具,\n× 1,\n¥0")) +
        listOf(label("打包费", 1336), OrderTextBox(972, 1324, 62, 63, "¥1"),
            label("配送费实付¥0.5原价¥6.5", 1410), total, detail)
    private val gap = requireNotNull(orderOcrGap(first, 1080, 2340))

    @Test fun normalStartReadsOnlyOnceAndRejectsKnownNonOrdersImmediately() = runBlocking {
        for (input in listOf(listOf("全部订单"), listOf("立即支付"), listOf("提交订单"),
            listOf("确认收货"), listOf("订单已送达", "订单已送达"))) {
            val boxes = input.mapIndexed { i, text -> label(text, 50 * i) }
            val result = readOrderStart(pkg, activity) { refresh -> assertFalse(refresh); boxes }
            assertTrue(result.isEmpty())
        }
        assertSame(first, readOrderStart(pkg, activity) { assertFalse(it); first })
        assertTrue(readOrderStart(pkg, "test.MainActivity") { assertFalse(it); null }.isEmpty())
        assertTrue(readOrderStart("com.sankuai.meituan", activity) { assertFalse(it); null }.isEmpty())
    }

    @Test fun emptyAndExpandingDetailsGetOneFreshReadOnly() = runBlocking {
        for (partial in listOf(null, listOf(delivered), first - detail + detail.copy(text = "价格明细,展开"))) {
            val reads = mutableListOf<Boolean>()
            assertSame(first, readOrderStart(pkg, activity) {
                reads += it
                if (it) first else partial
            })
            assertEquals(listOf(false, true), reads)
        }
    }

    @Test fun incompleteReadsAreNeverStitchedAndCollapsedPricesStayBlocked() = runBlocking {
        var count = 0
        // Neither half qualifies on its own in the general Taobao shopping app.
        assertTrue(readOrderStart(pkg, activity) {
            count++
            if (it) first - delivered else listOf(delivered)
        }.isEmpty())
        assertEquals(2, count)
        assertSame(first, readOrderStart("me.ele", "test.EleTMSActivity") {
            if (it) first else emptyList()
        })
        val failure = runCatching {
            readOrderStart(pkg, activity) { first - detail + detail.copy(text = "价格明细,展开") }
        }.exceptionOrNull()
        assertTrue(failure?.message.orEmpty().contains("请先展开"))
    }

    private inner class Attempt {
        var active = true
        val reads = mutableListOf<Boolean>()
        var captured = 0
        var released = 0
        suspend fun verify(read: suspend (Int) -> List<OrderTextBox>?) =
            captureCheckedGap(pkg, first, gap, { active },
                read = { refresh -> reads += refresh; read(reads.size) },
                capture = { ++captured }, release = { released++ })
    }

    @Test fun normalOcrReadsFreshPostFrameWithoutRepeatingCapture() = runBlocking {
        val attempt = Attempt()
        assertEquals(1, attempt.verify { first })
        assertEquals(listOf(false, true), attempt.reads)
        assertEquals(1, attempt.captured)
        assertEquals(0, attempt.released)
    }

    @Test fun aMissingPreOrPostFrameCanRecoverUsingTheSameCrop() = runBlocking {
        for (missing in 1..2) {
            val attempt = Attempt()
            assertEquals(1, attempt.verify { if (it != missing) first else if (it == 1) null else first - total })
            assertEquals(listOf(false, true, true), attempt.reads)
            assertEquals(1, attempt.captured)
            assertEquals(0, attempt.released)
        }
    }

    @Test fun preAndPostShareOneRetryAndFailedCropIsReleased() = runBlocking {
        val attempt = Attempt()
        assertNull(attempt.verify { if (it == 2) first else null })
        assertEquals(3, attempt.reads.size)
        assertEquals(1, attempt.captured)
        assertEquals(1, attempt.released)
    }

    @Test fun conflictingAnchorsAreNotRetriedOrAccepted() = runBlocking {
        for (changed in listOf(first - merchant + merchant.copy(text = "另一家店"),
            first - total + total.copy(text = "实付¥24"), first.map { it.copy(y = it.y + 8) },
            first - total - merchant + merchant.copy(text = "另一家店"))) {
            for (conflict in 1..2) {
                val attempt = Attempt()
                assertNull(attempt.verify { if (it == conflict) changed else first })
                assertEquals(conflict, attempt.reads.size)
                assertEquals(conflict - 1, attempt.captured)
                assertEquals(attempt.captured, attempt.released)
            }
        }
    }

    @Test fun cancellationOrWindowLossStopsAndRecycles() = runBlocking {
        val stopped = Attempt()
        assertNull(stopped.verify { stopped.active = false; first })
        assertEquals(0, stopped.captured)
        val cancelled = Attempt()
        val error = runCatching {
            cancelled.verify { if (it == 2) throw CancellationException() else first }
        }.exceptionOrNull()
        assertTrue(error is CancellationException)
        assertEquals(1, cancelled.released)
    }
}
