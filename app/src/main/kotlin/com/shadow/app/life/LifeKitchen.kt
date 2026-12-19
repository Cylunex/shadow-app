package com.shadow.app.life

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

internal enum class KitchenKind(val wire: String, val label: String, val section: String, val readCapability: String) {
    Plan("meal_plan","餐单","meal_plans","life.meal_planning"),
    List("shopping_list","购物清单","shopping_lists","life.meal_planning"),
    Lot("food_stock_lot","食材批次","stock_lots","life.meal_planning"),
    Recipe("recipe","食谱","recipes","life.food_catalog"),
}

internal data class KitchenTarget(val kind: KitchenKind, val id: String) {
    init { require(kitchenId.matches(id)) { "厨房记录编号无效。" } }
}

internal fun kitchenParentKind(child: String?) = when (child) {
    "meal_plan_entry" -> KitchenKind.Plan
    "shopping_item" -> KitchenKind.List
    else -> null
}

internal fun kitchenChild(row: JSONObject, kind: String, id: String): JSONObject {
    val section = when (kind) { "meal_plan_entry" -> "entries"; "shopping_item" -> "items"; else -> error("厨房条目类型无效。") }
    return row.kRows(section).singleOrNull { it.getString("id") == id } ?: error("原条目已不存在或已由新版本替换。")
}

internal val kitchenId = Regex("[a-z][a-z0-9_]{7,127}")
internal val shoppingStates = linkedMapOf("needed" to "待买", "bought" to "已买", "skipped" to "跳过")
internal val kitchenStates = mapOf("draft" to "草稿", "active" to "进行中", "completed" to "已完成", "open" to "待采购",
    "cancelled" to "已取消", "archived" to "已归档")
private val decimal = Regex("(?:0|[1-9][0-9]*)(?:\\.[0-9]{1,6})?")

internal fun JSONObject.kText(key: String): String? = if (isNull(key)) null else getString(key).takeIf(String::isNotBlank)
internal fun JSONObject.kRows(key: String): List<JSONObject> = getJSONArray(key).let { rows -> (0 until rows.length()).map(rows::getJSONObject) }
internal fun JSONObject.kTarget(kind: KitchenKind) = KitchenTarget(kind, getString("id"))
internal fun kitchenListPath(kind: KitchenKind, day: LocalDate, zone: ZoneId, search: String = "") =
    if (kind == KitchenKind.Recipe) "/api/life/foods?limit=100" + if (search.isBlank()) "" else "&q=" + Uri.encode(search.trim())
    else "/api/life/meal-planning?limit=50&on=$day&time_zone=" + Uri.encode(zone.id)

internal fun stockFilters(query: String, state: String) = buildString {
    if (query.isNotBlank()) append("&stock_q=" + Uri.encode(query.trim()))
    if (state.isNotEmpty()) append("&stock_state=" + Uri.encode(state))
}

internal fun stockBatchPath(day: LocalDate, zone: ZoneId, offset: Int, query: String = "", state: String = ""): String {
    require(offset in 0..1_000_000)
    return "/api/life/meal-planning?limit=1&on=$day&time_zone=${Uri.encode(zone.id)}&stock_offset=$offset" + stockFilters(query,state)
}

internal fun shoppingStockLabel(list: JSONObject, item: JSONObject): String? {
    if (item.kText("state") != "needed") return null
    list.kText("shortfall_on")?.let {
        return if (item.kText("quantity") == null) "待核对采购量" else "已按 $it 扣除库存"
    }
    if (list.kText("required_on") == null) return "原清单未注明是否扣过库存"
    val stock = item.optJSONObject("stock_check") ?: return "库存未知"
    val amount = stock.getString("available").decimalText()
    val missing = stock.getString("missing").decimalText()
    val unit = item.kText("unit").orEmpty()
    return "可用 $amount $unit · " + if (missing == "0") "库存足够" else "缺口 $missing $unit"
}

