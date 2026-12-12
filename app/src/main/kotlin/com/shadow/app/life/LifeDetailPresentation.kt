package com.shadow.app.life

import com.shadow.app.investmentDirectionColor

import com.shadow.app.recordAmountText

import com.shadow.app.ShadowCard
import com.shadow.app.Mark
import androidx.compose.foundation.BorderStroke

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.shadow.life.InvestmentScene

@Composable internal fun LabelValue(label: String, value: String) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 260.dp || LocalDensity.current.fontScale > 1.4f) {
            Column { DataCaption(label); SelectionContainer { Text(value) } }
        } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.weight(0.35f)) { DataCaption(label) }
            Box(Modifier.weight(0.65f)) { SelectionContainer { Text(value) } }
        }
    }
}

private val healthValues = setOf("测量值", "步数", "总时长（分钟）", "活动分钟数", "运动时长（分钟）", "距离（公里）",
    "活动热量（千卡）", "运动热量（千卡）", "情绪评分", "精力评分", "睡眠质量", "完成次数")

internal fun LazyListScope.dayDetailFacts(target: DayRecordTarget, detail: DayRecordDetail, settings: HomeHealthSettings? = null,
    price: ((String) -> Unit)? = null, open: (DayRecordTarget) -> Unit) {
    val fields = detail.fields.toMutableList()
    val mark = lifeDomainMark(target.domain)
    fun take(label: String) = fields.firstOrNull { it.first == label }?.also(fields::remove)?.second
    val money = if (target.kind == "purchase") take("总额")?.let { "购买总额" to it } else take("金额")?.let { "金额" to it }
    val lead = when (target.kind) {
        "observation", "measurement" -> take("测量值")
        "daily_activity" -> take("步数")?.let { "$it 步" }
        "sleep_session" -> durationLabel(take("总时长（分钟）"))?.let { "记录时段 $it" }
        "habit_log" -> take("完成次数")?.let { "$it 次" }
        "service_card_use" -> take("使用量")
        else -> null
    }
    val headline = detail.healthReadings[if (target.kind == "daily_activity") "步数" else "测量值"]
    val status = headline?.status(settings)
    val stamp = listOfNotNull(take("类型"), take("交易时间") ?: take("交易日期"),
        take("购买时间") ?: take("购买日期"), take("记录时间") ?: take("记录日期"), take("起床日期")?.let { "起床日 $it" })
    item {
        ShadowCard {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                com.shadow.app.MarkTile(mark, 40.dp)
                Column(Modifier.weight(1f)) {
                    DataCaption(recordKindTitle(target.kind) ?: "生活记录")
                    Text(if (target.kind == "activity_capture" && androidPackage.matches(detail.title)) lifeApplicationName(detail.title)
                        else detail.title, style = MaterialTheme.typography.headlineSmall)
                }
            }
            if (money != null) com.shadow.app.RecordAmount(money.first, money.second, mark)
            if (lead != null) Text(headline?.display(settings, lead) ?: lead, style = MaterialTheme.typography.headlineLarge.copy(fontFeatureSettings = "tnum"),
                color = status?.ink ?: MaterialTheme.colorScheme.onSurface)
            if (lead != null && status != null) {
                HealthStatusTag(status)
                settings?.reference(headline.metric)?.let { DataCaption(it.description()) }
            }
            if (stamp.isNotEmpty()) DataCaption(stamp.joinToString(" · "))
        }
    }
    if (detail.goods.isNotEmpty()) {
        item {
            ShadowCard(padding = 16.dp) {
                Text("商品明细 · ${detail.goods.size} 项", style = MaterialTheme.typography.titleMedium)
                detail.goods.forEachIndexed { index, line ->
                    if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ReceiptLine(line)
                    if (price != null && line.id != null) TextButton(onClick = { price(line.id) }) { Text("查看常购价") }
                }
            }
        }
    }
    if (detail.observations.isNotEmpty()) {
        item { Text("同次测量 · 其他 ${detail.observations.size} 项指标", style = MaterialTheme.typography.titleMedium) }
        items(detail.observations.chunked(2)) { band ->
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val tiles: @Composable (RelatedReading, Modifier) -> Unit = { reading, modifier ->
                    val targetReading = reading.id?.let { DayRecordTarget("health", "observation", it, null) }?.takeIf { it.path != null }
                    ShadowCard(modifier, padding = 12.dp, onClick = targetReading?.let { { open(it) } }) {
                        DataCaption(reading.label)
                        val grade = reading.reading?.status(settings)
                        SelectionContainer { Text(reading.reading?.display(settings, reading.value) ?: reading.value, style = MaterialTheme.typography.titleLarge,
                            color = grade?.ink ?: MaterialTheme.colorScheme.onSurface) }
                        if (grade != null) HealthStatusTag(grade)
                        if (reading.automatic) DataCaption("自动填入")
                    }
                }
                if (maxWidth < 285.dp || LocalDensity.current.fontScale > 1.35f) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { band.forEach { tiles(it, Modifier.fillMaxWidth()) } }
                } else Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    band.forEach { tiles(it, Modifier.weight(1f).fillMaxHeight()) }
                    if (band.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
    if (target.domain == "travel") {
        val stations = listOfNotNull(take("出发地")?.let { "出发" to it }, take("目的地")?.let { "到达" to it })
        if (stations.isNotEmpty()) item { ShadowCard {
            stations.forEach { (direction, place) -> DataCaption(direction); Text(place, style = MaterialTheme.typography.titleLarge) }
        } }
    }
    val primary = when (target.domain) {
        "money" -> setOf("实际支付")
        "health" -> healthValues
        "items" -> setOf("持有状态", "位置", "费用")
        "plans" -> setOf("状态", "截止日期")
        "travel" -> setOf("开始日期", "结束日期")
        "parts" -> setOf("距前次（天）", "原件页码")
        else -> emptySet()
    }
    val (metrics, other) = fields.partition { it.first in primary }
    if (metrics.isNotEmpty()) item {
        val grades = metrics.map { detail.healthReadings[it.first]?.status(settings) }
        LifeMetricGrid(metrics.mapIndexed { index, (label, value) ->
            listOfNotNull(label, grades[index]?.label).joinToString(" · ") to value
        }, itemColors = grades.map { it?.ink })
    }
    val (milestones, remaining) = other.partition { target.kind == "project" && it.first == "里程碑" }
    if (milestones.isNotEmpty()) {
        item { Text("里程碑", style = MaterialTheme.typography.titleMedium) }
        items(milestones) { (_, value) -> SelectionContainer { Text(value) }; HorizontalDivider(Modifier.padding(top = 6.dp)) }
    }
    items(remaining) { (label, value) ->
        if (label in setOf("备注", "内容", "批注", "说明", "目标", "计划目标")) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { DataCaption(label); SelectionContainer { Text(value) } }
        } else LabelValue(label, if (label == "应用") lifeApplicationName(value) else value)
    }
}

