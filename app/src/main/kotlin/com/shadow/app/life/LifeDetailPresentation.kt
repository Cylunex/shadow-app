package com.shadow.app.life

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

internal fun LazyListScope.dayDetailFacts(target: DayRecordTarget, detail: DayRecordDetail) {
    val primary = when (target.domain) {
        "money" -> setOf("金额", "实际支付", "总额")
        "health" -> healthValues
        "items" -> setOf("持有状态", "位置", "费用")
        "plans" -> setOf("状态", "截止日期")
        "travel" -> setOf("出发地", "目的地", "开始日期", "结束日期")
        "parts" -> setOf("使用量", "距前次（天）", "原件页码")
        else -> emptySet()
    }
    val (metrics, other) = detail.fields.partition { it.first in primary }
    if (metrics.isNotEmpty()) item { LifeMetricGrid(metrics) }
    val (lines, fields) = other.partition { target.kind == "purchase" && it.first == "商品" || target.kind == "project" && it.first == "里程碑" }
    if (lines.isNotEmpty()) {
        item { Text(lines.first().first, style = MaterialTheme.typography.titleMedium) }
        items(lines) { (_, value) ->
            SelectionContainer { Text(value, Modifier.fillMaxWidth().padding(vertical = 3.dp)) }
            HorizontalDivider()
        }
    }
    items(fields) { (label, value) ->
        if (label in setOf("备注", "内容", "批注", "说明", "目标", "计划目标")) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { DataCaption(label); SelectionContainer { Text(value) } }
        } else LabelValue(label, value)
    }
}

private fun String.evidenceHeading() = trim().substringBefore('（').substringBefore('(')

@Composable internal fun InvestmentEvidenceRow(scene: InvestmentScene, fields: List<Pair<String,String>>, index: Int) {
    val names = setOf("基金名称", "基金", "基金简称", "证券名称", "股票名称", "名称")
    val identity = fields.firstOrNull { it.first.evidenceHeading() in names }
    val featured = when (scene) {
        InvestmentScene.Funds -> setOf("持有金额", "持仓金额", "持有收益", "持仓收益", "持有收益率", "昨日收益")
        InvestmentScene.Positions -> setOf("市值", "参考市值", "持仓数量", "股票余额", "盈亏", "浮动盈亏")
        InvestmentScene.Watchlist -> setOf("单位净值", "最新净值", "净值", "日涨幅", "日涨跌幅", "涨跌幅")
        InvestmentScene.Trades -> setOf("买卖方向", "方向", "操作", "成交价", "成交价格", "成交数量", "成交股数", "成交金额")
    }
    val (main, details) = fields.filter { it !== identity }.partition { it.first.evidenceHeading() in featured }
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DataCaption("第 ${index + 1} 行")
            identity?.let { (label, name) -> DataCaption(label); Text(name, style = MaterialTheme.typography.titleLarge) }
            LifeMetricGrid(main)
            details.forEach { (label,value) -> LabelValue(label,value) }
        }
    }
}
