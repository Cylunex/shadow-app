package com.shadow.app.life

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.getValue
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack

import com.shadow.app.Mark
import com.shadow.app.ShadowTone
import androidx.compose.ui.graphics.Color
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowSplitRow
import com.shadow.app.ShadowTopAppBar
import java.time.LocalDate

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import com.shadow.app.MetricGrid
import androidx.compose.material3.*
import androidx.compose.runtime.remember
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject

internal data class LifeProgress(val completed: Int, val total: Int)
internal fun JSONObject.lifeProgress(key: String): LifeProgress? {
    val rows = optJSONArray(key) ?: return null
    val states = (0 until rows.length()).map { rows.getJSONObject(it).optString("state") }
    return LifeProgress(states.count { it == "completed" }, states.count { it != "cancelled" })
}

internal sealed interface CollectionPreview {
    data class Money(val amount: String?, val type: String?) : CollectionPreview
    data class Project(val goal: String?, val actions: LifeProgress?, val milestones: LifeProgress?, val match: String? = null) : CollectionPreview
    data class Item(val location: String?, val returnBy: String?, val warranty: String?,
        val returnStatus: String? = null, val warrantyStatus: String? = null, val dailyCost: String? = null) : CollectionPreview
    data class Library(val type: String, val source: String?, val excerpt: String?,
        val reading: String? = null, val progress: Float? = null) : CollectionPreview
    data class Event(val domain: String) : CollectionPreview
}

internal fun lifeDomainMark(domain: String) = when (domain) {
    "money", "finance", "imports" -> Mark.Money
    "health", "reviews" -> Mark.Health
    "travel" -> Mark.Travel
    "meals", "kitchen", "dining" -> Mark.Meal
    "library", "captures" -> Mark.Library
    "assistant" -> Mark.Assistant
    else -> Mark.Life
}

internal fun recordKindTitle(kind: String) = when (kind) {
    "project" -> "项目"; "action_completion" -> "行动"; "owned_item" -> "物品"; "owned_item_event" -> "物品经历"
    "meal" -> "餐食"; "purchase" -> "购买"; "money_entry" -> "收支"; "return_case" -> "售后"
    "workout_session" -> "训练"; "workout_plan" -> "训练计划"; "measurement", "observation", "weight_sample" -> "测量"
    "daily_activity" -> "每日活动"; "daily_wellbeing" -> "晨起感受"; "sleep_session" -> "睡眠"; "habit_log" -> "习惯"
    "trip" -> "旅程"; "reservation" -> "预订"; "visit" -> "到访"; "trip_segment" -> "路段"
    "library_item" -> "资料"; "activity_capture" -> "采集活动"; "library_annotation" -> "批注"
    "interval_occurrence" -> "间隔记录"; "service_card_use" -> "次卡使用"
    else -> null
}

@Composable internal fun LifeMetricGrid(metrics: List<Pair<String, String>>, itemColors: List<Color?> = emptyList()) =
    MetricGrid(metrics, MaterialTheme.typography.titleLarge, preferThreeColumns = true, itemColors = itemColors)

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun LifePageHeading(title: String, back: () -> Unit, backLabel: String = "返回") {
    LifePageHeading(title, back, backLabel, scroll = null)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun LifePageHeading(title: String, back: () -> Unit, backLabel: String = "返回",
    scroll: TopAppBarScrollBehavior?, windowInsets: WindowInsets = WindowInsets(0, 0, 0, 0),
    actions: @Composable RowScope.() -> Unit = {},
) {
    ShadowTopAppBar(title = { Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, backLabel) } },
        actions = actions, windowInsets = windowInsets, scrollBehavior = scroll)
}

@Composable internal fun DataCaption(text: String) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable internal fun LifeProgressMeter(label: String, value: LifeProgress) {
    if (value.total == 0) return
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text("$label  ${value.completed} / ${value.total}", style = MaterialTheme.typography.labelLarge)
        LifeProgressBar(value)
    }
}

