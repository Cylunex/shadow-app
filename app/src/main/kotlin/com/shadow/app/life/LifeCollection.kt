package com.shadow.app.life

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal val libraryTypes = mapOf("image" to ("图片" to "image,photo,screenshot"),"document" to ("文件" to "document,file"),
    "link" to ("链接" to "link,web,url"),"note" to ("笔记" to "note"),"ticket" to ("票券" to "ticket,receipt"))
private val libraryTypeLabels = buildMap {
    for ((label, types) in libraryTypes.values) for (type in types.split(',')) put(type, label)
}
private val libraryItemId = Regex("library_[a-zA-Z0-9_-]{1,120}")
private val thumbnailId = Regex("[a-z][a-z0-9_]{7,127}")

internal data class LedgerFilter(val month: java.time.YearMonth, val currency: String? = null,
    val category: String? = null, val day: java.time.LocalDate? = null, val expensesOnly: Boolean = false) {
    init {
        require((category != null || expensesOnly) != (day != null))
        require(day == null || java.time.YearMonth.from(day) == month)
    }
    val title get() = listOfNotNull(day?.toString() ?: month.toString(),
        category?.let { it.ifBlank { "未分类" } + "支出" } ?: if (expensesOnly) "全部支出" else "收支明细", currency).joinToString(" · ")

    fun parameters() = buildString {
        append("&period=").append(month)
        currency?.let { append("&currency=").append(Uri.encode(it)) }
        if (expensesOnly || category != null) append("&entry_type=expense")
        category?.let { append("&category=").append(Uri.encode(it)) }
        day?.let { append("&on=").append(it) }
    }
}

internal enum class LifeCollection(val title: String, val domain: String, val description: String) {
    Search("跨分类搜索", "search", "在餐食、账本、健康、行程和资料中查找"),
    Money("账本与购买", "money", "收支、退款与购买记录"),
    Health("健康与训练", "health", "测量、睡眠、活动与训练"),
    Travel("行程", "travel", "旅程、预订与实际到访"),
    Library("生活资料", "library", "文字、图片与原文件"),
    Items("我的物品", "items", "位置、保修与持有记录"),
    Plans("生活项目", "plans", "目标、里程碑与行动");

    fun path(query: String, cursor: String?, expensesOnly: Boolean = false, libraryType: String? = null, ledger: LedgerFilter? = null,
        options: RecordOptions = RecordOptions()): String {
        require(!expensesOnly || this == Money)
        require(ledger == null || this == Money && !expensesOnly)
        require(libraryType == null || (this == Library && libraryType in libraryTypes))
        val base = when (this) {
            Search -> "/api/search?view=facts&limit=50"
            Items -> "/api/life/owned-items?limit=100"
            Plans -> "/api/life/projects?limit=50"
            else -> "/api/$domain?limit=50"
        }
        return buildString {
            append(base)
            append(ledger?.parameters().orEmpty())
            if (expensesOnly) append("&entry_type=expense")
            if (query.isNotBlank()) append("&q=").append(Uri.encode(query))
            when (this@LifeCollection) {
                Plans -> {
                    if (options.focus == CollectionFocus.Active) append("&state=active")
                    options.due.wire?.let { append("&action_due=").append(it) }
                    if (options.due in setOf(ActionDue.Today, ActionDue.Overdue)) append("&on=").append(options.today)
                }
                Items -> {
                    append("&on=").append(options.today).append("&time_zone=").append(Uri.encode(options.zone.id))
                    if (options.focus == CollectionFocus.Owned) append("&state=owned")
                    options.focus.deadline?.let { append("&deadline=").append(it) }
                }
                Library -> {
                    (libraryType ?: options.libraryType)?.let { append("&item_types=").append(Uri.encode(libraryTypes.getValue(it).second)) }
                    options.documentKind?.let { append("&document_kind=").append(Uri.encode(it)) }
                    if (options.tag.isNotBlank()) append("&tag=").append(Uri.encode(options.tag.trim()))
                    if (options.documentFrom.isNotBlank()) append("&document_from=").append(options.documentFrom)
                    if (options.documentTo.isNotBlank()) append("&document_to=").append(options.documentTo)
                    options.reading.wire?.let { append("&reading_status=").append(it) }
                }
                else -> Unit
            }
            if (cursor != null) {
                if (this@LifeCollection == Plans || this@LifeCollection == Items)
                    append("&offset=").append(cursor.toInt().also { require(it in 1..1_000_000) })
                else append("&cursor=").append(Uri.encode(cursor))
            }
        }
    }
}

