package com.shadow.app.life

import org.json.JSONArray
import org.json.JSONObject
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

internal val correctionPaymentMethods = mapOf("" to "未填写", "alipay" to "支付宝", "wechat" to "微信支付", "jd_pay" to "京东支付",
    "jd_baitiao" to "京东白条", "huabei" to "花呗", "gift_card" to "礼品卡", "cash" to "现金", "bank_card" to "银行卡",
    "bank_transfer" to "银行转账", "mixed" to "组合支付", "other" to "其他")
private val correctionAmount = Regex("(?:0|[1-9][0-9]{0,17})(?:\\.[0-9]{1,6})?")
private val correctionCurrency = Regex("[A-Z]{3}")
internal const val MONEY_CORRECTION = "money.correct_entry"

internal class MoneyCorrectionRecord private constructor(
    val recordId: String,
    val entryId: String,
    val revision: Int,
    val entryRevision: Int,
    val type: String,
    val zone: ZoneId,
    val instant: Instant?,
    val refundLinked: Boolean,
    val fields: Map<String, String>,
) {
    companion object {
        fun read(json: JSONObject, requested: String): MoneyCorrectionRecord {
            val entry = json.optJSONObject("money_entry")
            check(json.optString("kind") == "record" && entry != null && json.optString("state") == "confirmed") { "该记录没有可更正的已确认账目。" }
            val parent = json.getString("record_id")
            val id = entry.getString("id")
            check(parent == entry.getString("record_id") && requested in setOf(id, parent)) { "服务返回的账目与入口不一致。" }
            val revision = json.getInt("revision")
            val entryRevision = entry.getInt("revision")
            check(revision > 0 && entryRevision > 0)
            val amount = entry.getString("amount")
            val scale = entry.getInt("source_scale")
            val exact = runCatching {
                require(scale in 0..6 && correctionAmount.matches(amount))
                val decimal = amount.toBigDecimal()
                require(decimal.signum() > 0 && decimal.scale() >= scale)
                decimal.setScale(scale, RoundingMode.UNNECESSARY).toPlainString()
            }.getOrElse { error("服务未返回可无损还原的原币金额和精度，暂时无法更正。") }
            val currency = entry.getString("currency")
            val type = entry.getString("entry_type")
            val payment = entry.managedText("payment_method")
            check(correctionCurrency.matches(currency) && type in setOf("expense","income","refund") && payment in correctionPaymentMethods)
            val zone = ZoneId.of(entry.getString("time_zone"))
            val date = LocalDate.parse(entry.getString("occurred_on"))
            val instant = entry.managedText("occurred_at").takeIf(String::isNotEmpty)?.let(Instant::parse)
            check(instant == null || instant.atZone(zone).toLocalDate() == date) { "交易日期与时间不一致，暂时无法更正。" }
            val link = json.optJSONArray("related_records")
            val refundLinked = link != null && (0 until link.length()).any {
                val row = link.getJSONObject(it)
                row.optString("kind") == "money_entry" && row.optString("domain") == "money"
            }
            return MoneyCorrectionRecord(parent, id, revision, entryRevision, type, zone, instant, refundLinked, mapOf(
                "amount" to exact, "currency" to currency, "date" to date.toString(), "time" to instant?.atZone(zone)?.toLocalTime()?.toString().orEmpty(),
                "category" to entry.managedText("category"), "counterparty" to entry.managedText("counterparty"), "payment_method" to payment,
                "note" to entry.managedText("note"), "reason" to "", "move_time" to "",
            ))
        }
    }

    fun correct(draft: Map<String,String>): JournalCommand {
        fun field(key: String) = draft.getValue(key).trim()
        var amount = field("amount")
        val currency = field("currency").uppercase(java.util.Locale.ROOT)
        require(correctionAmount.matches(amount) && amount.toBigDecimal().signum() > 0) { "金额须大于零，最多 18 位整数和 6 位小数。" }
        require(correctionCurrency.matches(currency)) { "请填写三位币种代码。" }
        if (currency == "CNY" && (fields["currency"] != currency || fields["amount"] != amount)) {
            require(amount.substringAfter('.', "").length <= 2) { "人民币金额最多填写两位小数。" }
            amount = amount.toBigDecimal().setScale(2).toPlainString()
        }
        require(!refundLinked || currency == fields["currency"]) { "关联退款和原交易必须使用同一币种。" }
        val date = runCatching { LocalDate.parse(field("date")) }.getOrElse { throw IllegalArgumentException("请选择有效的交易日期。") }
        val reason = field("reason")
        require(reason.length in 1..500) { "请填写更正原因，最多 500 字。" }
        val input = JSONObject().put("record_id",recordId).put("expected_revision",revision)
            .put("amount",amount).put("currency",currency).put("occurred_on",date.toString()).put("time_zone",zone.id).put("reason",reason)
        val clear = JSONArray()
        var changed = amount != fields["amount"] || currency != fields["currency"] || date.toString() != fields["date"]
        val time = field("time")
        if (time != fields["time"] || time.isNotEmpty() && date.toString() != fields["date"]) {
            if (time.isEmpty()) clear.put("occurred_at")
            else {
                require(date.toString() == fields["date"] || time != fields["time"] || field("move_time") == "yes") {
                    "请选择是否沿用原钟点，也可以修改或清空时间。"
                }
                val clock = runCatching { LocalTime.parse(time) }.getOrElse { throw IllegalArgumentException("时间格式为 HH:mm，可填写秒和毫秒。") }
                require(clock.nano % 1_000_000 == 0) { "生活服务支持精确到毫秒的交易时间。" }
                val local = date.atTime(clock)
                val offsets = zone.rules.getValidOffsets(local)
                require(offsets.size == 1) { "该钟点处在夏令时切换区间，请换一个明确的时间。" }
                input.put("occurred_at",local.toInstant(offsets.single()).toString())
            }
            changed = true
        }
        for ((key, max) in mapOf("category" to 80, "counterparty" to 200, "payment_method" to 40, "note" to 2000)) {
            val value = field(key)
            if (value == fields.getValue(key)) continue
            require(value.length <= max) { "所填内容超过 $max 字。" }
            require(key != "payment_method" || value in correctionPaymentMethods) { "请选择有效的支付方式。" }
            if (value.isEmpty()) clear.put(key) else input.put(key,value)
            changed = true
        }
        require(changed) { "请先修改一项交易信息。" }
        if (clear.length() > 0) input.put("clear_fields", clear)
        return JournalCommand(MONEY_CORRECTION, input)
    }

    fun confirmedRevision(body: JSONObject, command: String): Pair<Int, Int> {
        check(body.getString("protocol") == "shadow.execution-result" && body.getString("status") == "committed" &&
            body.getString("command_id") == command && body.getString("capability") == MONEY_CORRECTION)
        val values = body.getJSONObject("actual_values")
        check(values.getString("record_id") == recordId && values.getString("money_entry_id") == entryId)
        val refs = body.children("resources")
        fun version(type: String, id: String) = refs.single { it.getString("type") == type && it.getString("id") == id }.getInt("revision")
        val parentVersion = version("consumption_record", recordId)
        val entryVersion = version("money_entry", entryId)
        check(parentVersion == revision + 1 && entryVersion > entryRevision && values.getInt("revision") == parentVersion)
        return parentVersion to entryVersion
    }
}