internal fun kitchenRow(target: KitchenTarget, row: JSONObject): JSONObject {
    check(row.getString("id") == target.id && row.getInt("revision") > 0) { "厨房记录与请求不一致。" }
    val child = when (target.kind) {
        KitchenKind.Plan -> "entries"
        KitchenKind.List, KitchenKind.Recipe -> "items"
        KitchenKind.Lot -> null
    }
    if (target.kind == KitchenKind.List) check(kitchenId.matches(row.getString("meal_plan_id")) && row.getInt("meal_plan_revision") > 0)
    if (child != null) {
        val rows = row.kRows(child)
        when (target.kind) {
            KitchenKind.Plan, KitchenKind.List -> {
                val ids = rows.map { it.getString("id") }
                check(ids.all(kitchenId::matches) && ids.distinct().size == ids.size) { "厨房明细编号不完整。" }
            }
            KitchenKind.Recipe -> check(rows.map { it.getInt("position") }.toSet().size == rows.size)
            else -> Unit
        }
    }
    return row
}

internal data class KitchenEntry(val date: String, val meal: String, val title: String, val servings: String,
    val recipe: String? = null, val revision: Int? = null) {
    fun json() = JSONObject().put("plan_date",LocalDate.parse(date).toString()).put("meal_type",meal).put("title",title.trim())
        .put("servings",servings.trim()).put("recipe_id",recipe).put("recipe_revision",revision).also {
            require(meal in mealLabels && title.trim().length in 1..200) { "请填写餐次与菜品名称。" }
            kitchenAmount(servings, true)
            require((recipe == null && revision == null) || (recipe != null && kitchenId.matches(recipe) && (revision ?: 0) > 0)) { "请选择有效的食谱版本。" }
        }

    companion object {
        fun from(row: JSONObject) = KitchenEntry(row.getString("plan_date"),row.getString("meal_type"),row.getString("title"),
            row.getString("servings"),row.kText("recipe_id"),if (row.isNull("recipe_revision")) null else row.getInt("recipe_revision"))
    }
}

internal data class KitchenIngredient(val name: String, val quantity: String, val unit: String, val snapshot: String? = null) {
    fun json(): JSONObject {
        val text = name.trim()
        require(text.length in 1..200) { "请填写食材名称（最多 200 字）。" }
        val qty = quantity.trim()
        val measure = unit.trim()
        require((qty.isEmpty() && measure.isEmpty()) || (qty.isNotEmpty() && measure.length in 1..32)) { "请同时填写数量和单位，或都留空。" }
        return (snapshot?.let(::JSONObject) ?: JSONObject()).put("name",text).apply {
            if (qty.isEmpty()) { remove("quantity"); remove("unit") } else put("quantity",kitchenAmount(qty,true)).put("unit",measure)
        }
    }
    companion object { fun from(row: JSONObject) = KitchenIngredient(row.getString("name"),row.kText("quantity").orEmpty(),row.kText("unit").orEmpty(),row.toString()) }
}

private fun kitchenAmount(raw: String, positive: Boolean): String {
    val value = raw.trim()
    require(decimal.matches(value) && (!positive || value.any { it in '1'..'9' })) { "数量需为${if (positive) "大于零" else "非负"}的数字，最多六位小数。" }
    return value
}

internal enum class KitchenAction(val label: String, val capability: String, val resultKind: KitchenKind) {
    Plan("创建餐单","life.save_meal_plan",KitchenKind.Plan), Build("生成购物清单","life.build_shopping_list",KitchenKind.List),
    Item("更新购物项","life.update_shopping_item",KitchenKind.List), Stock("记录食材批次","life.set_food_stock",KitchenKind.Lot),
    Recipe("保存食谱","life.save_recipe",KitchenKind.Recipe),
}