internal enum class ActionDue(val title: String, val wire: String?) {
    All("全部行动", null), Open("未完成", "open"), Today("今天到期", "today"), Overdue("逾期", "overdue"), Undated("未定日期", "undated")
}
internal enum class ReadingStatus(val title: String, val wire: String?) {
    All("全部进度", null), Unread("未读", "unread"), Active("在读", "active"), Completed("已读完", "completed")
}
internal data class RecordOptions(
    val libraryType: String? = null, val focus: CollectionFocus = CollectionFocus.All,
    val due: ActionDue = ActionDue.All, val reading: ReadingStatus = ReadingStatus.All,
    val today: java.time.LocalDate = java.time.LocalDate.now(), val zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    val documentKind: String? = null, val tag: String = "", val documentFrom: String = "", val documentTo: String = "",
)

internal data class CollectionRow(
    val id: String, val title: String, val subtitle: String, val target: DayRecordTarget?, val library: Boolean, val batch: String? = null, val thumbnail:String?=null,
    val previewData: CollectionPreview? = null, val date: String? = null, val state: String? = null,
    val kindLabel: String? = null, val supporting: String? = null,
    val key: String = (target?.domain ?: "library") + "/" + (target?.kind ?: "library_item") + "/" + id,
    val rawState: String? = null,
)
internal data class CollectionPage(val rows: List<CollectionRow>, val next: String?, val limited: Boolean, val cachedAt: Long? = null)

internal suspend fun readBrowseCollection(
    app: com.shadow.life.ShadowApp,
    session: com.shadow.life.ProductSession,
    path: String,
    parse: (JSONObject) -> CollectionPage,
): CollectionPage = withContext(Dispatchers.IO) {
    val snapshot = readLifeBrowseJson(app, session, path)
    parse(snapshot.value).copy(cachedAt = snapshot.cachedAt)
}
private fun JSONObject.stringOrNull(key: String) = if (isNull(key)) null else getString(key).trim().takeIf(String::isNotEmpty)

