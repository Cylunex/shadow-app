package com.shadow.app.life

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

internal val nutrientFields = linkedMapOf("amount_g" to "净重（克）", "energy_kcal" to "能量（千卡）",
    "protein_g" to "蛋白质（克）", "carb_g" to "碳水化合物（克）", "fat_g" to "脂肪（克）",
    "fiber_g" to "膳食纤维（克）", "sodium_mg" to "钠（毫克）", "calcium_mg" to "钙（毫克）", "iron_mg" to "铁（毫克）",
    "consumed_fraction" to "实际食用比例（0～1）")
internal fun mealConsumptionPercent(row: JSONObject): String =
    if (row.has("consumed_percent")) row.optString("consumed_percent")
    else row.mealText("consumed_fraction")?.toBigDecimalOrNull()?.movePointRight(2)?.stripTrailingZeros()?.toPlainString().orEmpty()

internal class MealFoodError(val field: String, val detail: String, val row: Int? = null) :
    IllegalArgumentException(if (row == null) detail else "第 ${row + 1} 道菜：$detail")

private fun mealConsumptionFraction(row: JSONObject): String? {
    if (!row.has("consumed_percent")) return row.mealText("consumed_fraction")
    val raw = normalizeLifeAmountInput(row.optString("consumed_percent")).trim()
    if (raw.isEmpty()) return null
    val percentage = raw.toBigDecimalOrNull()
    if (!(raw.matches(Regex("""[0-9]{1,3}(?:\.[0-9]{1,4})?""")) &&
        percentage != null && percentage <= 100.toBigDecimal())) throw MealFoodError("consumed_fraction", "实际食用比例应在 0% 到 100% 之间，最多四位小数。")
    return percentage.movePointLeft(2).stripTrailingZeros().toPlainString()
}

internal val mealPaymentMethods = linkedMapOf("" to "未填写", "alipay" to "支付宝", "wechat" to "微信", "bank_card" to "银行卡",
    "cash" to "现金", "bank_transfer" to "转账", "jd_pay" to "京东支付", "jd_baitiao" to "京东白条",
    "huabei" to "花呗", "gift_card" to "礼品卡", "mixed" to "组合支付", "other" to "其他")
internal fun JSONObject.mealText(key: String): String? = if (isNull(key)) null else getString(key).trim().takeIf(String::isNotEmpty)
internal fun JSONArray.mealRows(): List<JSONObject> = List(length(), ::getJSONObject)
private val idPattern = Regex("[a-z][a-z0-9_]{7,127}")
internal fun mealIdValue(id: String) = id.also { require(idPattern.matches(it)) { "餐食来源编号无效。" } }

internal data class MealItemData(val id: String, val revision: Int, val input: String)
internal data class MealSource(val label: String, val imageId: String?, val isMealPhoto: Boolean = false)
internal fun JSONObject.mealSources(): List<MealSource> = optJSONArray("sources")?.let { rows ->
    (0 until rows.length()).mapNotNull { index ->
        val source = rows.optJSONObject(index) ?: return@mapNotNull null
        val kind = source.mealText("kind")
        val role = source.mealText("role")
        val label = when (role) {
            "meal_photo", "replacement" -> "餐照"
            "order_screenshot" -> "订单截图"
            else -> if (kind == "image") "关联图片" else "关联凭据"
        }
        val image = source.mealText("asset_version_id")?.takeIf { kind == "image" && idPattern.matches(it) }
        MealSource(listOfNotNull(label, source.mealText("captured_on"), source.mealText("original_text")).joinToString(" · "), image,
            isMealPhoto = role == "meal_photo" || role == "replacement")
    }
}.orEmpty()

internal data class MealPayment(val recordId: String, val label: String, val currency: String? = null,
                               val description: String = "")
