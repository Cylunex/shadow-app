package com.shadow.bot

import org.json.JSONObject

internal val novelIdPattern = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")
private fun JSONObject.id(key: String): String? {
    require(has(key))
    if (isNull(key)) return null
    return (get(key) as String).also { require(novelIdPattern.matches(it)) }
}
private fun JSONObject.number(key: String): Int = (get(key) as Number).let {
    it.toInt().also { value -> require(value >= 0 && value.toDouble() == it.toDouble()) }
}
private fun JSONObject.title() = (get("title") as String).also { require(it.isNotBlank() && it.length <= 240) }

data class NovelChapter(val id: String, val title: String, val readable: Boolean)
data class NovelContents(val version: String?, val offset: Int, val total: Int, val next: Int?, val items: List<NovelChapter>)
data class NovelText(val title: String, val part: Int, val parts: Int, val hash: String, val text: String,
    val previous: String?, val next: String?)

internal fun parseNovelContents(book: ResourceRef, version: String?, offset: Int, row: JSONObject): NovelContents {
    require(row.id("work") == book.id && row.number("offset") == offset)
    val actual = row.id("version")
    val total = row.number("total")
    require((actual != null || total == 0) && (version == null || actual == version))
    val array = row.getJSONArray("items")
    require(array.length() == (total - offset).coerceIn(0, 40))
    val items = (0 until array.length()).map { idx ->
        val item = array.getJSONObject(idx)
        NovelChapter(requireNotNull(item.id("id")), item.title(), item.get("readable") as Boolean)
    }
    require(items.map { it.id }.distinct().size == items.size && row.has("next"))
    val next = if (row.isNull("next")) null else row.number("next")
    require(next == (offset + items.size).takeIf { it < total })
    return NovelContents(actual, offset, total, next, items)
}

internal fun parseNovelText(book: ResourceRef, version: String, chapter: String, part: Int, expectedHash: String?, row: JSONObject): NovelText {
    require(row.id("work") == book.id && row.id("version") == version && row.id("chapter") == chapter && row.number("part") == part)
    val parts = row.number("parts")
    val hash = row.get("hash") as String
    val text = row.get("text") as String
    val previous = row.id("previous")
    val next = row.id("next")
    require(parts in 1..1049 && part in 0 until parts && hash.matches(Regex("[a-f0-9]{64}")) && (expectedHash == null || hash == expectedHash))
    val length = text.codePointCount(0, text.length)
    require(length <= 4000 && (part == parts - 1 || length == 4000) && previous != chapter && next != chapter)
    return NovelText(row.title(), part, parts, hash, text, previous, next)
}
