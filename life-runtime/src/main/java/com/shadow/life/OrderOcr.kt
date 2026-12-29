package com.shadow.life

import kotlin.math.abs

internal data class OrderOcrLine(
    val x: Int, val y: Int, val width: Int, val height: Int, val text: String, val score: Float
) {
    val center get() = y + height / 2
    val compact get() = text.filterNot(Char::isWhitespace)
}

private const val NUMBER = """(?:0|[1-9]\d{0,5})(?:\.\d{1,2})?"""
private val suspect = Regex("""实付[A-Za-z]($NUMBER)""")
private val paid = Regex("""实付[¥￥]($NUMBER)""")
private val quantity = Regex("""[×xX*]([1-9]\d{0,2})""")
private val clipped = Regex("""…|\.{2,}""")
private val amount = Regex("""[¥￥]($NUMBER)""")
private val shipping = Regex("""配送费(?:实付)?[¥￥]($NUMBER)(?:原价[¥￥]$NUMBER)?""")
private val summary = Regex("""(?:总优惠[¥￥]$NUMBER)?实付[¥￥]($NUMBER)""")
private val packingLabels = setOf("打包费", "包装费", "餐盒费")

internal fun retryCurrency(text: String) = suspect.matches(text.filterNot(Char::isWhitespace))

internal fun retryQuantity(line: OrderOcrLine) =
    line.score >= .65f && line.score < .88f && quantity.matches(line.compact)

internal fun verifiedQuantity(first: OrderOcrLine, second: OrderOcrLine): OrderOcrLine {
    if (!retryQuantity(first) || !quantity.matches(second.compact) || second.score < .88f ||
        first.compact.drop(1) != second.compact.drop(1) || !first.contains(second)) return first
    return first.copy(score = second.score)
}

private fun OrderOcrLine.contains(inner: OrderOcrLine) =
    inner.x >= x && inner.y >= y && inner.x + inner.width <= x + width && inner.y + inner.height <= y + height

internal fun verifiedCurrency(first: OrderOcrLine, second: OrderOcrLine): OrderOcrLine {
    val digits = suspect.matchEntire(first.compact)?.groupValues?.get(1) ?: return first
    if (paid.matchEntire(second.compact)?.groupValues?.get(1) != digits) return first
    if (!first.contains(second) || second.score < .90f) return first
    return first.copy(text = second.text, score = second.score)
}

private fun cents(value: String) =
    value.substringBefore('.').toInt() * 100 + value.substringAfter('.', "").padEnd(2, '0').toInt()

private fun Regex.money(text: String) = matchEntire(text)?.let { cents(it.groupValues[1]) }

internal data class OrderOcrGap(
    val screenWidth: Int, val screenHeight: Int,
    val left: Int, val top: Int, val width: Int, val height: Int,
    val packing: Int, val delivery: Int, val total: Int
)

// A window id can survive in-app navigation. Compare the shop, item and fee rows as well.
internal fun sameOrderAnchors(first: List<OrderTextBox>, current: List<OrderTextBox>, gap: OrderOcrGap): Boolean {
    val start = gap.top - gap.screenWidth / 3
    fun anchors(boxes: List<OrderTextBox>) = boxes.filter { it.y >= start }.sortedWith(
        compareBy<OrderTextBox> { it.y }.thenBy { it.x }.thenBy { it.text }
    )
    return anchors(first) == anchors(current)
}

/** Only the blank strip after a free row and before packing. Never scan a whole order. */
internal fun orderOcrGap(boxes: List<OrderTextBox>, width: Int, height: Int): OrderOcrGap? {
    val pack = boxes.singleOrNull { it.itemPart == null && it.text in packingLabels } ?: return null
    val previous = boxes.lastOrNull { it.itemPart == OrderItemPart.Quantity && it.bottom < pack.y } ?: return null
    val top = previous.bottom
    val size = pack.y - top
    if (top < height * .12 || pack.bottom > height * .86 || size < width * .14 || size > width * .35) return null
    if (boxes.none { it.itemPart == OrderItemPart.Price && it.bottom == previous.y && amount.money(it.text) == 0 }) return null
    if (hasPricedTakeoutItem(boxes) || boxes.any { it.y + it.height / 2 in top until pack.y }) return null
    val packing = boxes.singleOrNull {
        it.itemPart == null && it.x > width * .65 && amount.matches(it.text) &&
            abs(it.y + it.height / 2 - pack.y - pack.height / 2) < pack.height * .6
    }?.let { amount.money(it.text) } ?: return null
    val footer = boxes.filter { it.itemPart == null && it.y > pack.y }
    val delivery = footer.mapNotNull { shipping.money(it.text) }.singleOrNull() ?: return null
    val total = footer.mapNotNull { summary.money(it.text) }.singleOrNull() ?: return null
    if (total <= packing + delivery) return null
    val left = width * 17 / 100 // exclude the product thumbnail
    return OrderOcrGap(width, height, left, top, width - left - width * 2 / 100, size, packing, delivery, total)
}

internal data class OrderSupplement(
    val gap: OrderOcrGap, val name: String, val units: String, val price: String, val omittedOptions: Boolean
) {
    // Native rows take precedence if scrolling exposes the missing item later.
    fun merge(native: List<OrderTextBox>): List<OrderTextBox> {
        if (hasPricedTakeoutItem(native) || native.any { it.mergeY in gap.top until gap.top + gap.height }) return native
        // Life includes the previous quantity's bottom pixel when pairing prices.
        // Restore the 2 px inset used by itemBoxes so this paid price cannot belong to the free row.
        val row = OrderTextBox(gap.left, gap.top + 2, gap.width, gap.height - 2, "")
        return native + itemBoxes(row, name, units, price, ali = true)
    }
}

/** Use only a single aligned title, explicit paid price and quantity. The total is a check, never a source. */
internal fun readOrderSupplement(gap: OrderOcrGap, lines: List<OrderOcrLine>): OrderSupplement? {
    val prices = lines.filter { "实付" in it.compact }
    val price = prices.singleOrNull() ?: return null
    val value = paid.money(price.compact) ?: return null
    if (price.x < gap.width * .60 || price.center > gap.height * .32 || price.score < .90f ||
        value <= 0 || value + gap.packing + gap.delivery != gap.total) return null
    val count = lines.singleOrNull { quantity.matches(it.compact) } ?: return null
    if (count.score < .88f || count.x > gap.width * .20 || count.center < gap.height * .48 ||
        count.y < price.y + price.height) return null
    val title = lines.singleOrNull {
        it.x < gap.width * .20 && abs(it.center - price.center) < minOf(it.height, price.height) * .6
    } ?: return null
    if (title.score < .90f || title.text.length !in 2..100 || title.x + title.width > price.x ||
        title.text.none(Char::isLetter) || clipped.containsMatchIn(title.text) ||
        title.text.any { it in "¥￥×\r\n" } || title.compact in nonItemTitles) return null

    val options = lines.filter {
        it.x < gap.width * .20 && it.center > title.y + title.height && it.center < count.y
    }.sortedBy { it.y }
    val option = options.joinToString("") { it.text }
    val include = options.isNotEmpty() && option.length in 1..80 && !clipped.containsMatchIn(option) &&
        options.all { it.score >= .90f && it.x + it.width < price.x && it.text.none { c -> c in "¥￥×\r\n" } }
    val name = if (include) title.text + "（" + option + "）" else title.text
    return OrderSupplement(gap, name, count.compact.drop(1), price.compact, !include && options.isNotEmpty())
}