internal data class MealDetails(val meal: MealSnapshot, val items: List<MealItemData>, val payments: List<MealPayment>, val sources: List<MealSource>) {
    companion object {
        fun read(expected: String, json: JSONObject): MealDetails {
            check(json.getString("state") == "active" && json.getString("meal_id") == expected) { "该餐食已不可用。" }
            val meal = MealSnapshot.from(json, "meal_id")
            val items = json.getJSONArray("items").mealRows().map { row ->
                check(row.getString("meal_id") == expected)
                val fields = JSONObject()
                for (key in listOf("name","food_ref_id","free_text","quantity","unit","weight_basis","provenance","grouping_origin","estimate","evidence_note") + nutrientFields.keys) {
                    if (!row.isNull(key)) fields.put(key, row.get(key))
                }
                MealItemData(mealIdValue(row.getString("id")), row.getInt("revision"), fields.toString())
            }
            val payments = json.optJSONArray("payments")?.mealRows().orEmpty().map { p ->
                val method = mealPaymentMethods[p.mealText("payment_method")]
                val currency = p.getString("currency")
                val amount = lifeMoneyText(p.getString("amount"),currency)
                val date = p.mealText("occurred_on")
                val note = p.mealText("note")
                MealPayment(mealIdValue(p.getString("record_id")), amount, currency, listOfNotNull(date,method,note).joinToString(" · "))
            }
            val linked = json.optJSONArray("related_records")?.mealRows().orEmpty().filter {
                it.optString("domain") == "money" && it.optString("kind") == "money_entry"
            }.map { MealPayment(mealIdValue(it.getString("id")), listOfNotNull(it.mealText("title"), it.mealText("supporting")).joinToString(" · ")) }
            return MealDetails(meal, items, (payments + linked).distinctBy { it.recordId }, json.mealSources())
        }
    }
}

internal fun repeatMealDraft(source: MealDetails, date: LocalDate, zone: ZoneId): JSONObject {
    check(source.items.size in 1..100) { "原餐没有可复用的菜品，请重新打开餐食记录。" }
    val foods = source.items.map { item ->
        val food = JSONObject(item.input)
        val estimated = food.has("weight_basis") || food.has("quantity") || food.optBoolean("estimate") ||
            food.mealText("provenance") == "estimated" || nutrientFields.keys.any { it != "consumed_fraction" && food.has(it) }
        food.remove("weight_basis")
        food.remove("grouping_origin")
        if (estimated) {
            val reason = "沿用历史餐次的份量或营养估算。"
            food.put("provenance","estimated").put("estimate",true)
            food.put("evidence_note",(reason + food.mealText("evidence_note").orEmpty().removePrefix(reason)).take(500))
        }
        // Nutrients describe the original serving. Change only its consumed fraction.
        food.put("consumed_percent",mealConsumptionPercent(food).ifBlank { "100" })
        food.remove("consumed_fraction")
        food
    }
    return JSONObject().put("date",date.toString()).put("zone",zone.id)
        .put("type",source.meal.type).put("foods",JSONArray(foods)).put("repeated",true)
}

internal fun mealFoodInput(draft: JSONObject): JSONObject {
    val result = JSONObject()
    val name = draft.mealText("name")
    if (name == null) throw MealFoodError("name", "请填写菜品名称。")
    if (name.length > 200) throw MealFoodError("name", "菜品名称最多 200 字。")
    result.put("name", name)
    val quantity = draft.mealText("quantity")
    val unit = draft.mealText("unit")
    if ((quantity == null) != (unit == null) || unit.orEmpty().length > 32) {
        throw MealFoodError(if (quantity == null) "quantity" else "unit", "份量和单位须一起填写，单位最多 32 字。")
    }
    if (unit != null) result.put("unit", unit)
    for (field in listOf("quantity") + nutrientFields.keys) {
        val raw = (if (field == "consumed_fraction") mealConsumptionFraction(draft) else draft.mealText(field))?.let(::normalizeLifeAmountInput) ?: continue
        val label = nutrientFields[field] ?: "份量"
        if (!raw.matches(Regex("[0-9]{1,18}(?:\\.[0-9]{1,6})?"))) throw MealFoodError(field, "$label 须为非负数，最多六位小数。")
        val value = raw.toBigDecimal()
        if ((field == "quantity" || field == "amount_g") && value.signum() <= 0) throw MealFoodError(field, "$label 须大于零。")
        if (field == "consumed_fraction" && value > java.math.BigDecimal.ONE) throw MealFoodError(field, "实际食用比例应在 0 到 1 之间。")
        result.put(field, value.stripTrailingZeros().toPlainString())
    }
    for (key in listOf("food_ref_id", "free_text", "weight_basis", "provenance", "grouping_origin", "evidence_note")) {
        draft.mealText(key)?.let { result.put(key, it) }
    }
    val estimate = draft.optBoolean("estimate", false)
    result.put("estimate", estimate)
    val evidence = result.mealText("evidence_note")
    if (evidence.orEmpty().length > 500 || estimate && evidence == null) throw MealFoodError("evidence_note", "估算数据需要填写依据，最多 500 字。")
    val basis = result.mealText("weight_basis")
    if (basis != null && (!result.has("amount_g") || evidence == null || basis == "payment_derived" && !estimate)) {
        throw MealFoodError(if (!result.has("amount_g")) "amount_g" else "evidence_note",
            "有称重依据的菜品需保留净重和依据；按付款推算的重量需标为估算。")
    }
    return result
}