@Composable internal fun LifeProgressBar(value: LifeProgress) {
    val fraction by animateFloatAsState(value.completed.toFloat() / value.total,
        ProgressIndicatorDefaults.ProgressAnimationSpec, label = "完成进度")
    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth(),
        color = if (value.completed >= value.total) ShadowTone.Green.accent else ShadowTone.Blue.accent,
        trackColor = MaterialTheme.colorScheme.outlineVariant, drawStopIndicator = {})
}

internal fun highlightedMatch(text: String, query: String, color: Color) = buildAnnotatedString {
    append(text)
    if (query.isBlank()) return@buildAnnotatedString
    var index = text.indexOf(query, ignoreCase = true)
    while (index >= 0) {
        addStyle(SpanStyle(color = color, fontWeight = FontWeight.Bold), index, index + query.length)
        index = text.indexOf(query, index + query.length, ignoreCase = true)
    }
}

@Composable internal fun CollectionRecord(row: CollectionRow, preview: (@Composable () -> Unit)?, open: (() -> Unit)?,
    showProjectState: Boolean = true, searchQuery: String = "") {
    ShadowCard(Modifier.padding(vertical = 3.dp), onClick = open, padding = 0.dp) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            val data = row.previewData
            if (searchQuery.isNotBlank()) {
                val title = if (row.target?.kind == "activity_capture" && androidPackage.matches(row.title)) lifeApplicationName(row.title) else row.title
                val meta = listOfNotNull(row.kindLabel, row.date, (data as? CollectionPreview.Money)?.amount).joinToString(" · ")
                if (meta.isNotEmpty()) DataCaption(meta)
                Text(highlightedMatch(title, searchQuery, ShadowTone.Orange.ink), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val excerpt = remember(row, searchQuery) {
                    val sources = listOfNotNull(row.supporting, (data as? CollectionPreview.Library)?.excerpt)
                    val source = sources.firstOrNull { it.contains(searchQuery, ignoreCase = true) } ?: sources.firstOrNull()
                    source?.let { searchExcerpt(it, searchQuery) }
                }
                if (!excerpt.isNullOrBlank()) Text(highlightedMatch(excerpt, searchQuery, ShadowTone.Orange.ink), style = MaterialTheme.typography.bodyMedium,
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                return@Column
            }
            when (data) {
                is CollectionPreview.Money -> {
                    DataCaption(listOfNotNull(data.type ?: row.kindLabel, row.date).joinToString(" · "))
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val amount = data.amount
                        if (amount == null || maxWidth < 270.dp || LocalDensity.current.fontScale > 1.3f || amount.length > 16) {
                            Column { RecordTitle(row.title); amount?.let { MoneyAmount(it, data.type) } }
                        } else Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) { RecordTitle(row.title) }; MoneyAmount(amount, data.type)
                        }
                    }
                    row.supporting?.let { DataCaption(it) }
                }
                is CollectionPreview.Project -> {
                    if (showProjectState) row.state?.let { DataCaption(it) }
                    RecordTitle(row.title)
                    data.goal?.let { Text(it, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                    data.match?.let { Text("匹配 · $it", color = ShadowTone.Cyan.ink, style = MaterialTheme.typography.bodyMedium) }
                    data.actions?.let { LifeProgressMeter("已完成行动", it) }
                    data.milestones?.let { LifeProgressMeter("已达成里程碑", it) }
                    row.date?.let { DataCaption("截止 $it") }
                }
                is CollectionPreview.Item -> {
                    val location = listOfNotNull(row.state, data.location).joinToString(" · ")
                    val bothDates = data.returnBy != null && data.warranty != null
                    val due = listOfNotNull(
                        deadlineLabel(data.returnStatus, "退货".takeIf { bothDates || data.returnBy == null }),
                        deadlineLabel(data.warrantyStatus, "保修".takeIf { bothDates || data.warranty == null }),
                    )
                    ShadowSplitRow(leading = {
                        RecordTitle(row.title)
                        if (location.isNotEmpty()) DataCaption(location)
                        data.dailyCost?.let { DataCaption(it) }
                        data.returnBy?.let { DataCaption("可退至 " + itemDeadlineDate(it)) }
                        data.warranty?.let { DataCaption("保修至 " + itemDeadlineDate(it)) }
                    }, trailing = if (due.isEmpty()) null else ({
                        for (label in due) Surface(shape = MaterialTheme.shapes.small, color = ShadowTone.Gold.accent) {
                            Text(label, Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                color = ShadowTone.Gold.onAccent, style = MaterialTheme.typography.labelMedium)
                        }
                    }))
                }
                is CollectionPreview.Library -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (preview != null) preview() else com.shadow.app.MarkTile(Mark.Library, 36.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        DataCaption(listOfNotNull(data.type, row.date, data.source).joinToString(" · "))
                        RecordTitle(row.title)
                        ReadingProgress(data)
                        data.excerpt?.let { Text(it, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium) }
                        row.supporting?.takeIf { it != data.excerpt }?.let { DataCaption(it) }
                    }
                }
                is CollectionPreview.Event -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val mark = lifeDomainMark(data.domain)
                    com.shadow.app.MarkTile(mark, 36.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        DataCaption(listOfNotNull(row.kindLabel, row.date, row.state).joinToString(" · "))
                        val title = if (row.target?.kind == "activity_capture" && androidPackage.matches(row.title)) lifeApplicationName(row.title) else row.title
                        RecordTitle(title)
                        row.supporting?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    }
                }
                null -> { RecordTitle(row.title); if (row.subtitle.isNotBlank()) DataCaption(row.subtitle) }
            }
        }
    }
}

