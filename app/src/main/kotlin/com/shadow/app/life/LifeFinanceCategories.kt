package com.shadow.app.life

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowTone
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode

private val categoryTones = listOf(ShadowTone.Gold, ShadowTone.Cyan, ShadowTone.Purple)

internal data class LedgerCategory(val key: String, val amount: BigDecimal, val tone: ShadowTone) {
    val title get() = key.ifBlank { "未分类" }
}

internal data class LedgerCategories(
    val rows: List<LedgerCategory>,
    val gross: BigDecimal?,
    val complete: Boolean
) {
    // Use the reported gross, never net spending or the sum of an incomplete list.
    fun share(amount: BigDecimal): String? {
        if (gross == null || amount.signum() <= 0 || amount > gross) return null
        val percent = amount.movePointRight(2).divide(gross, 1, RoundingMode.HALF_UP)
        return when {
            percent.signum() == 0 -> "<0.1%"
            percent >= BigDecimal("100") && amount < gross -> ">99.9%"
            else -> percent.stripTrailingZeros().toPlainString() + "%"
        }
    }
}

internal fun ledgerCategories(body: JSONObject, total: JSONObject): LedgerCategories {
    val currency = total.getString("currency")
    val gross = total.reviewText("gross_expense")?.toBigDecimalOrNull()
    val rows = body.reviewRows("categories").mapNotNull { row ->
        if (row.reviewText("currency") != currency) return@mapNotNull null
        val amount = row.reviewText("gross_expense")?.toBigDecimalOrNull() ?: return@mapNotNull null
        if (amount.signum() <= 0) return@mapNotNull null
        row.reviewText("category").orEmpty() to amount
    }.sortedByDescending { it.second }.mapIndexed { index, (key, amount) ->
        LedgerCategory(key, amount, categoryTones.getOrNull(index) ?: ShadowTone.Neutral)
    }
    val sum = rows.sumOf { it.amount }
    return LedgerCategories(rows, gross?.takeIf { it >= sum }, gross != null && gross.signum() > 0 && gross.compareTo(sum) == 0)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun LedgerExpenseSummary(
    categories: LedgerCategories,
    openAll: () -> Unit,
    openCategory: (String) -> Unit
) {
    val gross = categories.gross ?: return
    if (gross.signum() <= 0) return
    val top = categories.rows.take(categoryTones.size)
    val remainder = gross - top.sumOf { it.amount }
    val showComposition = categories.complete && categories.rows.size > 1
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(thickness = .5.dp)
        Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
            .clickable(role = Role.Button, onClickLabel = "查看本月全部支出", onClick = openAll)
            .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (showComposition) "支出占比" else "支出明细", Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall)
            Text("全部支出", style = MaterialTheme.typography.labelLarge, color = colors.primary)
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(18.dp), tint = colors.primary)
        }
        if (!showComposition) return@Column
        Row(Modifier.fillMaxWidth().height(9.dp).clip(CircleShape), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            for (category in top) {
                val share = valueFraction(category.amount, gross) ?: continue
                if (share > 0f) Spacer(Modifier.weight(share).fillMaxHeight().background(category.tone.accent))
            }
            val tail = valueFraction(remainder, gross) ?: 0f
            if (tail > 0f) Spacer(Modifier.weight(tail).fillMaxHeight().background(colors.onSurfaceVariant))
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (category in top) {
                Row(Modifier.clip(MaterialTheme.shapes.small)
                    .clickable(role = Role.Button, onClickLabel = "查看${category.title}支出") { openCategory(category.key) }
                    .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Spacer(Modifier.size(7.dp).background(category.tone.accent, CircleShape))
                    Text(category.title, Modifier.widthIn(max = 100.dp), style = MaterialTheme.typography.labelMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(categories.share(category.amount).orEmpty(), style = MaterialTheme.typography.labelLarge,
                        color = category.tone.ink)
                }
            }
            if (remainder.signum() > 0) Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Spacer(Modifier.size(7.dp).background(colors.onSurfaceVariant, CircleShape))
                DataCaption("其余 ${categories.share(remainder)}")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun LedgerCategoryRow(category: LedgerCategory, categories: LedgerCategories, currency: String, open: () -> Unit) {
    val share = categories.share(category.amount)
    ShadowCard(onClick = open, onClickLabel = "查看${category.title}支出", padding = 14.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(category.title, Modifier.padding(end = 8.dp), style = MaterialTheme.typography.titleMedium)
                Text(ledgerAmount(category.amount.toPlainString(), currency),
                    style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"))
            }
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (share != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.weight(1f)) { ValueBar(valueFraction(category.amount, categories.gross), color = category.tone.accent) }
            Text(share, style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"), color = category.tone.ink)
        }
    }
}