internal enum class MealAction { Create, AddFood, EditFood, RemoveFood, Payment, LinkPayment, Photo }

internal fun mealPaymentInput(amount: String, currency: String, date: LocalDate, zone: ZoneId): JSONObject {
    require(amount.isNotBlank()) { "请填写实付金额。" }
    val parsed = LifeMoneyInput(date, "expense", normalizeLifeAmountInput(amount), currency).command(zone).input
    val payment = JSONObject().put("amount", parsed.getString("amount")).put("currency", parsed.getString("currency"))
        .put("occurred_on", parsed.getString("occurred_on")).put("time_zone", zone.id)
    if (parsed.has("source_scale")) payment.put("source_scale", parsed.getInt("source_scale"))
    return payment
}

internal fun mealItemsCommand(mode: MealAction, draft: JSONObject): JournalCommand {
    val date = LocalDate.parse(draft.getString("date")).toString()
    val zone = ZoneId.of(draft.getString("zone")).id
    val meal = if (mode == MealAction.Create) null else mealIdValue(draft.getString("meal"))
    val revision = draft.optInt("revision")
    fun base() = JSONObject().put("meal_id", meal).put("expected_meal_revision", revision.also { require(it > 0) })
    fun payment(): JSONObject {
        val value = mealPaymentInput(draft.optString("amount"), draft.optString("paymentCurrency", "CNY"),
            LocalDate.parse(draft.getString("paymentDate")), ZoneId.of(zone))
        draft.mealText("method")?.let { require(it in mealPaymentMethods); value.put("payment_method", it) }
        return value
    }
    fun original(): JSONObject {
        val asset = draft.mealText("asset")
        require(asset != null) { "请选择资料中的图片原件。" }
        return JSONObject().put("kind", "image").put("asset_version_id", mealIdValue(asset))
            .put("captured_on", LocalDate.parse(draft.getString("photoDate")).toString())
    }
    fun expense() = JSONObject().put("record_id", mealIdValue(requireNotNull(draft.mealText("recordId")) { "请先从账本选择一笔支出。" }))
        .put("expected_record_revision", draft.getInt("recordRevision").also { require(it > 0) })
    return when (mode) {
        MealAction.Create -> {
            val foods = draft.getJSONArray("foods").mealRows().mapIndexed { index, row ->
                try {
                    val food = mealFoodInput(row)
                    if (draft.optBoolean("repeated") && (food.mealText("consumed_fraction")?.toBigDecimal()?.signum() ?: 0) <= 0)
                        throw MealFoodError("consumed_fraction","本次实吃比例须大于 0%，没有吃的菜品可移除。")
                    food
                } catch (error: MealFoodError) {
                    throw MealFoodError(error.field, error.detail, index)
                }
            }
            require(foods.size in 1..100) { "每餐请填写 1 到 100 种菜品。" }
            val type = draft.getString("type")
            require(type in setOf("breakfast", "lunch", "dinner", "snack", "other"))
            val input = JSONObject().put("occurred_on", date).put("time_zone", zone).put("meal_type", type).put("items", JSONArray(foods))
            draft.mealText("note")?.let { require(it.length <= 2000) { "备注最多 2000 字。" }; input.put("note", it) }
            when (draft.optString("paymentMode")) { "new" -> input.put("payment", payment()); "existing" -> input.put("existing_consumption", expense()) }
            if (draft.mealText("asset") != null) input.put("source", original())
            JournalCommand("life.record_meal", input)
        }
        MealAction.AddFood -> JournalCommand("life.add_intake", base().put("item", mealFoodInput(draft.getJSONArray("foods").getJSONObject(0))).put("reason", "在 Shadow 补记这餐的菜品"))
        MealAction.RemoveFood -> JournalCommand("life.remove_intake", JSONObject()
            .put("item_id", mealIdValue(draft.getString("itemId")))
            .put("expected_revision", draft.getInt("itemRevision").also { require(it > 0) })
            .put("reason", "从本餐移除误记的菜品"))
        MealAction.EditFood -> {
            val input = JSONObject().put("item_id", mealIdValue(draft.getString("itemId"))).put("expected_revision", draft.getInt("itemRevision"))
                .put("reason", "在 Shadow 更正这道菜的实际摄入")
            val edited = draft.getJSONArray("foods").getJSONObject(0)
            val before = JSONObject(draft.getString("originalFood"))
            if (draft.optBoolean("fractionOnly")) {
                val fraction = mealConsumptionFraction(edited) ?: throw IllegalArgumentException("请填写食用比例。")
                val validated = mealFoodInput(JSONObject().put("name", "比例").put("consumed_fraction", fraction))
                require(before.mealText("consumed_fraction")?.toBigDecimalOrNull() != validated.getString("consumed_fraction").toBigDecimal()) { "食用比例没有变化。" }
                input.put("consumed_fraction", validated.getString("consumed_fraction"))
            } else {
                val item = mealFoodInput(edited)
                val old = runCatching { mealFoodInput(before) }.getOrNull()
                if (old != null && listOf("name", "food_ref_id", "unit", "quantity", "amount_g").all { old.mealText(it) == item.mealText(it) }) {
                    // The API retains a missing calcium/iron value when the original serving is unchanged.
                    for (key in listOf("calcium_mg", "iron_mg")) {
                        require(!old.has(key) || item.has(key)) { "当前份量已有${nutrientFields[key]}，请保留或填写更正值。" }
                    }
                }
                require(old == null || item.toString() != old.toString()) { "菜品内容没有变化。" }
                input.put("item", item)
            }
            JournalCommand("life.correct_intake", input)
        }
        MealAction.Payment -> JournalCommand("life.add_meal_payment", base().put("payment", payment()))
        MealAction.LinkPayment -> {
            val selected = expense()
            JournalCommand("life.link_meal_consumption", JSONObject().put("meal_id", meal)
                .put("consumption_record_id", selected.getString("record_id")).put("expected_record_revision", selected.getInt("expected_record_revision")).put("evidence", "user_confirmed"))
        }
        MealAction.Photo -> JournalCommand("life.attach_meal_source", base().put("source", original()).put("role", "meal_photo"))
    }
}


