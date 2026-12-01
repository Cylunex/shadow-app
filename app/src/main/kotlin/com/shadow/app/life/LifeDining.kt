package com.shadow.app.life

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

internal val diningGroups = linkedMapOf("vegetables" to "蔬菜","fruit" to "水果","dairy" to "奶类","soy" to "大豆","whole_grains" to "全谷")
internal val diningNutrients = linkedMapOf("energy_kcal" to "能量（千卡）","protein_g" to "蛋白质（克）","fat_g" to "脂肪（克）",
    "carb_g" to "碳水（克）","fiber_g" to "膳食纤维（克）","sodium_mg" to "钠（毫克）","calcium_mg" to "钙（毫克）","iron_mg" to "铁（毫克）")
internal val diningPreferences = linkedMapOf("repeat" to "会回购","avoid" to "避开","try" to "想尝试","cleared" to "清除偏好")
internal fun JSONObject.diningText(key:String) = if (isNull(key)) "" else get(key).toString()
internal fun JSONObject.diningRows(key:String) = optJSONArray(key)?.let { a -> List(a.length(),a::getJSONObject) }.orEmpty()
internal fun diningPath(route:String, params:Map<String,String>) = "/api/life/$route" + params.filterValues(String::isNotBlank)
    .entries.joinToString("&",prefix="?") { Uri.encode(it.key)+"="+Uri.encode(it.value) }

internal fun diningDishCommand(form:Map<String,String>, original:JSONObject?, groups:Set<String>, merchant:String):JournalCommand {
    fun field(key:String) = form[key].orEmpty().trim()
    fun amount(key:String):String = field(key).toBigDecimal().also { require(it.signum()>=0) { "数量或金额不能为负数。" } }.toPlainString()
    val name = field("dish")
    require(merchant.isNotBlank() && name.isNotEmpty() && field("basis").isNotEmpty()) { "请填写门店、菜名及实际来源。" }
    val profile = JSONObject().put("aliases",JSONArray(field("aliases").lines().map(String::trim).filter(String::isNotEmpty).distinct()))
    field("cooking").takeIf(String::isNotEmpty)?.let { profile.put("cooking",it) }
    if (groups.isNotEmpty() || original?.optJSONObject("profile")?.has("groups") == true) profile.put("groups",JSONArray(groups.toList()))
    field("staple").takeIf(String::isNotEmpty)?.let { profile.put("staple",it.toBooleanStrict()) }
    if (listOf("quantity","unit","grams","portionBasis").any { field(it).isNotEmpty() } || diningNutrients.keys.any { field(it).isNotEmpty() }) {
        require(field("quantity").isNotEmpty() && field("unit").isNotEmpty() && field("portionBasis").isNotEmpty()) { "每份用量需要数量、单位和依据。" }
        val portion = JSONObject().put("quantity",amount("quantity")).put("unit",field("unit")).put("basis",field("portionBasis"))
            .put("estimated",field("estimated") == "true")
        if (field("grams").isNotEmpty()) portion.put("grams",amount("grams"))
        val nutrients = JSONObject()
        diningNutrients.keys.filter { field(it).isNotEmpty() }.forEach { nutrients.put(it,amount(it)) }
        if (nutrients.length()>0) portion.put("nutrients",nutrients)
        profile.put("portion",portion)
    }
    return JournalCommand("life.remember_merchant_dish",JSONObject().put("merchant",merchant.trim()).put("dish",name)
        .put("profile",profile).put("evidence",JSONObject().put("kind","note").put("note",field("basis"))).apply {
            if (original != null) put("food_id",original.getString("id")).put("expected_revision",original.getInt("revision"))
            put("stall",field("stall").takeIf(String::isNotEmpty) ?: JSONObject.NULL)
            if (field("price").isNotEmpty()) {
                val byWeight = field("priceMode") == "by_weight"
                require(field("priceName").isNotEmpty() && field("stall").isNotEmpty()) { "请填写档口与价目名称。" }
                val terms = JSONObject().put("mode",if (byWeight) "by_weight" else "per_portion")
                    .put("price_cny",lifePositiveAmount(field("price"),"CNY").toPlainString())
                    .put("staple_fee_cny",field("stapleFee").ifBlank { "0" }.toBigDecimal().setScale(2).toPlainString())
                if (byWeight) terms.put("per_grams",amount("perGrams"))
                put("stall_price",JSONObject().put("stall",field("stall")).put("price_name",field("priceName"))
                    .put("valid_from",LocalDate.parse(field("from")).toString()).put("terms",terms).put("evidence_note",field("basis")).apply {
                        if (field("to").isNotEmpty()) put("valid_to_exclusive",LocalDate.parse(field("to")).toString())
                    })
            }
        })
}

internal fun diningForm(row:JSONObject?,day:LocalDate):Map<String,String> = buildMap {
    put("from",day.toString())
    if (row == null) return@buildMap
    put("dish",row.diningText("dish"))
    val p = row.optJSONObject("profile") ?: return@buildMap
    listOf("stall","staple","cooking").forEach { put(it,p.diningText(it)) }
    p.optJSONArray("aliases")?.let { a -> put("aliases",List(a.length(),a::getString).joinToString("\n")) }
    p.optJSONObject("portion")?.let { portion ->
        listOf("quantity","unit","grams","estimated").forEach { put(it,portion.diningText(it)) }
        put("portionBasis",portion.diningText("basis"))
        portion.optJSONObject("nutrients")?.let { n -> diningNutrients.keys.forEach { put(it,n.diningText(it)) } }
    }
}

internal suspend fun diningPage(page:String, id:String?, merchant:String, query:String, date:LocalDate, next:Map<String,String>,
    get:suspend (String)->JSONObject):JSONObject {
    val path = when (page) {
        "pref","prefEdit" -> if (id == null) return JSONObject() else diningPath("dish-preferences",mapOf("id" to id,"limit" to "1"))
        "prefs" -> diningPath("dish-preferences",mapOf("shop_name" to merchant,"limit" to "30")+next)
        "dish","edit" -> if (id == null) return JSONObject().put("merchant",merchant) else
            diningPath("merchant-menu",mapOf("food_id" to id,"with_profiles" to "1","limit" to "1"))
        else -> diningPath("merchant-menu",mapOf("on" to date.toString(),"time_zone" to ZoneId.systemDefault().id,
            "merchant" to merchant,"query" to query,"limit" to "30") +
            (if (page=="stats") mapOf("stats" to "1") else mapOf("browse" to "1","with_profiles" to "1"))+next)
    }
    return get(path).also { if (id != null) require(it.diningRows("items").singleOrNull()?.getString("id") == id) { "这条记录已不可用。" } }
}
