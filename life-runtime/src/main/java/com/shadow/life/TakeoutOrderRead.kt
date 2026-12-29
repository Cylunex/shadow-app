package com.shadow.life

import kotlinx.coroutines.delay

/** The second frame replaces the first in full. Never join fragments from different reads. */
internal suspend fun readOrderStart(
    pkg: String,
    activity: String,
    read: suspend (refresh: Boolean) -> List<OrderTextBox>?
): List<OrderTextBox> {
    val ali = takeoutPackages[pkg] == "eleme"
    var refreshed = false
    while (true) {
        val boxes = read(refreshed).orEmpty()
        val collapsed = ali && boxes.any { it.text.startsWith("价格明细") && "展开" in it.text }
        if (!collapsed && isNativeOrderPage(pkg, boxes)) return boxes
        if (!refreshed && ali && takeoutContainer(pkg, activity) && openingOrderMaySettle(boxes)) {
            refreshed = true
            delay(300)
            continue
        }
        if (collapsed) error("请先展开「价格明细」和「订单信息」，再摇一摇。未截屏")
        return emptyList()
    }
}

/**
 * A single window capture between two independent native reads. Both must match the original
 * viewport. Only absent or strictly incomplete data may spend the one shared recovery read.
 */
internal suspend fun <T : Any> captureCheckedGap(
    pkg: String,
    first: List<OrderTextBox>,
    gap: OrderOcrGap,
    active: () -> Boolean,
    read: suspend (refresh: Boolean) -> List<OrderTextBox>?,
    capture: suspend () -> T,
    release: (T) -> Unit
): T? {
    var retried = false
    suspend fun matches(after: Boolean): Boolean {
        while (active()) {
            val frame = read(after || retried).orEmpty()
            if (!active()) return false
            if (isNativeOrderPage(pkg, frame) &&
                orderOcrGap(frame, gap.screenWidth, gap.screenHeight) == gap &&
                sameOrderAnchors(first, frame, gap)) return true
            // A changed merchant, price, position or new item is a conflict, not a loading gap.
            if (retried || frame.size >= first.size || frame.any { it !in first }) return false
            retried = true
            delay(160)
        }
        return false
    }
    if (!matches(after = false)) return null
    val crop = capture()
    var verified = false
    try {
        verified = matches(after = true)
        return if (verified) crop else null
    } finally {
        if (!verified) release(crop)
    }
}