internal fun quickMealTransferError(names: List<String>): String? {
    if (names.size > 100) return "每餐最多 100 道菜，请调整第 101 道及之后的内容。"
    val index = names.indexOfFirst { it.length > 200 }
    return if (index >= 0) "第 ${index + 1} 道菜名称超过 200 字，请缩短。" else null
}

// Draft-only metadata is excluded by mealFoodInput's explicit field projection.
internal fun updateMealDraftFood(row: JSONObject, key: String, value: Any) {
    val linked = row.has("food_ref_id") || row.optString("provenance") == "reference_snapshot"
    if (linked && key == "name" && !row.optBoolean("_renameOnly") && row.mealText("name") != value.toString().trim()) {
        val manual = row.optJSONObject("_manual")
        val fields = nutrientFields.keys + listOf("quantity", "unit", "estimate", "evidence_note",
            "food_ref_id", "weight_basis", "provenance", "free_text", "grouping_origin")
        fields.forEach { if (manual?.optBoolean(it) != true) row.remove(it) }
    } else if (linked && key != "name" && !key.startsWith("_")) {
        val manual = row.optJSONObject("_manual") ?: JSONObject()
        manual.put(key, true)
        if (key == "quantity" || key == "unit") manual.put("quantity", true).put("unit", true)
        row.put("_manual", manual)
    }
    row.put(key, value)
}