internal fun LifeCollection.page(data: JSONObject, query: String, cursor: String? = null): CollectionPage {
    val items = data.getJSONArray("items")
    val itemAttention = if (this == LifeCollection.Items) {
        data.optJSONObject("attention")?.reviewRows("items").orEmpty().associateBy { it.getString("item_id") }
    } else emptyMap()
    val rows = List(items.length()) { i ->
        val item = items.getJSONObject(i)
        val sourceTitle = item.getString(if (this == LifeCollection.Items) "name" else "title")
        val id = item.getString("id")
        val kind = when (this) {
            LifeCollection.Items -> "owned_item"
            LifeCollection.Plans -> "project"
            else -> item.getString("kind")
        }
        val sourceDomain = if (this == LifeCollection.Search) item.getString("domain") else domain
        val healthReading = sourceDomain == "health" && kind in setOf("measurement", "observation")
        val title = if (healthReading) {
            lifeRecordLabel(healthObservationTitle(sourceTitle)) ?: sourceTitle
        } else sourceTitle
        val target = DayRecordTarget(sourceDomain, kind, id, item.stringOrNull("record_id"))
        val preview = item.optJSONObject("library_preview")
        val happenedOn = item.stringOrNull("happened_on")
        val amount = item.stringOrNull("amount")?.let { value ->
            item.stringOrNull("currency")?.let { currency -> lifeMoneyText(value, currency) }
        }
        val summary = item.stringOrNull("supporting")?.let {
            if (healthReading && this == LifeCollection.Search) healthSearchReading(kind, sourceTitle, it) else it
        }
        val details = when (this) {
            LifeCollection.Items -> listOf(item.stringOrNull("location"), item.stringOrNull("warranty_ends_on")?.let { "保修至 $it" })
            LifeCollection.Plans -> listOf(item.stringOrNull("goal"), item.stringOrNull("ends_on"))
            else -> listOf(happenedOn, summary,
                when (item.stringOrNull("entry_type")) { "expense" -> "支出"; "income" -> "收入"; "refund" -> "退款"; else -> null },
                amount, preview?.stringOrNull("source"),preview?.stringOrNull("excerpt"))
        }.filterNotNull().distinct().joinToString(" · ")
        val hit = if (this == LifeCollection.Plans && query.isNotEmpty()) {
            (item.reviewRows("actions") + item.reviewRows("milestones")).firstOrNull {
                it.optString("title").contains(query, true)
            }?.reviewText("title")
        } else null
        val date = happenedOn ?: if (this == LifeCollection.Plans) item.stringOrNull("ends_on") else null
        val rawState = item.stringOrNull("ownership_state") ?: item.stringOrNull("state")
        val supporting = summary?.takeUnless { it == date || it == rawState }
        val kindLabel = recordKindTitle(kind) ?: LifeCollection.entries.find { it.domain == sourceDomain }?.title
        val previewData = when {
            sourceDomain == "money" -> CollectionPreview.Money(amount, lifeRecordLabel(item.stringOrNull("entry_type")))
            this == LifeCollection.Plans -> CollectionPreview.Project(item.stringOrNull("goal"), item.lifeProgress("actions"), item.lifeProgress("milestones"), hit)
            this == LifeCollection.Items -> CollectionPreview.Item(item.optJSONArray("location_path")?.let { path ->
                (0 until path.length()).map { path.getString(it) }.joinToString(" › ").ifBlank { null }
            } ?: item.stringOrNull("location"), item.stringOrNull("return_by"), item.stringOrNull("warranty_ends_on"),
                itemAttention[id]?.optJSONObject("return_window")?.stringOrNull("state"),
                itemAttention[id]?.optJSONObject("warranty")?.stringOrNull("state"),
                item.dailyHoldingCost()?.let { "持有 ${item.getJSONObject("holding_cost").getInt("days")} 天 · $it" })
            kind == "library_item" -> {
                val type = preview?.stringOrNull("item_type")
                val typeName = libraryTypeLabels[type] ?: type ?: "资料"
                val reading = preview?.optJSONObject("reading_state")
                CollectionPreview.Library(typeName, preview?.stringOrNull("source"), preview?.stringOrNull("excerpt"),
                    reading?.reviewText("state"), reading?.optDouble("progress")?.takeIf { it in 0.0..1.0 }?.toFloat())
            }
            else -> CollectionPreview.Event(sourceDomain)
        }
        CollectionRow(id, title, details, target.takeIf { it.path != null },
            sourceDomain == "library" && kind == "library_item" && libraryItemId.matches(id), item.stringOrNull("batch_id"),
            preview?.stringOrNull("image_version_id")?.takeIf(thumbnailId::matches),
            previewData, date, lifeRecordLabel(rawState), kindLabel, supporting, "$sourceDomain/$kind/$id", rawState)
    }
    val offset = cursor?.toIntOrNull() ?: 0
    val next = when (this) {
        LifeCollection.Plans -> if (data.isNull("next_offset")) null else data.getInt("next_offset")
            .also { check(it > offset && items.length() > 0) }.toString()
        LifeCollection.Items -> if (data.optBoolean("truncated")) (offset + items.length()).also { check(it > offset) }.toString() else null
        else -> data.stringOrNull("next_cursor")
    }
    require(next == null || next.length <= 1000)
    return CollectionPage(rows, next, next == null && data.optBoolean("truncated"))
}

internal enum class CollectionFocus(val title: String, val deadline: String? = null) {
    All("全部"), Active("进行中"), Owned("持有中"), Return("退货临期", "return"), Warranty("保修临期", "warranty"), Past("已过期", "past");

    fun includes(row: CollectionRow) = when (this) {
        All -> true
        Active -> row.rawState == "active"
        Owned -> row.rawState == "owned"
        Return -> (row.previewData as? CollectionPreview.Item)?.returnStatus in setOf("today", "soon")
        Past -> (row.previewData as? CollectionPreview.Item)?.let { it.returnStatus == "past" || it.warrantyStatus == "past" } == true
        Warranty -> (row.previewData as? CollectionPreview.Item)?.warrantyStatus in setOf("today", "soon")
    }
}
