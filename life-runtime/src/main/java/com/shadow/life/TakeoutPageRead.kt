package com.shadow.life

/** Only Aligned may advance the offset. The other results never modify the previous viewport. */
internal sealed interface TakeoutPageRead {
    data class Aligned(val boxes: List<OrderTextBox>, val delta: Int) : TakeoutPageRead
    data object Unreadable : TakeoutPageRead
    data object Stationary : TakeoutPageRead
    data object Unaligned : TakeoutPageRead
}

/**
 * A virtual tree can lag behind a completed gesture. Recheck the same viewport at most once,
 * and only when the first read failed. No gestures, screenshots or background timers here.
 */
internal suspend fun readTakeoutPage(
    previous: List<OrderTextBox>,
    height: Int,
    allowRecheck: Boolean,
    read: suspend () -> List<OrderTextBox>?,
    awaitRecheck: suspend () -> Boolean
): TakeoutPageRead {
    fun align(next: List<OrderTextBox>?): TakeoutPageRead {
        if (next.isNullOrEmpty()) return TakeoutPageRead.Unreadable
        if (takeoutViewportUnchanged(previous, next, height)) return TakeoutPageRead.Stationary
        val delta = takeoutScrollOffset(previous, next, height) ?: return TakeoutPageRead.Unaligned
        return TakeoutPageRead.Aligned(next, delta)
    }
    val first = align(read())
    if (!allowRecheck || first is TakeoutPageRead.Aligned || !awaitRecheck()) return first
    return align(read())
}
