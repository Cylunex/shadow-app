package com.shadow.app

import java.math.BigDecimal
import org.json.JSONObject

internal fun JSONObject.folioText(field: String): String? =
    if (isNull(field)) null else get(field).toString().takeIf { it.isNotBlank() }

internal fun JSONObject.folioRows(field: String): List<JSONObject> =
    optJSONArray(field)?.let { rows -> (0 until rows.length()).mapNotNull(rows::optJSONObject) }.orEmpty()

internal fun JSONObject.folioNumber(field: String) = folioText(field)?.toBigDecimalOrNull()
internal fun JSONObject.fundCurrency() = folioText("currency") ?: "CNY"
internal fun JSONObject.fundMarketCny() = folioNumber("mv_cny") ?: folioNumber("mv")?.takeIf { fundCurrency() == "CNY" }
internal fun JSONObject.costAmount() = folioNumber("quantity")?.let { q -> folioNumber("cost_price")?.multiply(q) }

internal fun JSONObject.matchesHolding(term: String) = term.isEmpty() ||
    folioText("code")?.contains(term, ignoreCase = true) == true ||
    folioText("name")?.contains(term, ignoreCase = true) == true

internal enum class HoldingSort(val title: String, private val field: String = "") {
    CODE("证券代码"),
    MARKET("市值", "mv"),
    PNL("累计盈亏", "pnl"),
    RETURN("累计收益率", "pnl_pct"),
    DAILY_PNL("现持仓较昨收变动", "today_pnl"),
    FUND_DAILY_PNL("披露日盈亏", "today_pnl"),
    DAILY_CHANGE("报价日涨跌幅", "today_change_pct"),
    QUANTITY("数量", "quantity"),
    COST("成本金额");

    private class Key(val row: JSONObject, val code: String?, val amount: BigDecimal?)

    // Parse each decimal once per sort, including currency conversion and quantity × cost.
    fun sorted(rows: List<JSONObject>, ascending: Boolean, funds: Boolean = false): List<JSONObject> {
        if (rows.size < 2) return rows
        val keys = rows.map { row ->
            val amount = when (this) {
                CODE -> null
                MARKET -> if (funds) row.fundMarketCny() else row.folioNumber(field)
                COST -> if (funds) row.folioNumber("cost") else row.costAmount()
                else -> row.folioNumber(field)
            }
            Key(row, row.folioText("code"), amount)
        }
        val order = if (this == CODE) {
            val codes = nullsLast(if (ascending) naturalOrder<String>() else reverseOrder())
            compareBy<Key, String?>(codes) { it.code }
        } else {
            val numbers = nullsLast(if (ascending) naturalOrder<BigDecimal>() else reverseOrder())
            compareBy<Key, BigDecimal?>(numbers) { it.amount }.thenBy { it.code }
        }
        return keys.sortedWith(order).map { it.row }
    }
}

internal data class AllocationLeader(val row: JSONObject, val value: BigDecimal?)
internal data class StockAllocation(
    val market: Boolean,
    val count: Int,
    val total: BigDecimal?,
    val leaders: List<AllocationLeader>,
)

// The overview only renders three rows. Preserve source order for ties and keep missing costs last.
internal fun stockAllocation(rows: List<JSONObject>): StockAllocation {
    fun summarize(market: Boolean): StockAllocation {
        var total: BigDecimal? = BigDecimal.ZERO
        var count = 0
        val leaders = ArrayList<AllocationLeader>(4)
        for (row in rows) {
            val value = if (market) row.folioNumber("mv") else row.costAmount()
            if (value == null || value.signum() < 0) {
                if (market) continue
                total = null
            } else {
                total = total?.add(value)
            }
            count++
            val index = leaders.indexOfFirst { compareValues(value, it.value) > 0 }
            if (index >= 0) leaders.add(index, AllocationLeader(row, value))
            else if (leaders.size < 3) leaders.add(AllocationLeader(row, value))
            if (leaders.size > 3) leaders.removeAt(3)
        }
        return StockAllocation(market, count, total?.takeIf { it.signum() > 0 }, leaders)
    }
    return summarize(market = true).takeIf { it.total != null } ?: summarize(market = false)
}
