package com.shadow.app.life

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

internal enum class DailyEntry(val label: String, val capability: String, val resource: String) {
    RecipeMeal("按食谱记一餐", "life.record_meal_from_recipe", "meal"),
    TemplateMeal("按模板记一餐", "life.record_meal_from_template", "meal"),
    Purchase("记购买", "life.record_purchase", "purchase"),
    Refund("登记已到账退款", "money.record_refund", "money_entry"),
    Measurement("记健康指标", "health.record_measurement", "health_measurement"),
    Library("收存资料", "library.capture", "library_item"),
    Workout("记训练", "health.record_workout", "health_workout_session"),
    Trip("新建旅程", "travel.create_trip", "trip"),
    Visit("记录到访", "travel.record_visit", "visit");

    fun checkOrigin(parent: String?, currency: String?) {
        when (this) {
            RecipeMeal, TemplateMeal -> require(parent?.matches(Regex("[a-z][a-z0-9_]{7,127}")) == true && currency == null)
            Visit -> require((parent == null || parent.matches(Regex("trip_[a-z0-9_]+"))) && currency == null)
            Refund -> require(parent?.matches(Regex("money_[a-z0-9_]+")) == true && currency?.matches(Regex("[A-Z]{3}")) == true)
            else -> require(parent == null && currency == null)
        }
    }
}

internal data class DailyEntryInput(
    val date: LocalDate, val zoneId: String, val name: String = "", val note: String = "",
    val amount: String = "", val lines: String = "", val choice: String = "offline_purchase",
    val minutes: String = "", val distance: String = "", val end: LocalDate = date,
    val metric: String = "heart_rate", val unit: String = "", val url: String = "", val mealSourceRevision: Int? = null,
    val purchaseCurrency: String = "CNY", val templatePaymentDate: LocalDate? = null,
) {
    fun command(form: DailyEntry, parent: String?, currency: String?): JournalCommand {
        form.checkOrigin(parent, currency)
        val zone = runCatching { ZoneId.of(zoneId.trim()) }.getOrNull()
        require(zone != null && (zone.id == "UTC" || zone.id in ZoneId.getAvailableZoneIds())) { "请输入有效时区，例如 Asia/Shanghai。" }
        val input = JSONObject()
        if (form != DailyEntry.Library) input.put("time_zone", zone.id)
        if (form != DailyEntry.Trip && form != DailyEntry.Library) input.put("occurred_on", date.toString())
        fun text(key: String, raw: String, max: Int, required: Boolean = false) {
            val value = raw.trim()
            require(!required || value.isNotEmpty()) { "请填写名称。" }
            require(value.length <= max) { "输入内容超过 $max 字。" }
            if (value.isNotEmpty()) input.put(key, value)
        }
        if (form != DailyEntry.Workout && form != DailyEntry.Library) text("note", note, 2000)
        when (form) {
            DailyEntry.RecipeMeal -> {
                require(mealSourceRevision != null && mealSourceRevision > 0 && choice in mealLabels) { "请从食谱详情重新选择餐别。" }
                val percent = amount.trim()
                require(decimal.matches(percent)) { "请输入实际吃掉的百分比。" }
                val fraction = percent.toBigDecimal().movePointLeft(2).stripTrailingZeros()
                require(fraction.signum() > 0 && fraction <= java.math.BigDecimal.ONE && fraction.scale() <= 6) {
                    "食用比例须大于 0% 且不超过 100%，最多四位小数。"
                }
                input.put("recipe_id",parent).put("expected_recipe_revision",mealSourceRevision)
                    .put("meal_type",choice).put("consumed_fraction",fraction.toPlainString())
            }
            DailyEntry.TemplateMeal -> {
                require(mealSourceRevision != null && mealSourceRevision > 0 && choice in mealLabels) { "请重新选择模板和餐别。" }
                input.put("template_id", parent).put("expected_template_revision", mealSourceRevision).put("meal_type", choice)
                templatePaymentDate?.let { input.put("payment", mealPaymentInput(amount, purchaseCurrency, it, zone)) }
            }
            DailyEntry.Purchase -> {
                text("merchant_name_raw", name, 200)
                require(choice in purchaseScenes.keys) { "请选择购买场景。" }
                input.put("scene", choice)
                val products = lines.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
                require(products.size <= 100 && products.all { it.length <= 200 }) { "最多填写 100 种商品，每个名称最多 200 字。" }
                require(products.isNotEmpty() || name.isNotBlank() || note.isNotBlank()) { "请填写商品、商户或备注。" }
                input.put("items", JSONArray(products.map { JSONObject().put("raw_name", it) }))
                if (amount.isNotBlank()) {
                    require(isLifeCurrency(purchaseCurrency)) { "请选择有效的实付币种。" }
                    val paid = lifePositiveAmount(amount, purchaseCurrency)
                    val payment = JSONObject().put("amount", paid.toPlainString()).put("currency", purchaseCurrency)
                        .put("occurred_on", date.toString()).put("time_zone", zone.id)
                    if (purchaseCurrency != "CNY") payment.put("source_scale", paid.scale())
                    input.put("payment", payment)
                }
            }
            DailyEntry.Refund -> input.put("original_entry_id", parent).put("currency", currency).put("amount", lifePositiveAmount(amount, requireNotNull(currency)).toPlainString())
            DailyEntry.Library -> {
                text("title", name, 300, required = true)
                val link = url.trim()
                if (link.isNotEmpty()) {
                    val uri = runCatching { java.net.URI(link) }.getOrNull()
                    require(link.length <= 2000 && uri?.scheme in setOf("http", "https") && !uri?.host.isNullOrBlank()) { "请填写完整的 HTTP 或 HTTPS 链接。" }
                    input.put("url", link)
                }
                require(link.isNotEmpty() || note.isNotBlank()) { "请填写正文或链接。" }
                require(note.length <= 100_000) { "正文最多 10 万字。" }
                if (note.isNotBlank()) input.put("text", note)
                input.put("item_type", if (link.isEmpty()) "note" else "link")
            }
            DailyEntry.Measurement -> {
                val measure = healthMeasures[metric] ?: error("指标不存在。")
                val units = if (metric == "custom") unit.trim() else measure.second
                require(units.isNotEmpty() && units.length <= 32) { "请填写测量单位，最多 32 字。" }
                if (metric == "custom") text("label", name, 100, required = true)
                val value = measurementValue(metric, amount)
                input.put("metric", metric).put("value", value).put("unit", units)
            }
            DailyEntry.Workout -> {
                text("session_type", name, 100, required = true)
                if (minutes.isNotBlank()) {
                    val duration = minutes.trim().toIntOrNull()
                    require(duration != null && duration >= 0) { "训练时长须为非负整数分钟。" }
                    input.put("duration_minutes", duration)
                }
                if (distance.isNotBlank()) {
                    val km = distance.trim()
                    require(decimal.matches(km)) { "公里数须为正数或零，最多 6 位小数。" }
                    input.put("distance_km", km)
                }
            }
            DailyEntry.Trip -> {
                text("title", name, 200, required = true)
                require(end >= date) { "结束日期须在开始日期当天或之后。" }
                input.put("starts_on", date.toString()).put("ends_on", end.toString())
            }
            DailyEntry.Visit -> {
                text("place_name", name, 200, required = true)
                if (parent != null) input.put("trip_id", parent)
                input.put("visibility", "private")
            }
        }
        return JournalCommand(form.capability, input)
    }

}