@Composable private fun ReceiptLine(line: PurchasedLine) {
    val amount = line.amount?.let { recordAmountText(it, null) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val amountWidth = maxWidth * .55f
        val amountStyle = MaterialTheme.typography.titleMedium.copy(color = Mark.Money.ink, fontFeatureSettings = "tnum")
        val name: @Composable () -> Unit = {
            SelectionContainer { Text(line.name, style = MaterialTheme.typography.titleSmall) }
            line.quantity?.let { DataCaption(it) }
        }
        if (maxWidth < 250.dp || LocalDensity.current.fontScale > 1.35f) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                name()
                amount?.let { SelectionContainer { Text(it, style = amountStyle) } }
            }
        } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) { name() }
            amount?.let {
                Box(Modifier.widthIn(max = amountWidth)) {
                    SelectionContainer { Text(it, style = amountStyle) }
                }
            }
        }
    }
}

private fun String.evidenceHeading() = trim().substringBefore('（').substringBefore('(')

@Composable internal fun InvestmentEvidenceRow(scene: InvestmentScene, fields: List<Pair<String,String>>, index: Int) {
    val names = setOf("基金名称", "基金", "基金简称", "证券名称", "股票名称", "名称")
    val identity = fields.firstOrNull { it.first.evidenceHeading() in names }
    val code = fields.firstOrNull { it.first.evidenceHeading() in setOf("基金代码", "证券代码", "股票代码", "代码") }
    val side = if (scene == InvestmentScene.Trades) fields.firstOrNull {
        it.first.evidenceHeading() in setOf("买卖方向", "方向", "操作")
    } else null
    val featured = when (scene) {
        InvestmentScene.Funds -> setOf("持有金额", "持仓金额", "持有收益", "持仓收益", "持有收益率", "昨日收益")
        InvestmentScene.Positions -> setOf("市值", "参考市值", "持仓数量", "股票余额", "盈亏", "浮动盈亏")
        InvestmentScene.Watchlist -> setOf("单位净值", "最新净值", "净值", "日涨幅", "日涨跌幅", "涨跌幅")
        InvestmentScene.Trades -> setOf("买卖方向", "方向", "操作", "成交价", "成交价格", "成交数量", "成交股数", "成交金额")
    }
    val (main, details) = fields.filter { it !== identity && it !== code && it !== side }.partition { it.first.evidenceHeading() in featured }
    ShadowCard(padding = 0.dp) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { DataCaption("第 ${index + 1} 行") }
                side?.let { (label, value) ->
                    DataCaption(label)
                    val ink = investmentDirectionColor(when (value) { "买入" -> 1; "卖出" -> -1; else -> null })
                    Surface(border = BorderStroke(1.dp, ink), contentColor = ink, shape = MaterialTheme.shapes.small) {
                        Text(value, Modifier.padding(horizontal = 9.dp, vertical = 3.dp), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                identity?.let { (label, value) -> Column { DataCaption(label); Text(value, style = MaterialTheme.typography.titleLarge) } }
                code?.let { (label, value) -> Column { DataCaption(label); Text(value, style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum")) } }
            }
            LifeMetricGrid(main)
            details.forEach { (label,value) -> LabelValue(label,value) }
        }
    }
}
