package com.shadow.app

import org.json.JSONObject
import java.time.LocalDate

internal data class FundNavProgress(
    val target: LocalDate, val closed: Boolean, val covered: Int, val pending: Int, val summary: String?,
    val asOf: LocalDate,
) {
    val dateLabel get() = if (closed) "休市 · 最近交易日 $target" else "交易日 $target"
    val coverage get() = "净值已更新 $covered / ${covered + pending} 只"
}

// Only the service has the trading calendar. Daily P&L can also include positions closed today.
internal fun JSONObject.fundNavProgress(): FundNavProgress? {
    val row = optJSONObject("nav_progress") ?: return null
    val target = row.folioDate("target") ?: return null
    val closed = row.opt("closed") as? Boolean ?: return null
    val covered = row.folioText("covered")?.toIntOrNull() ?: return null
    val pending = row.folioText("pending")?.toIntOrNull() ?: return null
    if (covered < 0 || pending < 0 || covered.toLong() + pending != optJSONArray("holdings")?.length()?.toLong()) return null
    val asOf = folioDate("as_of")
    if (asOf != null && (target > asOf || closed != (target < asOf))) return null
    return FundNavProgress(target, closed, covered, pending,
        (row.opt("summary") as? String)?.takeIf { it.isNotBlank() }?.take(400), asOf ?: target)
}

private fun JSONObject.folioDate(key: String) =
    folioText(key)?.let { raw -> runCatching { LocalDate.parse(raw) }.getOrNull() }

internal enum class DisclosureFilter(val label: String) {
    Overseas("境外待披露"), Review("披露待核对"),
}

internal data class FundDisclosure(val label: String, val filter: DisclosureFilter? = null)

private val navReasons = mapOf(
    "overseas_pending" to "境外正常待披露", "target_date_absent_at_source" to "来源未披露",
    "nav_overdue" to "净值披露超期", "nav_anomaly" to "净值数据异常", "calendar_unknown" to "交易日历待核",
    "source_unavailable" to "来源不可用", "actions_pending" to "分红拆分待核实", "deferred" to "本轮未处理",
)

internal fun JSONObject.fundDisclosure(progress: FundNavProgress?): FundDisclosure? {
    val reason = folioText("nav_status")
    val note = (opt("nav_note") as? String)?.takeIf { it.isNotBlank() }?.take(80)
    if (reason != null || note != null) return FundDisclosure(note ?: navReasons[reason] ?: "披露待核对",
        if (reason == "overseas_pending") DisclosureFilter.Overseas else DisclosureFilter.Review)

    // On a closed day the P&L state can still be pending even with the latest trading day's NAV.
    val state = folioText("state")
    if (state == "ready" || (state == "pending_disclosure" && progress?.closed == true &&
            !optBoolean("exited") && folioDate("nav_date")?.let { it in progress.target..progress.asOf } == true)) return FundDisclosure("已披露")
    val label = when (state) {
        "pending_disclosure" -> "待披露"
        "partial" -> "数据不全"
        "stale" -> "净值滞后"
        "error" -> "数据异常"
        "unsupported" -> "暂无估值支持"
        else -> return null
    }
    return FundDisclosure(label, DisclosureFilter.Review)
}
