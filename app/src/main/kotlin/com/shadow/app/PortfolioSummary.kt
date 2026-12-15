package com.shadow.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shadow.app.life.DataCaption

/** Shared by the home card and the investment module. Each daily result retains its own trading date. */
@Composable internal fun PortfolioSummary(summary: CombinedAssetSummary, open: (String) -> Unit) {
    val allocation = remember(summary) { AssetAllocation(summary) }
    val colors = MaterialTheme.colorScheme
    val largeText = LocalDensity.current.fontScale > 1.14f
    ShadowCard(padding = 16.dp) {
        Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
            .clickable(role = Role.Button, onClickLabel = "打开投资组合") { open("overview") },
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MarkIcon(Mark.Investment, Modifier.size(19.dp))
                Text(summary.label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                if (!largeText) DataCaption("投资组合")
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val value = summary.value?.let { yuanText(it.investmentAmount()) }
                Text(value?.let { amountWithFraction(it) } ?: androidx.compose.ui.text.AnnotatedString("待核对"),
                    Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.headlineMedium.copy(
                        fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
                    autoSize = TextAutoSize.StepBased(16.sp, 28.sp), maxLines = 1)
                Text(allocation.note, Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.labelSmall,
                    color = if (summary.total == null) ShadowTone.Gold.ink else colors.onSurfaceVariant)
            }
        }
        AssetBar(allocation)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val stacked = maxWidth < 306.dp || largeText
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                allocation.assets.forEachIndexed { index, (kind, label) ->
                    val row = summary.rows[kind]
                    val amount = row?.folioNumber("amount")
                    val pnl = row.assetChange()
                    val missing = if (kind == "cash" && row?.folioText("reason") == "missing") "未记录" else "待核对"
                    val size = if (stacked) Modifier.fillMaxWidth() else Modifier.weight(1f)
                    val action = if (kind == "cash") "查看现金余额" else "查看${label}持仓"
                    Column(size.clip(MaterialTheme.shapes.small)
                        .clickable(role = Role.Button, onClickLabel = action) { open(kind) }
                        .heightIn(min = 48.dp).padding(vertical = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(7.dp).background(allocation.tones[index].accent, CircleShape))
                                Spacer(Modifier.width(5.dp))
                                Text(label, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                            }
                            val money = amount?.let { if (stacked) it.investmentAmount() else it.compactInvestmentAmount() }
                            Text(money?.let(::yuanText) ?: missing, if (stacked) Modifier else Modifier.fillMaxWidth().padding(top = 3.dp),
                                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                                autoSize = TextAutoSize.StepBased(12.sp, 16.sp), maxLines = 1)
                        }
                        if (pnl != null) {
                            Text(pnl.date + pnl.coverage, style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant, autoSize = TextAutoSize.StepBased(10.sp, 12.sp), maxLines = 1)
                            val change = if (stacked) pnl.amount.signedInvestmentAmount() else pnl.amount.compactInvestmentAmount(signed = true)
                            Text("${pnl.metric} $change 元", style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                color = investmentChangeColor(pnl.amount))
                        } else if (amount != null) {
                            val date = shortDay(row.folioText("as_of_to"))
                            Text(date ?: "日期未提供", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}