private val excerptWhitespace = Regex("\\s+")
internal fun searchExcerpt(text: String, query: String): String {
    val line = text.trim().replace(excerptWhitespace, " ")
    val match = line.indexOf(query.trim(), ignoreCase = true)
    val start = (match - 16).coerceAtLeast(0)
    val end = (start + 160).coerceAtMost(line.length)
    val excerpt = line.substring(start, end).trimStart(Char::isLowSurrogate).trimEnd(Char::isHighSurrogate)
    return (if (start > 0) "…" else "") + excerpt + (if (end < line.length) "…" else "")
}

private fun deadlineLabel(status: String?, period: String?): String? {
    val timing = when (status) { "today" -> "今天截止"; "soon" -> "即将截止"; else -> return null }
    return listOfNotNull(period, timing).joinToString(" · ")
}

private fun itemDeadlineDate(raw: String): String = runCatching { LocalDate.parse(raw) }.getOrNull()
    ?.takeIf { it.year == LocalDate.now().year }?.let { "${it.monthValue}月${it.dayOfMonth}日" } ?: raw

internal val androidPackage = Regex("""[a-zA-Z][a-zA-Z0-9_]*(?:\.[a-zA-Z][a-zA-Z0-9_]*)+""")

@Composable internal fun lifeApplicationName(packageName: String): String {
    val packages = androidx.compose.ui.platform.LocalContext.current.packageManager
    return androidx.compose.runtime.remember(packages, packageName) {
        try { packages.getApplicationLabel(packages.getApplicationInfo(packageName, 0)).toString() }
        catch (_: android.content.pm.PackageManager.NameNotFoundException) {
            when (packageName) {
                "com.tencent.mm" -> "微信"
                "com.eg.android.AlipayGphone" -> "支付宝"
                "com.taobao.taobao" -> "淘宝"
                "com.jingdong.app.mall" -> "京东"
                "com.sankuai.meituan.takeoutnew" -> "美团外卖"
                "com.sankuai.meituan" -> "美团"
                "me.ele" -> "饿了么"
                "me.ele.mall" -> "饿了么商城"
                else -> "未知应用"
            }
        }
    }
}

