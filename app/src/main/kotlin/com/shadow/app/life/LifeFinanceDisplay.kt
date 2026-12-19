package com.shadow.app.life

import com.shadow.app.ShadowEmptyState

import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import com.shadow.app.TrendNavigator
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import java.time.LocalDate
import java.time.YearMonth

import com.shadow.app.Mark
import com.shadow.app.MarkTile
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowFilterChip
import com.shadow.app.ShadowTone

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale
import org.json.JSONObject

/** Draw only a dimensionless ratio. The surrounding labels retain the original precision and units. */
internal fun valueFraction(value: BigDecimal?, total: BigDecimal?): Float? {
    if (value == null || total == null || value.signum() < 0 || total.signum() <= 0) return null
    return value.min(total).divide(total, 6, RoundingMode.HALF_UP).toFloat()
}

@Composable internal fun ValueBar(fraction: Float?, mark: Mark = Mark.Money, color: Color = mark.accent) {
    if (fraction == null) return
    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        color = color, trackColor = MaterialTheme.colorScheme.outlineVariant, strokeCap = androidx.compose.ui.graphics.StrokeCap.Round,
        drawStopIndicator = {})
}

internal fun ledgerTone(label: String?): ShadowTone? = when (label) {
    "支出", "支出原额", "确认摄入", "确认餐食" -> ShadowTone.Orange
    "退款", "预计退款", "订单", "购买订单" -> ShadowTone.Blue
    "收入", "已分摊到账" -> ShadowTone.Green
    "净支出", "商品金额", "待到账" -> ShadowTone.Gold
    "多到账" -> ShadowTone.Red
    else -> null
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ValueFacts(
    facts: List<Pair<String, String>>,
    valueColor: @Composable (String) -> Color? = { null }
) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((label, value) in facts) Column {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, color = valueColor(label) ?: MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"))
        }
    }
}

@Composable internal fun ValuePanel(label: String, value: String, mark: Mark = Mark.Money, body: @Composable ColumnScope.() -> Unit) {
    ShadowCard(padding = 16.dp) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, color = mark.ink, style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = "tnum"))
        body()
    }
}

@Composable internal fun ValueEntry(title: String, value: String, detail: String = "", fraction: Float? = null,
                                     warning: Boolean = false, mark: Mark = Mark.Money, measurements: List<Pair<String, String>> = emptyList(),
                                     warningLabel: String? = null, tone: ShadowTone? = null,
                                     open: (() -> Unit)? = null) {
    val valueTone = if (warning) ShadowTone.Orange else tone
    val content: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(value, style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                color = valueTone?.ink ?: mark.ink)
            ValueBar(fraction, mark, valueTone?.accent ?: mark.accent)
            com.shadow.app.MetricGrid(measurements, MaterialTheme.typography.titleMedium,
                itemColors = measurements.map { ledgerTone(it.first)?.ink })
            if (warningLabel != null) Surface(shape = MaterialTheme.shapes.small, color = ShadowTone.Gold.accent) {
                Text(warningLabel, Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelMedium, color = ShadowTone.Gold.onAccent)
            }
            if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    ShadowCard(onClick = open, padding = 0.dp) { content() }
}

private fun JSONObject.decimal(key: String) = reviewText(key)?.toBigDecimalOrNull()
internal fun budgetUsagePercent(used: BigDecimal, limit: BigDecimal) =
    used.movePointRight(2).divide(limit, 0, RoundingMode.HALF_UP).toPlainString() + "%"

private fun BigDecimal.shortValue() = stripTrailingZeros().toPlainString()

private fun ledgerCurrency(code: String): Currency? =
    runCatching { Currency.getInstance(code) }.getOrNull()?.takeIf { it.defaultFractionDigits >= 0 }

