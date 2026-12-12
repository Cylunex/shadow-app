package com.shadow.app.life

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowTone
import org.json.JSONObject

internal fun purchasePricePath(id: String?, term: String, exact: Boolean, limit: Int): String =
    "/api/life/purchase-prices?limit=$limit" + when {
        id != null -> "&item_id=${reviewId(id)}"
        term.isBlank() -> ""
        exact -> "&product=${Uri.encode(term)}"
        else -> "&query=${Uri.encode(term)}"
    }

internal fun priceBasisLabel(row: JSONObject) = when (row.reviewText("price_basis")) {
    "listed" -> "标价扣减后"
    "paid" -> "实付行价"
    else -> null
}

internal fun priceGroupLabel(row: JSONObject) = listOfNotNull(row.getString("product"),
    row.reviewText("currency"), row.reviewText("base_unit"), priceBasisLabel(row)).joinToString(" · ")

internal fun priceUnavailable(row: JSONObject) = when (row.reviewText("unavailable_reason")) {
    "unallocated_refund" -> "退款尚未分摊到商品行"
    "zero_net" -> "扣减后单价为零"
    "missing_spec" -> "缺少包装规格"
    "missing_line_amount" -> "缺少单行金额"
    "free_item" -> "免费商品"
    "deductions_exceed_amount" -> "扣减超过行金额"
    else -> "尚不可比"
}

internal fun amountChange(current: String?, prior: String?): String? {
    val delta = (current?.toBigDecimalOrNull() ?: return null) - (prior?.toBigDecimalOrNull() ?: return null)
    return (if (delta.signum() > 0) "+" else "") + delta.stripTrailingZeros().toPlainString()
}

@Composable internal fun PriceCoverage(coverage: JSONObject) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    ShadowCard(onClick = { expanded = !expanded }, padding = 14.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("全部购买记录", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Text("可比 ${coverage.getInt("comparable")} / ${coverage.getInt("total")} 行", color = ShadowTone.Blue.ink)
        }
        ValueBar(valueFraction(coverage.getString("comparable").toBigDecimal(), coverage.getString("total").toBigDecimal()),
            color = ShadowTone.Blue.accent)
        if (expanded) {
            ValueFacts(listOfNotNull(coverage.reviewText("identified")?.let { "已识别名称" to "$it 行" },
                coverage.reviewText("convertible")?.let { "可换算规格" to "$it 行" },
                coverage.reviewText("qualified")?.let { "可比且购买三次以上" to "$it 种" }))
            DataCaption("按同款名称、原币种、单位和计价方式分别比较。")
        } else DataCaption("点开查看商品覆盖情况")
    }
}

@Composable internal fun PurchaseComparisons(body: JSONObject, product: String, source: (DayRecordTarget) -> Unit) {
    val groups = body.reviewRows("comparisons").filter { it.reviewText("product") == product }
    if (groups.isEmpty()) {
        DataCaption(if (body.isNull("comparisons")) "当前服务未提供历史对照。" else "暂无可比单价，请核对购买行的金额和规格。")
        return
    }
    for (group in groups) {
        val latest = group.getJSONObject("latest")
        val lowest = group.getJSONObject("lowest")
        val median = group.reviewText("prior_median")?.decimalText()
        val delta = amountChange(latest.reviewText("unit_price"), median)
        val basis = priceBasisLabel(group) ?: "计价方式未记录"
        val unit = "${group.getString("currency")}/${group.getString("base_unit")}"
        val prices = listOfNotNull(latest.reviewText("unit_price"), lowest.reviewText("unit_price"), median)
        val maximum = prices.mapNotNull(String::toBigDecimalOrNull).maxOrNull()
        ShadowCard(padding = 16.dp) {
            Text(product, style = MaterialTheme.typography.titleLarge)
            DataCaption("$unit · $basis · ${group.getInt("purchases")} 笔可比订单")
            @Composable fun sample(label: String, price: String?, tone: ShadowTone, order: JSONObject? = null) {
                val action = if (order != null) Modifier.clickable(role = Role.Button, onClickLabel = "查看${label}原单") {
                    source(DayRecordTarget("money", "purchase", order.getString("record_id"), null))
                } else Modifier
                Column(Modifier.fillMaxWidth().then(action)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Text(price?.decimalText() ?: "暂无对照", color = tone.ink, style = MaterialTheme.typography.titleLarge)
                        if (order != null) Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null,
                            Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    ValueBar(valueFraction(price?.toBigDecimalOrNull(), maximum), color = tone.accent)
                    order?.let { DataCaption("${it.getString("occurred_on")} · ${it.reviewText("merchant") ?: "未记门店"}") }
                }
            }
            sample("最近价", latest.reviewText("unit_price"), ShadowTone.Gold, latest)
            sample("历史最低", lowest.reviewText("unit_price"), ShadowTone.Green, lowest)
            sample("更早 ${group.getInt("prior_purchases")} 单中位价", median, ShadowTone.Blue)
            if (delta != null) Text(if (delta == "0") "最近价与中位价相同" else "最近价较中位价 $delta $unit",
                color = when (delta.first()) {
                    '+' -> ShadowTone.Orange.ink
                    '-' -> ShadowTone.Green.ink
                    else -> MaterialTheme.colorScheme.onSurface
                }, style = MaterialTheme.typography.titleSmall)
        }
    }
    DataCaption("同一订单按总量折算。最近一天仅展示一单，该日全部订单不计入中位价。点价格可看原单。")
}
