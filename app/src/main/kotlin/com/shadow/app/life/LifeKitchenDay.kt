package com.shadow.app.life

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.app.ShadowCard
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

internal fun stockTakeCommand(meal: JSONObject, day: LocalDate, values: Map<String,String>): JournalCommand {
    val lines = JSONArray()
    for (item in meal.kRows("ingredients")) for (lot in item.kRows("lots")) {
        val id = lot.getString("lot_id")
        val raw = (values[id] ?: lot.getString("suggested")).trim()
        if (raw.isEmpty()) continue
        require(Regex("""(?:0|[1-9]\d*)(?:\.\d{1,6})?""").matches(raw)) { "请输入最多六位小数的用量" }
        val amount = raw.toBigDecimal()
        if (amount.signum() == 0) continue
        require(amount <= lot.getString("quantity").toBigDecimal()) { "用量超过该批余量" }
        lines.put(JSONObject().put("lot_id",id).put("expected_revision",lot.getInt("revision")).put("quantity",raw))
    }
    require(lines.length() in 1..200) { "请填写 1 至 200 批实际用量" }
    return JournalCommand("life.recipe_stock", JSONObject().put("action","take").put("on",day.toString())
        .put("entry_id",meal.getString("entry_id")).put("expected_plan_revision",meal.getInt("plan_revision")).put("lots",lines))
}

internal fun cookingEstimate(row: JSONObject): String {
    val currency = row.getString("currency")
    val amount = row.getString("amount")
    val budget = row.kText("budget")?.toBigDecimal()
    val spent = row.kText("spent")?.toBigDecimal()
    val prefix = "可估部分约 ${amount.decimalText()} $currency"
    if (budget == null || spent == null) return "$prefix · 本月未设总预算"
    val left = budget - spent - amount.toBigDecimal()
    val label = if (left.signum()<0) "超出" else "剩余"
    return "$prefix · 计入后预计$label ${left.abs().stripTrailingZeros().toPlainString()} $currency"
}

@Composable internal fun KitchenDaySummary(page: JSONObject) {
    Text("今晚做什么", style = MaterialTheme.typography.titleMedium)
    val needs = page.kRows("needs").filter { it.kText("missing") != "0" }
    if (needs.isEmpty()) {
        if (page.kRows("needs").isNotEmpty()) Text("已列食材库存充足")
        return
    }
    ShadowCard(padding = 14.dp) {
        Text("全天缺口与待核对项", style = MaterialTheme.typography.titleSmall)
        for (line in needs) {
            val unit = line.kText("unit").orEmpty()
            val gap = line.kText("missing")?.let { "缺 $it$unit" } ?:
                line.kText("required")?.let { "需 $it$unit，库存未知" } ?: "用量待核对"
            Text("${line.getString("name")} · $gap")
            line.optJSONObject("quote")?.let { q ->
                val basis = if(q.getString("price_basis")=="paid") "实付" else "标价"
                Text(listOfNotNull("约 ${q.getString("amount").decimalText()} ${q.getString("currency")}",q.kText("merchant"),
                    q.kText("occurred_on"),"${q.getString("unit_price").decimalText()} / ${q.getString("base_unit")}（$basis）")
                    .joinToString(" · "),style=MaterialTheme.typography.bodySmall)
            } ?: if(page.has("estimates") && line.kText("missing")!=null) Text("暂无可比价") else Unit
        }
        if (page.has("estimates")) {
            page.kRows("estimates").forEach { Text(cookingEstimate(it)) }
            Text("按最近可比订单估算，未知项未计入，不会记账。",style=MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable internal fun KitchenMealOption(meal: JSONObject, day: LocalDate, writable: Boolean, send: (JournalCommand)->Unit) {
    val ingredients = meal.kRows("ingredients")
    val lots = ingredients.flatMap { item -> item.kRows("lots").map { item to it } }
    val key = meal.toString()
    var expanded by rememberSaveable(key) { mutableStateOf(false) }
    var values by rememberSaveable(key) { mutableStateOf(emptyMap<String,String>()) }
    var error by remember(key) { mutableStateOf<String?>(null) }
    ShadowCard(padding=14.dp) {
        Text("${meal.getString("title")} · ${meal.getString("servings").decimalText()} 份", style=MaterialTheme.typography.titleSmall)
        if (ingredients.isEmpty()) Text("没有食谱明细，需手动核对")
        else for (line in ingredients) {
            val unit = line.kText("unit").orEmpty()
            val status = when(val gap=line.kText("missing")) { null -> "待核对"; "0" -> "足够"; else -> "缺 $gap$unit" }
            Text(listOfNotNull(line.kText("name"),line.kText("required")?.plus(unit),status).joinToString(" · "))
        }
        if (lots.isNotEmpty() && writable) {
            TextButton(onClick={expanded=!expanded}) { Text(if(expanded)"收起用量" else "按实际用量扣库存") }
            if (expanded) {
                Text("按临期优先预填，未用批次留空或填 0。",style=MaterialTheme.typography.bodySmall)
                lots.forEachIndexed { index,(item,lot) ->
                    val id=lot.getString("lot_id")
                    val unit=item.getString("unit")
                    Text("批次 ${index+1} · ${lot.kText("expires_on")?:"未标日期"} · 余 ${lot.getString("quantity").decimalText()}$unit")
                    OutlinedTextField(values[id]?:lot.getString("suggested"),{values=values+(id to it.take(26))},Modifier.fillMaxWidth(),
                        label={Text("${item.getString("name")}实际用量（$unit）")},singleLine=true)
                }
                error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
                Button(onClick={
                    runCatching { stockTakeCommand(meal,day,values) }.onSuccess(send).onFailure { error=it.message }
                }) { Text("扣减所填用量") }
            }
        }
    }
}

@Composable internal fun KitchenUndo(take: JSONObject, writable: Boolean, send: (JournalCommand)->Unit) {
    ShadowCard(padding=14.dp) {
        Text("${take.getString("title")} · 已扣减")
        Text(take.kRows("lots").joinToString(" · ") {
            "${it.getString("name")} ${it.getString("quantity").decimalText()}${it.getString("unit")} ${it.kText("expires_on").orEmpty()}"
        })
        if (writable) OutlinedButton(onClick={
            send(JournalCommand("life.recipe_stock",JSONObject().put("action","undo").put("take_id",take.getString("take_id"))))
        }) { Text("撤销本次扣减") }
    }
}