internal fun ledgerAmount(raw: String, code: String, symbol: Boolean = true): String {
    val amount = raw.toBigDecimalOrNull() ?: return raw
    val currency = ledgerCurrency(code) ?: return if (symbol && code.isNotBlank()) "${raw.decimalText()} $code" else raw.decimalText()
    val places = currency.defaultFractionDigits
    val text = NumberFormat.getNumberInstance(Locale.CHINA).apply {
        minimumFractionDigits = 0
        maximumFractionDigits = places
        roundingMode = RoundingMode.HALF_UP
    }.format(amount.abs())
    val prefix = if (!symbol) "" else when (code) {
        "CNY" -> "¥"
        "USD" -> "$"
        else -> currency.getSymbol(Locale.CHINA).takeUnless { it == code }.orEmpty()
    }
    val negative = amount.setScale(places, RoundingMode.HALF_UP).signum() < 0
    val suffix = if (symbol && prefix.isEmpty()) " $code" else ""
    return (if (negative) "−" else "") + prefix + text + suffix
}

internal fun budgetRemainingLabel(remaining: BigDecimal, currency: String): String {
    if (remaining.signum() >= 0) return "可用 ${ledgerAmount(remaining.toPlainString(), currency)}"
    val overage = remaining.abs()
    val places = ledgerCurrency(currency)?.defaultFractionDigits
    if (places != null && overage.setScale(places, RoundingMode.HALF_UP).signum() == 0) {
        val unit = BigDecimal.ONE.movePointLeft(places)
        return "超出预算不足 ${ledgerAmount(unit.toPlainString(), currency)}"
    }
    return "超出预算 ${ledgerAmount(overage.toPlainString(), currency)}"
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable internal fun LedgerOverview(body: JSONObject, period: YearMonth, selected: String?, selectCurrency: (String) -> Unit,
    daily: Boolean, selectDaily: (Boolean) -> Unit, openLedger: (LedgerFilter) -> Unit,
    tools: @Composable () -> Unit, navigation: @Composable () -> Unit) {
    val byCurrency = body.reviewRows("totals").associateBy { it.getString("currency") }
    val monthLabel = "${period.year} 年 ${period.monthValue} 月"
    val currency = selected?.takeIf { it in byCurrency } ?: byCurrency.keys.firstOrNull()
    val total = currency?.let(byCurrency::get)
    val days = body.reviewRows("days").filter { currency != null && it.reviewText("currency") == currency }.sortedBy { it.getString("on") }
    val categories = remember(body, total) { total?.let { ledgerCategories(body, it) } }
    val showModes = !categories?.rows.isNullOrEmpty() && days.isNotEmpty()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item("month") { Box(Modifier.padding(top = 20.dp)) { tools() } }
        if (currency == null || total == null) {
            item { ShadowEmptyState(Mark.Money, "${monthLabel}没有已确认的收支。") }
        } else {
            if (byCurrency.size > 1) item("currencies") { com.shadow.app.ShadowChipRow {
                for (code in byCurrency.keys) ShadowFilterChip(code == currency, { selectCurrency(code) }, label = { Text(code) })
            } }
            item("totals") {
                if (selected != null && selected != currency) DataCaption("${monthLabel}没有 $selected 收支，显示 $currency。")
                ValuePanel("${monthLabel}净支出 · $currency", ledgerAmount(total.getString("net_spending"), currency)) {
                    val facts = listOf("支出原额" to "gross_expense", "退款" to "refund", "收入" to "income", "净现金流" to "net_cashflow")
                    ValueFacts(facts.mapNotNull { (label, key) ->
                        total.reviewText(key)?.let { label to ledgerAmount(it, currency, symbol = false) }
                    }) { label -> ledgerTone(label)?.ink }
                    if (categories != null) LedgerExpenseSummary(categories,
                        openAll = { openLedger(LedgerFilter(period, currency, expensesOnly = true)) },
                        openCategory = { openLedger(LedgerFilter(period, currency, category = it)) })
                }
            }
        }
        item("navigation") { navigation() }
        if (currency == null || total == null) return@LazyColumn
        if (showModes) stickyHeader("breakdown") {
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)) {
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val style = MaterialTheme.typography.labelMedium
                        ShadowFilterChip(!daily, { selectDaily(false) }, label = { Text("分类支出", style = style) })
                        ShadowFilterChip(daily, { selectDaily(true) }, label = { Text("逐日净支出", style = style) })
                    }
                    Text(currency, Modifier.semantics { contentDescription = "账本币种 $currency" },
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorizontalDivider(thickness = .5.dp)
            }
        }
        if (days.isNotEmpty() && (daily || categories?.rows.isNullOrEmpty())) {
            if (!showModes) item { Text("逐日净支出 · $currency", style = MaterialTheme.typography.titleMedium) }
            item("calendar") { LedgerDayBreakdown(days, currency) { day -> openLedger(LedgerFilter(period, currency, day = day)) } }
        } else if (categories != null && categories.rows.isNotEmpty()) {
            if (!showModes) item { Text("分类支出 · $currency", style = MaterialTheme.typography.titleMedium) }
            items(categories.rows) { row ->
                LedgerCategoryRow(row, categories, currency) { openLedger(LedgerFilter(period, currency, category = row.key)) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun LedgerDayBreakdown(days: List<JSONObject>, currency: String, open: (LocalDate) -> Unit) {
    val byDate = days.associateBy { LocalDate.parse(it.getString("on")) }
    val latest = byDate.keys.max()
    var selected by rememberSaveable(currency, YearMonth.from(latest).toString()) { mutableStateOf(latest.toString()) }
    val date = LocalDate.parse(selected).takeIf { it in byDate } ?: latest
    val row = byDate.getValue(date)
    val peak = days.maxOf { it.getString("net_spending").toBigDecimal().abs() }
    val haptics = LocalHapticFeedback.current
    ShadowCard(padding = 14.dp) {
        val month = YearMonth.from(date)
        Text("${month.year} 年 ${month.monthValue} 月", style = MaterialTheme.typography.titleMedium)
        fun select(day: LocalDate) {
            if (day != date) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            selected = day.toString()
        }
        fun description(day: LocalDate, entry: JSONObject): String {
            val amount = entry.getString("net_spending").toBigDecimal()
            return "$day · ${ledgerNetLabel(amount)} ${amount.abs().stripTrailingZeros().toPlainString()} $currency"
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val scale = androidx.compose.ui.platform.LocalDensity.current.fontScale
            if (maxWidth / 7 < (21f * scale + 7f).dp) {
                val dates = byDate.keys.sorted()
                val index = dates.indexOf(date)
                val list = rememberLazyListState(index)
                LaunchedEffect(index, dates) {
                    val layout = list.layoutInfo
                    if (layout.visibleItemsInfo.none { it.index == index && it.offset >= 0 && it.offset + it.size <= layout.viewportEndOffset }) {
                        list.scrollToItem((index - 1).coerceAtLeast(0))
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LazyRow(Modifier.fillMaxWidth(), state = list, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(dates, key = { it.toString() }) { day ->
                            val entry = byDate.getValue(day)
                            val amount = entry.getString("net_spending").toBigDecimal()
                            val active = day == date
                            val ink = if (amount.signum() < 0) ShadowTone.Blue.accent else Mark.Money.accent
                            val background = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh
                            Column(Modifier.width(maxOf(54.dp, 34.dp * scale)).clip(MaterialTheme.shapes.small)
                                .background(background).selectable(active, role = Role.Button) { select(day) }
                                .semantics { contentDescription = description(day, entry) }
                                .padding(horizontal = 5.dp, vertical = 10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                Text(day.dayOfMonth.toString(), style = MaterialTheme.typography.labelMedium)
                                LedgerDayBar(amount.abs(), peak, ink)
                            }
                        }
                    }
                    TrendNavigator("记账日", index > 0, index < dates.lastIndex, { select(dates[index + it]) }) {
                        Text("${date.dayOfMonth}日", style = MaterialTheme.typography.titleMedium)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        LedgerLegendKey(Mark.Money.accent, "净支出")
                        LedgerLegendKey(ShadowTone.Blue.accent, "净退款")
                    }
                }
            } else Column {
                Row(Modifier.fillMaxWidth()) {
                    for (weekday in listOf("一","二","三","四","五","六","日")) Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        Text(weekday, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                val start = month.atDay(1).dayOfWeek.value - 1
                val weeks = (start + month.lengthOfMonth() + 6) / 7
                for (week in 0 until weeks) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    repeat(7) { weekday ->
                        val number = week * 7 + weekday - start + 1
                        if (number !in 1..month.lengthOfMonth()) Spacer(Modifier.weight(1f))
                        else {
                            val day = month.atDay(number)
                            val entry = byDate[day]
                            val amount = entry?.getString("net_spending")?.toBigDecimal()
                            val isSelected = day == date
                            val ink = if (amount != null && amount.signum() < 0) ShadowTone.Blue.accent else Mark.Money.accent
                            val shape = MaterialTheme.shapes.small
                            val modifier = if (entry == null) Modifier else Modifier.selectable(isSelected, role = Role.Button) { select(day) }
                                .semantics { contentDescription = description(day, entry) }
                            Column(Modifier.weight(1f).clip(shape).then(when {
                                isSelected -> Modifier.background(MaterialTheme.colorScheme.primaryContainer)
                                entry != null -> Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                else -> Modifier
                            }).then(modifier).heightIn(min = 44.dp).padding(3.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                                Text(number.toString(), style = MaterialTheme.typography.titleSmall, color = when {
                                    isSelected -> MaterialTheme.colorScheme.onPrimaryContainer
                                    entry != null -> MaterialTheme.colorScheme.onSurface
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                })
                                Box(Modifier.padding(horizontal = 4.dp)) { LedgerDayBar(amount?.abs(), peak, ink) }
                            }
                        }
                    }
                }
                FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    LedgerLegendKey(MaterialTheme.colorScheme.primaryContainer, "已选日期")
                    LedgerLegendKey(MaterialTheme.colorScheme.surfaceContainerHigh, "有收支记录")
                }
                DataCaption("琥珀短线表示净支出，蓝色表示净退款。短线越长，金额越大。")
            }
        }
        HorizontalDivider()
        val net = row.getString("net_spending")
        DataCaption(listOfNotNull(date.toString(), row.reviewText("entries")?.let { "$it 笔" }).joinToString(" · "))
        val amount = net.toBigDecimal()
        Text("${ledgerNetLabel(amount)} ${ledgerAmount(amount.abs().toPlainString(), currency)}",
            color = if (amount.signum() < 0) ShadowTone.Blue.ink else Mark.Money.ink,
            style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = "tnum"))
        TextButton(onClick = { open(date) }) { Text("查看当日收支明细") }
    }
}

@Composable private fun LedgerDayBar(amount: BigDecimal?, peak: BigDecimal, ink: Color) {
    val fraction = valueFraction(amount, peak) ?: 0f
    Box(Modifier.fillMaxWidth().height(4.dp), contentAlignment = Alignment.Center) {
        if (fraction > 0f) Spacer(Modifier.widthIn(min = 2.dp).fillMaxWidth(fraction).fillMaxHeight()
            .clip(MaterialTheme.shapes.small).background(ink))
    }
}

private fun ledgerNetLabel(amount: BigDecimal) = if (amount.signum() < 0) "净退款" else "净支出"

@Composable private fun LedgerLegendKey(color: androidx.compose.ui.graphics.Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Spacer(Modifier.size(12.dp).clip(MaterialTheme.shapes.small).background(color))
        DataCaption(label)
    }
}

internal enum class CardView(val label: String, val parameter: String) {
    All("全部", ""), Active("可使用", "&view=active"), Expiring("30 天内到期", "&view=expiring"), Inactive("已用完、过期或关闭", "&view=inactive")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun CardViewFilters(selected: CardView, change: (CardView) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CardView.entries.forEach { view ->
            ShadowFilterChip(view == selected, { change(view) }, { Text(view.label) })
        }
    }
}

internal fun expiryLabel(row: JSONObject, asOf: String?): String? {
    val expiry = row.reviewText("expires_on") ?: return null
    val date = "$expiry 到期"
    if (row.reviewText("balance_status") != "active" || asOf == null) return date
    val days = runCatching {
        val today = java.time.Instant.parse(asOf).atZone(java.time.ZoneId.of(row.getString("time_zone"))).toLocalDate()
        java.time.temporal.ChronoUnit.DAYS.between(today, java.time.LocalDate.parse(expiry))
    }.getOrNull() ?: return date
    return when (days) {
        0L -> "今天到期"
        in 1L..30L -> "$date · 剩 $days 天"
        else -> date
    }
}

internal fun recurringCadence(row: JSONObject): String {
    val cadence = row.reviewText("cadence")
    val every = row.reviewText("recurrence_rule")?.substringAfter(";INTERVAL=", "")?.substringBefore(';')?.toIntOrNull()
    if (cadence == "interval") return row.reviewText("interval_days")?.let { "每 $it 天" } ?: "按间隔"
    if (every == null || every == 1) return financeLabel(cadence)
    val unit = when (cadence) {
        "monthly" -> "个月"
        "yearly" -> "年"
        "weekly" -> "周"
        else -> "天"
    }
    return "每 $every $unit"
}

@Composable internal fun RecurringSummary(rows: List<JSONObject>) {
    if (rows.isEmpty()) return
    Text("当前全部启用计划 · 固定支出估算", style = MaterialTheme.typography.titleMedium)
    rows.forEach { row ->
        val code = row.getString("currency")
        val month = row.reviewText("monthly_equivalent")
        val year = row.reviewText("yearly_equivalent")
        ShadowCard(padding = 14.dp) {
            Text("$code · 启用 ${row.getInt("active_count")} 项")
            Text(if (month != null && year != null)
                "月均约 ${ledgerAmount(month, code, false)} · 年计约 ${ledgerAmount(year, code, false)}"
                else "暂无可折算的固定金额")
            DataCaption("月付 ${row.getInt("monthly_count")} · 年付 ${row.getInt("yearly_count")} · 其他频率 ${row.getInt("other_cadence_count")} · 金额未知 ${row.getInt("unknown_amount_count")}")
        }
    }
    DataCaption("仅折算已知金额的月付和年付计划。下方按所选月份显示明细。")
}

@Composable internal fun FinanceRecordValue(section: LifeFinanceSection, row: JSONObject, open: (() -> Unit)? = null, asOf: String? = null, period: YearMonth? = null) {
    val (title, caption) = financeCaption(section, row)
    when (section) {
        LifeFinanceSection.Budgets -> {
            val spent = row.getString("spent")
            val amount = row.getString("amount")
            val currency = row.getString("currency")
            val limit = amount.toBigDecimal()
            val used = spent.toBigDecimal()
            val remaining = limit - used
            val warning = remaining.signum() < 0
            val fraction = if (warning && limit.signum() == 0) 1f else valueFraction(used, limit)
            val tone = when {
                warning -> ShadowTone.Red
                fraction != null && fraction >= .8f -> ShadowTone.Gold
                else -> ShadowTone.Green
            }
            ShadowCard(onClick = open, padding = 14.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MarkTile(Mark.Money, 34.dp)
                    Column(Modifier.weight(1f)) {
                        Text(title, style = MaterialTheme.typography.titleMedium)
                        DataCaption(currency)
                    }
                    if (limit.signum() > 0) Text(budgetUsagePercent(used, limit), color = tone.ink,
                        style = MaterialTheme.typography.titleMedium)
                    if (open != null) Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.outline)
                }
                DataCaption(caption)
                Text(budgetRemainingLabel(remaining, currency), style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                    color = tone.ink)
                ValueBar(fraction, color = tone.accent)
                budgetPace(period, LocalDate.now(), limit, used, currency)?.let { DataCaption(it) }
            }
        }
        LifeFinanceSection.Cards -> ValueEntry(title, "剩余 ${row.getInt("remaining_units")} ${row.getString("unit_label")}",
            listOfNotNull("共 ${row.getInt("total_units")} ${row.getString("unit_label")}", financeLabel(row.reviewText("balance_status")),
                expiryLabel(row, asOf)).filter(String::isNotBlank).joinToString(" · "),
            valueFraction(row.decimal("remaining_units"),row.decimal("total_units")), open = open)
        LifeFinanceSection.Consumables -> ValueEntry(title, row.reviewText("remaining_quantity")?.let {
            "记录余量 ${it.decimalText()} " + (row.reviewText("quantity_label") ?: row.reviewText("quantity_unit").orEmpty())
        } ?: if(row.optString("usage_state")=="pending") "待开封" else financeLabel(row.reviewText("balance_status")).ifBlank { "余量未记录" },
            listOfNotNull(row.reviewText("remaining_quantity")?.let { financeLabel(row.reviewText("balance_status")) },supplyPercent(row),supplyDeadline(row))
                .filter(String::isNotBlank).joinToString(" · "), valueFraction(row.decimal("remaining_quantity"),row.decimal("initial_quantity")), open = open)
        LifeFinanceSection.Prices -> ValueEntry(title, row.reviewText("unit_price")?.let {
            "${it.decimalText()} ${row.getString("currency")}/${row.getString("base_unit")}"
        } ?: priceUnavailable(row), listOfNotNull(row.reviewText("merchant"),row.getString("occurred_on"),
            row.reviewText("raw_name")?.takeIf { it != title }, moneyLine(row, "line_amount")?.let { "行金额 $it" }).joinToString(" · "), open = open)
        LifeFinanceSection.Recurring -> ValueEntry(title, row.reviewText("amount")?.let {
            val code = row.reviewText("currency")
            listOfNotNull(ledgerAmount(it, code.orEmpty(), symbol = false), code).joinToString(" ")
        } ?: "金额未记录", listOfNotNull(recurringCadence(row), row.reviewText("next_due_on")?.let { "下次 $it" }, financeLabel(row.reviewText("state")))
            .filter(String::isNotBlank).joinToString(" · "), open = open)
        LifeFinanceSection.Wishes -> ValueEntry(title, row.reviewText("expected_amount")?.let {
            val code = row.reviewText("currency")
            "预计 " + listOfNotNull(ledgerAmount(it, code.orEmpty(), symbol = false), code).joinToString(" ")
        } ?: "预计金额未记录", listOfNotNull(financeLabel(row.reviewText("state")),
            row.reviewText("intended_on")?.let { date ->
                val days = LocalDate.parse(date).toEpochDay()-LocalDate.now().toEpochDay()
                val hint = when { row.reviewText("state")!="planned" -> ""; days<0 -> " · 已过 ${-days} 天";days==0L -> " · 就在今天";else -> " · 还有 $days 天" }
                "计划 $date$hint"
            } ?: "未定日期",
            row.optJSONObject("expense")?.let { "关联支出 ${moneyLine(it,"amount")} · ${it.getString("occurred_on")}" }
                ?: if(row.reviewText("linked_record_id")!=null)"原支出已不可用，请重新关联。" else null).filter(String::isNotBlank).joinToString(" · "), open = open)
        else -> ReviewRow(title, caption, open)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun FinanceRecordList(section: LifeFinanceSection, page: FinancePage, compare: ((String) -> Unit)? = null, open: (String) -> Unit) {
    var overOnly by rememberSaveable(section, page.period?.toString()) { mutableStateOf(false) }
    val budgetsOver = if (section == LifeFinanceSection.Budgets) page.rows.filter {
        it.getString("spent").toBigDecimal() > it.getString("amount").toBigDecimal()
    } else emptyList()
    if (section == LifeFinanceSection.Budgets && page.rows.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ShadowFilterChip(!overOnly, { overOnly = false }, { Text("全部 ${page.rows.size}") })
            ShadowFilterChip(overOnly, { overOnly = true }, { Text("超预算 ${budgetsOver.size}") })
        }
        if (overOnly && budgetsOver.isEmpty()) ShadowEmptyState(Mark.Money, "本月没有超预算的分类。")
    }
    var scope by rememberSaveable(section,page.period?.toString()) { mutableStateOf("all") }
    val plans = if (section == LifeFinanceSection.Occurrences) page.body.reviewRows("recurring_plans").associateBy { it.getString("id") } else emptyMap()
    val due = if (section == LifeFinanceSection.Occurrences) page.rows.associate { row ->
        row.getString("id") to occurrenceDue(row,plans[row.getString("plan_id")],page.body.reviewText("as_of"))
    } else emptyMap()
    val rowsToShow = when {
        section == LifeFinanceSection.Budgets && overOnly -> budgetsOver
        section == LifeFinanceSection.Occurrences -> page.rows.filter { row ->
            val group = due[row.getString("id")]?.group
            scope == "all" || scope == group || (scope == "open" && group == "overdue")
        }.sortedBy { it.getString("effective_due_on") }
        else -> page.rows
    }
    if (section == LifeFinanceSection.Occurrences && page.rows.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((key,label) in listOf("all" to "全部期次","open" to "仍需跟进（含逾期）","overdue" to "已逾期","closed" to "已处理或跳过")) {
                ShadowFilterChip(scope == key,{ scope = key },{ Text(label) })
            }
        }
        DataCaption("已加载 ${page.rows.size} 期 · 匹配 ${rowsToShow.size} 期")
        if (rowsToShow.isEmpty()) ShadowEmptyState(Mark.Money,"已加载的期次中没有符合条件的记录。")
    }
    val grouped = rowsToShow.groupBy { row -> when (section) {
        LifeFinanceSection.Recurring -> recurringCadence(row)
        LifeFinanceSection.Occurrences -> row.getString("effective_due_on")
        LifeFinanceSection.Wishes -> financeLabel(row.reviewText("state"))
        LifeFinanceSection.Prices -> priceGroupLabel(row)
        else -> ""
    } }
    for ((group, rows) in grouped) {
        if (group.isNotEmpty() && section != LifeFinanceSection.Prices) Text(group, style = MaterialTheme.typography.titleMedium)
        if (section == LifeFinanceSection.Prices) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(group, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (compare != null) TextButton(onClick = { compare(rows.first().getString("product")) }) { Text("比较同款") }
            }
            val values = rows.mapNotNull { it.decimal("unit_price") }
            if (values.size > 1) Text("本页可比单价 ${values.min().shortValue()} – ${values.max().shortValue()} ${rows.first().getString("currency")}/${rows.first().getString("base_unit")}",
                style = MaterialTheme.typography.bodySmall)
        }
        for (row in rows) {
            val openRow = { open(row.getString("id")) }
            if (section == LifeFinanceSection.Occurrences) {
                val (title, info) = financeCaption(section,row)
                val plan = plans[row.getString("plan_id")]
                val label = due[row.getString("id")]?.label
                ReviewRow(plan?.reviewText("title") ?: title, listOfNotNull(label,info).joinToString(" · "), openRow)
            } else FinanceRecordValue(section,row,openRow,page.body.reviewText("as_of"),page.period)
        }
    }
}