internal data class KitchenDraft(val action: KitchenAction, val values: Map<String,String> = emptyMap(),
    val entries: List<KitchenEntry> = emptyList(), val ingredients: List<KitchenIngredient> = emptyList(),
    val baseId: String? = null, val revision: Int? = null, val itemId: String? = null) {
    fun value(key: String) = values[key].orEmpty()
    fun field(key: String, text: String) = copy(values = values + (key to text))
    fun saved() = JSONObject().put("action",action.name).put("values",JSONObject(values)).put("entries",JSONArray(entries.map { it.json() }))
        .put("ingredients",JSONArray(ingredients.map { it.json() })).put("id",baseId).put("revision",revision).put("item",itemId).toString()
    companion object {
        fun restore(text: String): KitchenDraft {
            val json = JSONObject(text)
            val values = json.getJSONObject("values")
            return KitchenDraft(KitchenAction.valueOf(json.getString("action")),values.keys().asSequence().associateWith(values::getString),
                json.kRows("entries").map(KitchenEntry::from),json.kRows("ingredients").map(KitchenIngredient::from),
                json.kText("id"),if (json.isNull("revision")) null else json.getInt("revision"),json.kText("item"))
        }
    }
}

internal fun KitchenDraft.command(row: JSONObject?, zone: ZoneId): JournalCommand {
    val out = JSONObject()
    fun text(key: String, max: Int = 200) = value(key).trim().also { require(it.length in 1..max) { "请填写${if (key == "unit") "单位" else "名称"}（最多 ${max} 字）。" } }
    fun original(kind: KitchenKind): JSONObject {
        val base = kitchenRow(KitchenTarget(kind,requireNotNull(baseId)),requireNotNull(row))
        check(base.getInt("revision") == revision) { "记录已变化，请重新打开当前版本。" }
        return base
    }
    when (action) {
        KitchenAction.Plan -> {
            require(entries.size in 1..100) { "请添加 1 至 100 个餐次。" }
            val dates = entries.map { LocalDate.parse(it.date) }
            out.put("title",text("title")).put("starts_on",dates.minOrNull().toString()).put("ends_on",dates.maxOrNull().toString())
                .put("time_zone",zone.id).put("state","active").put("entries",JSONArray(entries.map { it.json() }))
        }
        KitchenAction.Build -> {
            val base = original(KitchenKind.Plan)
            require(ingredients.size <= 50) { "最多可以添加 50 个额外购物项。" }
            out.put("meal_plan_id",baseId).put("expected_meal_plan_revision",revision).put("title",text("title"))
                .put("extras",JSONArray(ingredients.map { it.json() }))
            if (value("shortfall").isNotBlank()) out.put("shortfall_on",LocalDate.parse(value("shortfall")).toString())
            require(ingredients.isNotEmpty() || base.kRows("entries").any { (it.optJSONObject("recipe_snapshot")?.optJSONArray("items")?.length() ?: 0) > 0 }) {
                "这个餐单没有食谱食材，请先添加购物项。"
            }
        }
        KitchenAction.Item -> {
            check(row?.getString("id") == baseId)
            val item = requireNotNull(row).kRows("items").single { it.getString("id") == itemId }
            check(item.getInt("revision") == revision) { "购物项已更新，请重新读取清单。" }
            val state = value("state")
            require(state in shoppingStates && state != item.getString("state"))
            out.put("shopping_item_id",itemId).put("expected_revision",revision).put("state",state)
            if (state == "bought") item.kText("purchase_item_id")?.let { out.put("purchase_item_id",it) }
        }
        KitchenAction.Stock -> {
            if (itemId != null) {
                check(row?.getString("id") == baseId && row?.kText("state") != "cancelled")
                val item = kitchenChild(requireNotNull(row),"shopping_item",itemId)
                check(item.getInt("revision") == revision && item.getString("state") == "bought" &&
                    item.has("stock_lot_id") && item.isNull("stock_lot_id")) { "购物项已变化或已入库，请重新打开清单。" }
                out.put("shopping_item_id",itemId).put("expected_shopping_item_revision",revision)
                item.kText("purchase_item_id")?.let { out.put("purchase_item_id",it) }
            } else if (baseId != null) {
                val base = original(KitchenKind.Lot)
                require(listOf("name","quantity","unit","expires_on","note").all(base::has)) { "原批次字段不完整，无法安全编辑。" }
                out.put("lot_id",baseId).put("expected_revision",revision)
            }
            out.put("name",text("title")).put("quantity",kitchenAmount(value("qty"),itemId != null)).put("unit",text("unit",32))
            val expiry = value("expires").trim()
            out.put("expires_on",if (expiry.isEmpty()) JSONObject.NULL else LocalDate.parse(expiry).toString())
            val note = value("note").trim()
            require(note.length <= 500) { "批次备注最多 500 字。" }
            out.put("note",note.ifEmpty { null } ?: JSONObject.NULL)
        }
        KitchenAction.Recipe -> {
            val preserved = if (baseId == null) emptyList() else {
                val base = original(KitchenKind.Recipe)
                check(listOf("instructions","source_url","state","items").all(base::has)) { "原食谱字段不完整，无法安全修订。" }
                out.put("recipe_id",baseId).put("expected_revision",revision).put("state", value("state").ifEmpty { base.getString("state") }).put("reason",value("reason").trim().ifEmpty { "用户修改食谱" })
                if (value("ingredientMode") == "full") emptyList() else base.kRows("items").sortedBy { it.getInt("position") }.map { item ->
                    item.getJSONObject("snapshot").also { snap ->
                        check(!(snap.optBoolean("estimate") && snap.kText("evidence_note") == null)) { "旧食谱缺少估算依据，无法无损修订。" }
                    }
                }
            }
            require((ingredients.size + preserved.size) in 1..100) { "食谱需要 1 至 100 项食材。" }
            require(ingredients.all { i -> i.json().let { snap ->
                !snap.optBoolean("estimate") || !snap.kText("evidence_note").isNullOrBlank()
            } }) { "估算食材需要填写依据。" }
            out.put("title",text("title")).put("servings",kitchenAmount(value("servings"),true))
                .put("items",JSONArray(preserved + ingredients.map { it.json() }))
            val instructions = value("instructions").trim()
            require(instructions.length <= 20_000) { "做法最多 2 万字。" }
            if (instructions.isNotEmpty()) out.put("instructions",instructions)
            val url = value("url").trim()
            if (url.isNotEmpty()) {
                val uri = runCatching { java.net.URI(url) }.getOrNull()
                require(url.length <= 2000 && uri?.scheme in setOf("http","https") && !uri?.rawAuthority.isNullOrBlank()) { "请填写有效的网页链接。" }
                out.put("source_url",url)
            } else if (baseId != null && value("ingredientMode") == "full") out.put("source_url",JSONObject.NULL)
        }
    }
    return JournalCommand(action.capability,out)
}

