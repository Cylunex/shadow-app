package com.shadow.app.life

import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.util.Currency
import java.util.Locale

internal fun String.decimalText(): String = toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString() ?: this

internal fun lifeMoneyText(raw: String, currency: String) = "${raw.decimalText()} $currency"

// On Android, getInstance alone can accept a well-formed but unassigned code.
private val lifeCurrencyCodes by lazy {
    Currency.getAvailableCurrencies().filter { it.defaultFractionDigits >= 0 }.mapTo(hashSetOf()) { it.currencyCode }
}

internal fun isLifeCurrency(code: String): Boolean = code.length == 3 && code in lifeCurrencyCodes

// Keep the normalized value visible. Never strip ambiguous separators such as commas.
internal fun normalizeLifeAmountInput(text: String): String = buildString(text.length) {
    for (character in text) append(when (character) {
        '。', '．' -> '.'
        in '０'..'９' -> '0' + (character - '０')
        else -> character
    })
}

internal fun lifeAmountError(amount: String, currency: String): String? = try {
    lifePositiveAmount(amount, currency)
    null
} catch (e: IllegalArgumentException) {
    e.message ?: "请输入有效的金额。"
}

internal fun lifePositiveAmount(amount: String, currency: String): java.math.BigDecimal {
    val raw = amount.trim()
    require(Regex("[0-9]{1,18}(?:\\.[0-9]{1,6})?").matches(raw)) { "金额最多 18 位整数和 6 位小数。" }
    val value = raw.toBigDecimal()
    require(value.signum() > 0) { "金额须大于零。" }
    val cny = currency == "CNY"
    require(!cny || value.scale() <= 2) { "人民币金额最多 2 位小数。" }
    return if (cny) value.setScale(2) else value
}

internal data class LifeMoneyInput(
    val date: LocalDate, val type: String, val amount: String, val currency: String,
    val counterparty: String = "", val category: String = "", val note: String = "",
) {
    fun command(zone: ZoneId): JournalCommand {
        require(type == "expense" || type == "income") { "请选择支出或收入。" }
        val code = currency.trim().uppercase(Locale.ROOT)
        require(isLifeCurrency(code)) {
            "请填写有效的三位币种代码，例如 CNY、USD 或 JPY。"
        }
        val value = lifePositiveAmount(amount, code)
        val cny = code == "CNY"
        val input = JSONObject().put("occurred_on", date.toString()).put("time_zone", zone.id)
            .put("entry_type", type).put("currency", code)
            .put("amount", value.toPlainString())
        if (!cny) input.put("source_scale", value.scale())
        fun optional(key: String, text: String, limit: Int, name: String) {
            val trimmed = text.trim()
            require(trimmed.length <= limit) { "${name}最多 ${limit} 字。" }
            if (trimmed.isNotEmpty()) input.put(key, trimmed)
        }
        optional("counterparty", counterparty, 200, "交易对方")
        optional("category", category, 80, "分类")
        optional("note", note, 2000, "备注")
        return JournalCommand(if (cny) "money.record_entry" else "money.record_foreign_entry", input)
    }
}
