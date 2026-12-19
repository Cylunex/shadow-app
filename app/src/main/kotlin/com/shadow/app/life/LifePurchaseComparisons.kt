package com.shadow.app.life

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import java.math.BigDecimal
import java.math.RoundingMode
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
            key(product, unit, basis) { OfferCalculator(group) }
        }
    }
    DataCaption("同一订单按总量折算。最近一天仅展示一单，该日全部订单不计入中位价。点价格可看原单。")
}

private val offerDecimal = Regex("""[0-9]{1,12}(?:\.[0-9]{1,6})?""")
private val offerPacks = Regex("""[1-9][0-9]{0,5}""")

internal fun offerPrice(total: String, size: String, packs: String, base: String): BigDecimal? {
    if (!offerDecimal.matches(total) || !offerDecimal.matches(size) || !offerPacks.matches(packs)) return null
    val amount = total.toBigDecimal()
    val volume = size.toBigDecimal()
    if (amount.signum() <= 0 || volume.signum() <= 0) return null
    val factor = when (base) {
        "kg", "L" -> BigDecimal(1000)
        "件" -> if (volume.stripTrailingZeros().scale() <= 0) BigDecimal.ONE else return null
        else -> return null
    }
    return (amount * factor).divide(volume * packs.toBigDecimal(), 6, RoundingMode.HALF_UP)
        .takeIf { it.signum() > 0 }?.stripTrailingZeros()
}

@Composable private fun OfferCalculator(group: JSONObject) {
    val base = group.getString("base_unit")
    val currency = group.getString("currency")
    val measure = when (base) { "L" -> "ml"; "kg" -> "g"; else -> "件" }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var total by rememberSaveable { mutableStateOf("") }
    var size by rememberSaveable { mutableStateOf("") }
    var packs by rememberSaveable { mutableStateOf("1") }
    TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起试算" else "试算眼前价格") }
    if (!expanded) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DataCaption("填写同款商品的合计价格，试算不会新增账单。")
        OutlinedTextField(total, { total = it.take(19) }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("合计价格（$currency）") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
        OutlinedTextField(size, { size = it.take(19) }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("每份净含量（$measure）") }, keyboardOptions = KeyboardOptions(keyboardType = if (base == "件") KeyboardType.Number else KeyboardType.Decimal))
        OutlinedTextField(packs, { packs = it.take(6) }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("份数") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        val price = offerPrice(total.trim(),size.trim(),packs.trim(),base)
        if (price != null) {
            Text("折合 ${price.toPlainString()} $currency/$base", style = MaterialTheme.typography.titleMedium)
            for ((label, raw) in listOf("最近价" to group.getJSONObject("latest").reviewText("unit_price"),
                "历史最低" to group.getJSONObject("lowest").reviewText("unit_price"), "更早订单中位价" to group.reviewText("prior_median"))) {
                val delta = price.subtract(raw?.toBigDecimalOrNull() ?: continue)
                val direction = if (delta.signum() > 0) "高" else "低"
                DataCaption(if (delta.signum() == 0) "与${label}相同"
                    else "比$label$direction ${delta.abs().stripTrailingZeros().toPlainString()} $currency/$base")
            }
        } else if (total.isNotEmpty() && size.isNotEmpty()) {
            DataCaption("请填写有效正数，份数与件数须为整数，单价至少为 0.000001。")
        }
        TextButton(onClick = { total = ""; size = ""; packs = "1" }) { Text("清空试算") }
    }
}
