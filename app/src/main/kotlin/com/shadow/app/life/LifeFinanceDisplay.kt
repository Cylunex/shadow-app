package com.shadow.app.life

import com.shadow.app.Mark
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowFilterChip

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

@Composable internal fun ValueBar(fraction: Float?, mark: Mark = Mark.Money, warning: Boolean = false) {
    if (fraction == null) return
    val ink = if (warning) MaterialTheme.colorScheme.error else mark.ink
    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        color = ink, trackColor = if (warning) MaterialTheme.colorScheme.errorContainer else mark.wash, strokeCap = androidx.compose.ui.graphics.StrokeCap.Round,
        drawStopIndicator = {})
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ValueFacts(facts: List<Pair<String,String>>) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((label, value) in facts) Column {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable internal fun ValuePanel(label: String, value: String, mark: Mark = Mark.Money, body: @Composable ColumnScope.() -> Unit) {
    ShadowCard(padding = 16.dp) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = mark.ink)
        Text(value, style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = "tnum"))
        body()
    }
}

@Composable internal fun ValueEntry(title: String, value: String, detail: String = "", fraction: Float? = null,
                                     warning: Boolean = false, mark: Mark = Mark.Money, measurements: List<Pair<String, String>> = emptyList(),
                                     open: (() -> Unit)? = null) {
    val content: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(value, style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                color = if (warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            ValueBar(fraction, mark, warning)
            com.shadow.app.MetricGrid(measurements, MaterialTheme.typography.titleMedium)
            if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    ShadowCard(onClick = open, padding = 0.dp) { content() }
}

private fun JSONObject.decimal(key: String) = reviewText(key)?.toBigDecimalOrNull()
private fun BigDecimal.shortValue() = stripTrailingZeros().toPlainString()

internal fun ledgerAmount(raw: String, code: String, symbol: Boolean = true): String {
    val amount = raw.toBigDecimalOrNull() ?: return raw
    val currency = runCatching { Currency.getInstance(code) }.getOrNull()
    val places = currency?.defaultFractionDigits?.takeIf { it >= 0 } ?: return raw
    val text = NumberFormat.getNumberInstance(Locale.CHINA).apply {
        minimumFractionDigits = places
        maximumFractionDigits = places
        roundingMode = RoundingMode.HALF_UP
    }.format(amount.abs())
    val prefix = if (!symbol) "" else when (code) {
        "CNY" -> "¥"
        "USD" -> "$"
        else -> currency.getSymbol(Locale.CHINA).takeUnless { it == code }.orEmpty()
    }
    val negative = amount.setScale(places, RoundingMode.HALF_UP).signum() < 0
    return (if (negative) "−" else "") + prefix + text
}

@Composable internal fun LedgerOverview(body: JSONObject, navigation: @Composable () -> Unit) {
    val totals = body.reviewRows("totals")
    if (totals.isEmpty()) Text("本月没有已确认的收支。")
    for (total in totals) {
        val currency = total.getString("currency")
        ValuePanel("本月净支出 · $currency", ledgerAmount(total.getString("net_spending"), currency)) {
            ValueFacts(listOf("支出原额" to ledgerAmount(total.getString("gross_expense"), currency, symbol = false), "退款" to ledgerAmount(total.getString("refund"), currency, symbol = false),
                "收入" to ledgerAmount(total.getString("income"), currency, symbol = false)) + listOfNotNull(total.reviewText("net_cashflow")?.let { "净现金流" to ledgerAmount(it, currency, symbol = false) }))
        }
    }
    navigation()
    val days = body.reviewRows("days")
    val categories = body.reviewRows("categories")
    var daily by rememberSaveable { mutableStateOf(false) }
    if (categories.isNotEmpty() && days.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ShadowFilterChip(!daily,{ daily = false },label = { Text("分类支出") })
        ShadowFilterChip(daily,{ daily = true },label = { Text("逐日净支出") })
    }
    for (total in totals) {
        val currency = total.getString("currency")
        if (days.isNotEmpty() && (daily || categories.isEmpty())) {
            val matched = days.filter { it.reviewText("currency") == currency }.sortedBy { it.getString("on") }
            if (matched.isNotEmpty()) Text("逐日净支出 · $currency", style = MaterialTheme.typography.titleMedium)
            val maximum = matched.mapNotNull { it.decimal("net_spending") }.maxOrNull()
            for (row in matched) {
                val amount = row.getString("net_spending")
                ValueEntry(row.getString("on"), ledgerAmount(amount, currency), listOfNotNull(row.reviewText("entries")?.let { "$it 笔记录" },
                    "退款超过支出".takeIf { amount.toBigDecimal().signum() < 0 }).joinToString(" · "), valueFraction(amount.toBigDecimal(), maximum))
            }
        } else {
            val matched = categories.filter { it.reviewText("currency") == currency }.sortedByDescending { it.decimal("gross_expense") }
            if (matched.isNotEmpty()) Text("分类支出 · $currency", style = MaterialTheme.typography.titleMedium)
            for (row in matched) ValueEntry(row.reviewText("category") ?: "未分类", ledgerAmount(row.getString("gross_expense"), currency),
                fraction = valueFraction(row.decimal("gross_expense"), total.decimal("gross_expense")))
        }
    }
}

@Composable internal fun FinanceRecordValue(section: LifeFinanceSection, row: JSONObject, open: (() -> Unit)? = null) {
    val (title, caption) = financeCaption(section, row)
    when (section) {
        LifeFinanceSection.Budgets -> {
            val spent = row.getString("spent")
            val amount = row.getString("amount")
            val currency = row.getString("currency")
            val remaining = amount.toBigDecimal() - spent.toBigDecimal()
            val label = if (remaining.signum() >= 0) "可用" else "超出预算"
            val fraction = valueFraction(spent.toBigDecimal(), amount.toBigDecimal())
            ValueEntry(title, "$label ${ledgerAmount(remaining.abs().toPlainString(), currency)}", "已用 $spent / $amount $currency",
                fraction, warning = remaining.signum() < 0, mark = if (fraction != null && fraction >= .8f) Mark.Money else Mark.Health,
                open = open)
        }
        LifeFinanceSection.Cards -> ValueEntry(title, "剩余 ${row.getInt("remaining_units")} ${row.getString("unit_label")}",
            listOfNotNull("共 ${row.getInt("total_units")} ${row.getString("unit_label")}", financeLabel(row.reviewText("balance_status")),
                row.reviewText("expires_on")?.let { "$it 到期" }).filter(String::isNotBlank).joinToString(" · "),
            valueFraction(row.decimal("remaining_units"),row.decimal("total_units")), open = open)
        LifeFinanceSection.Consumables -> ValueEntry(title, row.reviewText("remaining_quantity")?.let {
            "记录余量 $it " + (row.reviewText("quantity_label") ?: row.reviewText("quantity_unit").orEmpty())
        } ?: financeLabel(row.reviewText("balance_status")).ifBlank { "余量未记录" },
            listOfNotNull(financeLabel(row.reviewText("balance_status")),row.reviewText("projected_depletion_on")?.let { "预计用尽 $it" })
                .filter(String::isNotBlank).joinToString(" · "), valueFraction(row.decimal("remaining_quantity"),row.decimal("initial_quantity")), open = open)
        LifeFinanceSection.Prices -> ValueEntry(title, row.reviewText("unit_price")?.let {
            "$it ${row.getString("currency")}/${row.getString("base_unit")}"
        } ?: "尚不可比", listOfNotNull(row.reviewText("merchant"),row.getString("occurred_on")).joinToString(" · "), open = open)
        else -> ReviewRow(title, caption, open)
    }
}

@Composable internal fun FinanceRecordList(section: LifeFinanceSection, page: FinancePage, open: (String) -> Unit) {
    val grouped = page.rows.groupBy { row -> when (section) {
        LifeFinanceSection.Recurring -> financeLabel(row.reviewText("cadence"))
        LifeFinanceSection.Occurrences -> row.getString("effective_due_on")
        LifeFinanceSection.Wishes -> financeLabel(row.reviewText("state"))
        LifeFinanceSection.Prices -> listOfNotNull(row.getString("product"),row.reviewText("currency"),row.reviewText("base_unit")).joinToString(" · ")
        else -> ""
    } }
    for ((group, rows) in grouped) {
        if (group.isNotEmpty()) Text(group, style = MaterialTheme.typography.titleMedium)
        if (section == LifeFinanceSection.Prices) {
            val values = rows.mapNotNull { it.decimal("unit_price") }
            if (values.size > 1) Text("本页可比单价 ${values.min().shortValue()} – ${values.max().shortValue()} ${rows.first().getString("currency")}/${rows.first().getString("base_unit")}",
                style = MaterialTheme.typography.bodySmall)
        }
        for (row in rows) {
            val openRow = { open(row.getString("id")) }
            if (section == LifeFinanceSection.Occurrences) {
                val (title, info) = financeCaption(section,row)
                val plan = page.body.reviewRows("recurring_plans").find { it.getString("id") == row.getString("plan_id") }
                ReviewRow(plan?.reviewText("title") ?: title, info, openRow)
            } else FinanceRecordValue(section,row,openRow)
        }
    }
}
