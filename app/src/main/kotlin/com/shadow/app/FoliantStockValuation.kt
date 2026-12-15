package com.shadow.app

import java.math.BigDecimal
import org.json.JSONObject

internal data class StockValuation(
    val marketValue: BigDecimal?,
    val marketLabel: String,
    val marketNotes: List<String>,
    val holdingPnl: BigDecimal?,
    val holdingPnlLabel: String,
    val dailyPnl: BigDecimal?,
    val dailyLabel: String,
)

internal fun JSONObject.tradingChange(): AssetChange? {
    val trading = optJSONObject("trading_day") ?: return null
    val day = shortDay(trading.folioText("date")) ?: return null
    val net = trading.folioNumber("net") ?: return null
    if (trading.optInt("trade_count") <= 0) return null
    return AssetChange(day, net, "", "股票损益（已扣成交费税）")
}

internal fun JSONObject.stockValuation(): StockValuation {
    val holdings = optJSONArray("holdings")
    val rows = holdings?.let { array -> List(array.length(), array::optJSONObject) }.orEmpty()
    val valued = rows.mapNotNull { row -> row?.folioNumber("mv")?.let { row to it } }
    val quoted = valued.map { it.first }.filter { it.folioText("valuation_basis") == "quote" }
    val current = optJSONObject("current_valuation")
    val snapshot = optJSONObject("valuation")
    val snapshotValue = snapshot?.folioNumber("total_mv")
    val snapshotDay = snapshot?.folioText("snap_date")
    val count = maxOf(rows.size, optInt("holdings_count", rows.size))
    val complete = count == valued.size && valued.isNotEmpty()
    val useRows = current != null || complete || quoted.isNotEmpty() || snapshotValue == null
    val empty = holdings != null && count == 0
    val marketValue = when {
        empty -> BigDecimal.ZERO
        current != null -> current.folioNumber("total_mv") ?: current.folioNumber("known_mv")
        useRows -> valued.takeIf { it.isNotEmpty() }?.sumOf { it.second }
        else -> snapshotValue
    }
    val partial = current?.folioText("status") == "partial" || useRows && valued.size in 1 until count
    val marketLabel = when {
        partial -> "已估值持仓市值"
        !useRows && !empty -> "组合快照市值"
        else -> "组合市值"
    }

    val quoteTimes = quoted.map { row ->
        row.folioText("quote_as_of")?.let(TradeTime::parse)?.takeUnless { it.day == "日期未提供" }
    }
    val quoteDays = quoteTimes.filterNotNull().map { it.day }.distinct()
    val newestQuoteDay = quoteDays.maxOrNull()
    val dailyValues = quoted.zip(quoteTimes).mapNotNull { (row, stamp) ->
        row.folioNumber("today_pnl").takeIf { stamp != null && stamp.day == newestQuoteDay }
    }
    val trading = tradingChange()
    val dailyPnl = trading?.amount ?: dailyValues.takeIf { it.isNotEmpty() }?.sumOf { it }
    val saved = valued.filter { it.first.folioText("valuation_basis") == "snapshot" }.map { it.first }
    val savedDay = saved.map { it.folioText("valuation_date") ?: snapshotDay }.distinct().singleOrNull()
    val notes = buildList {
        val abnormal = rows.count { it?.optBoolean("quote_anomaly") == true }
        if (abnormal > 0) add("已忽略 $abnormal 只异常报价")
        if (trading != null) add("${trading.date} · 按实际成交核算，不含账户分红和其他费用")
        if (empty) add("暂无股票持仓")
        else if (!useRows) add(shortDay(snapshotDay)?.let { "组合快照 $it" } ?: "快照日期未提供")
        else {
            if (quoted.isNotEmpty()) {
                val latest = quoteTimes.filterNotNull().maxByOrNull { it.day + it.time }
                add(when {
                    quoteDays.size > 1 -> "报价日期不一"
                    latest != null -> "最新报价 ${shortDay(latest.day)} ${latest.time.take(5)}"
                    else -> "报价时间未提供"
                })
                if (quoted.size < count) add("报价 ${quoted.size}/$count 只")
                if (dailyValues.isNotEmpty() && dailyValues.size < quoted.size) {
                    add("${shortDay(newestQuoteDay)} 较昨收变动覆盖 ${dailyValues.size}/$count 只")
                }
            }
            if (saved.isNotEmpty()) {
                val label = if (saved.size == count) "沿用持仓快照" else "部分持仓沿用快照"
                add(listOfNotNull(label, shortDay(savedDay)).joinToString(" "))
            }
            if (partial) add("已估值 ${valued.size}/$count 只")
        }
    }
    val pnlValues = if (useRows) valued.mapNotNull { it.first.folioNumber("pnl") } else emptyList()
    return StockValuation(
        marketValue, marketLabel, notes,
        holdingPnl = pnlValues.takeIf { it.isNotEmpty() }?.sumOf { it },
        holdingPnlLabel = if (pnlValues.size == count) "持仓盈亏" else "已知持仓盈亏",
        dailyPnl = dailyPnl,
        dailyLabel = trading?.metric ?: if (dailyValues.size == count) "现持仓较昨收变动" else "已报价持仓较昨收变动",
    )
}