internal fun measurementValue(metric: String, text: String): String {
    val value = normalizeLifeAmountInput(text).trim()
    require(value.matches(Regex("[0-9]{1,18}([.][0-9]{1,6})?"))) { "请输入非负数，最多 18 位整数和 6 位小数。" }
    val number = value.toBigDecimal()
    require(metric != "weight" || number.signum() > 0) { "体重须大于零。" }
    return number.toPlainString()
}

private val decimal = Regex("""(?:0|[1-9][0-9]{0,11})(?:\.[0-9]{1,6})?""")
internal val healthMeasures = mapOf("heart_rate" to ("心率" to "bpm"), "temperature" to ("体温" to "°C"),
    "blood_pressure_systolic" to ("收缩压" to "mmHg"), "blood_pressure_diastolic" to ("舒张压" to "mmHg"),
    "body_fat" to ("体脂率" to "%"), "weight" to ("体重" to "kg"), "steps" to ("步数" to "steps"),
    "sleep_duration" to ("睡眠时长" to "min"), "custom" to ("自定义指标" to ""))

internal val purchaseScenes = mapOf("offline_purchase" to "到店", "online_purchase" to "网购", "delivery" to "配送",
    "dine_in" to "堂食", "takeaway" to "外带", "service" to "服务", "other" to "其他")

internal fun DailyEntry.receiptTarget(receipt: JSONObject, commandId: String, parent: String?): DayRecordTarget? {
    if (receipt.optString("protocol") != "shadow.execution-result" || receipt.optString("status") != "committed" ||
        receipt.optString("command_id") != commandId) return null
    val items = receipt.optJSONArray("resources") ?: return null
    val target = (0 until items.length()).mapNotNull { items.optJSONObject(it) }.singleOrNull { it.optString("type") == resource } ?: return null
    val kind = when (this) {
        DailyEntry.Workout -> "workout_session"
        DailyEntry.Measurement -> "measurement"
        else -> resource
    }
    return runCatching { dayRecordForCard(kind, target.getString("id"), parent.takeIf { this == DailyEntry.Visit }) }.getOrNull()
}