@Composable private fun RecordTitle(title: String) { Text(title, style = MaterialTheme.typography.titleMedium) }
@Composable private fun MoneyAmount(amount: String, type: String?) {
    Text(amount, style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
        fontWeight = FontWeight.SemiBold, color = ledgerTone(type)?.ink ?: Mark.Money.ink)
}


private fun collectionSections(section: LifeCollection, rows: List<CollectionRow>): List<Pair<String?, List<CollectionRow>>> {
    // Project and inventory endpoints return a bounded snapshot. Search results retain their server ranking.
    val groups = when (section) {
        LifeCollection.Plans -> rows.groupBy { it.state ?: "未注明状态" }
        LifeCollection.Items -> rows.groupBy { (it.previewData as? CollectionPreview.Item)?.location ?: "未注明位置" }
        else -> return listOf(null to rows)
    }
    if (groups.size < 2) return listOf(null to rows)
    return groups.map { (label, records) -> label to records }
}

internal data class CollectionBand(val key: String, val rows: List<CollectionRow> = emptyList(), val heading: String? = null)

internal fun collectionLayout(section: LifeCollection, rows: List<CollectionRow>, pairImages: Boolean): List<CollectionBand> = buildList {
    val batches = rows.mapNotNull { it.batch }.groupingBy { it }.eachCount()
    val seen = mutableSetOf<String>()
    for ((title, records) in collectionSections(section, rows)) {
        if (title != null) add(CollectionBand("group/$title", heading = "$title · ${records.size}"))
        for (band in collectionBands(records, pairImages)) {
            val row = band.first()
            val batch = row.batch
            if (batch != null && batches.getValue(batch) > 1 && seen.add(batch)) {
                add(CollectionBand("batch/$batch", heading = "同批上传 · ${batches.getValue(batch)} 条"))
            }
            add(CollectionBand(row.key, band))
        }
    }
}

/** Preserve server order and keep an upload heading with its photos when the next page arrives. */
internal fun collectionBands(rows: List<CollectionRow>, pairImages: Boolean): List<List<CollectionRow>> {
    if (!pairImages) return rows.map(::listOf)
    return buildList {
        var index = 0
        while (index < rows.size) {
            val first = rows[index++]
            val second = rows.getOrNull(index)
            if (second != null && second.batch == first.batch) {
                add(listOf(first, second))
                index++
            } else add(listOf(first))
        }
    }
}

@Composable internal fun LibraryImageTile(row: CollectionRow, thumbnail: (@Composable (String, Modifier) -> Unit)?, open: (() -> Unit)?) {
    val tap = open?.let { Modifier.clickable(role = Role.Button, onClick = it) } ?: Modifier
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(tap.fillMaxWidth()) {
            Box(Modifier.fillMaxWidth().aspectRatio(1.45f), contentAlignment = Alignment.Center) {
                DataCaption("图片")
                row.thumbnail?.let { thumbnail?.invoke(it, Modifier.fillMaxSize()) }
            }
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                RecordTitle(row.title)
                row.date?.let { DataCaption(it) }
                val data = row.previewData as? CollectionPreview.Library
                data?.let { ReadingProgress(it) }
                data?.source?.let { DataCaption(it) }
                data?.excerpt?.let { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

@Composable private fun ReadingProgress(data: CollectionPreview.Library) {
    val done = data.reading == "completed"
    val progress = data.progress ?: return
    if (!done && data.reading != "active") return
    val tone = if (done) ShadowTone.Green else ShadowTone.Blue
    Text(if (done) "已读完" else "在读 · ${(progress * 100).toInt()}%", color = tone.ink, style = MaterialTheme.typography.labelMedium)
    if (!done) ComparisonBar(progress, tone.accent)
}

@Composable internal fun ComparisonBar(fraction: Float, color: Color = ShadowTone.Blue.accent) {
    val shape = MaterialTheme.shapes.small
    Box(Modifier.fillMaxWidth().height(5.dp).background(MaterialTheme.colorScheme.surfaceVariant, shape)) {
        Spacer(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().background(color, shape))
    }
}