internal fun kitchenReceipt(draft: KitchenDraft, command: String, receipt: JSONObject): Pair<KitchenTarget,Int> {
    check(receipt.getString("protocol") == "shadow.execution-result" && receipt.getString("status") == "committed" &&
        receipt.getString("command_id") == command && receipt.getString("capability") == draft.action.capability)
    val actual = receipt.getJSONObject("actual_values")
    val kind = draft.action.resultKind
    val key = when (kind) { KitchenKind.Plan -> "meal_plan_id"; KitchenKind.Lot -> "lot_id"; KitchenKind.Recipe -> "recipe_id"; KitchenKind.List -> "shopping_list_id" }
    val target = KitchenTarget(kind,actual.getString(key))
    if (draft.action == KitchenAction.Build) check(actual.getString("meal_plan_id") == draft.baseId && actual.getInt("meal_plan_revision") == draft.revision)
    else if (draft.action == KitchenAction.Stock && draft.itemId != null) check(actual.getString("shopping_item_id") == draft.itemId)
    else if (draft.baseId != null) check(target.id == draft.baseId)
    val refs = receipt.kRows("resources")
    if (draft.action == KitchenAction.Item) check(actual.getString("shopping_item_id") == draft.itemId &&
        actual.getString("state") == draft.value("state") && refs.any { it.getString("type") == "shopping_list_item" &&
        it.getString("id") == draft.itemId && it.getInt("revision") == actual.getInt("revision") })
    val ref = refs.single { it.getString("id") == target.id && it.getString("type") == kind.wire }
    return target to ref.getInt("revision").also { check(it > 0) }
}
