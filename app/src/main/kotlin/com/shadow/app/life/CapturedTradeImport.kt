package com.shadow.app.life

import com.shadow.life.InvestmentEvidence
import com.shadow.life.InvestmentScene
import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import org.json.JSONArray
import org.json.JSONObject

internal class CapturedTradeImport(val body: JSONObject, val count: Int, val key: String)

private val fullDate = Regex("[0-9]{4}[-/.][0-9]{1,2}[-/.][0-9]{1,2}")
private val fullTime = Regex("[0-9]{1,2}:[0-9]{2}:[0-9]{2}")
private val tradeTimestamp = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ssXXX")

internal fun InvestmentEvidence.needsTradeDate(): Boolean {
    val fields = fieldNames
    val dateIndex = fields.indexOf("成交日期")
    return !todayTrades && "成交时间" in fields &&
        (dateIndex < 0 || rows.any { !fullDate.matches(it[dateIndex]) })
}

internal fun InvestmentEvidence.capturedTradeImport(confirmedDate: LocalDate? = null): CapturedTradeImport {
    require(scene == InvestmentScene.Trades) { "这份资料需要是同花顺成交列表。" }
    val fields = fieldNames
    val result = rows.mapIndexed { index, row ->
        val cells = fields.zip(row).toMap()
        fun number(value: String?) = value?.replace(",", "")?.removePrefix("¥")?.removePrefix("￥")
            ?.trim()?.removeSuffix("元")?.removeSuffix("股")?.removeSuffix("份")?.toBigDecimalOrNull()
        val rawDate = cells["成交日期"]
        val time = cells["成交时间"]
        val tradeDate = when {
            rawDate != null && fullDate.matches(rawDate) -> {
                val parts = rawDate.split('-', '/', '.').map(String::toInt)
                LocalDate.of(parts[0], parts[1], parts[2])
            }
            rawDate == null && todayTrades -> date
            rawDate == null && confirmedDate != null -> confirmedDate
            rawDate != null && confirmedDate != null && java.time.MonthDay.from(confirmedDate) == runCatching {
                val parts = rawDate.split('-', '/', '.').map(String::toInt)
                java.time.MonthDay.of(parts[0], parts[1])
            }.getOrNull() -> confirmedDate
            else -> throw IllegalArgumentException("第 ${index + 1} 行缺少完整成交日期。可在同花顺打开「当日成交」重新采集。")
        }
        require(time != null && fullTime.matches(time)) { "第 ${index + 1} 行缺少精确到秒的成交时间。" }
        val quantity = number(cells["成交数量"] ?: cells["成交股数"])
        val quantityInt = runCatching { quantity?.intValueExact() }.getOrNull()
        val price = number(cells["成交价"] ?: cells["成交均价"])
        require(quantityInt != null && quantityInt > 0 && price != null && price.signum() > 0) {
            "第 ${index + 1} 行的成交数量或价格无效。"
        }
        val amount = number(cells["成交金额"])
        require(cells["成交金额"] == null || amount != null) { "第 ${index + 1} 行成交额无效。" }
        val direction = when (cells["方向"]) {
            "买", "买入", "证券买入" -> "买入"
            "卖", "卖出", "证券卖出" -> "卖出"
            else -> throw IllegalArgumentException("第 ${index + 1} 行缺少买卖方向。")
        }
        val timestamp = tradeDate.atTime(LocalTime.parse(time.padStart(8, '0'))).atOffset(ZoneOffset.ofHours(8))
        JSONObject().put("name", cells["名称"]).put("code", cells["代码"]?.substringBefore('.'))
            .put("trade_time", tradeTimestamp.format(timestamp)).put("trade_type", direction)
            .put("quantity", quantityInt).put("price", price.stripTrailingZeros().toPlainString())
            .put("amount", amount?.stripTrailingZeros()?.toPlainString())
            .put("broker_execution_id", cells["成交编号"]).put("broker_order_id", cells["合同编号"])
    }
    val body = JSONObject().put("rows", JSONArray(result))
    val digest = MessageDigest.getInstance("SHA-256").digest(body.toString().toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
    return CapturedTradeImport(body, result.size, "ths_$digest")
}

internal fun CapturedTradeImport.summary(receipt: JSONObject): String {
    val imported = receipt.optInt("imported", -1)
    val skipped = receipt.optInt("skipped_existing", -1)
    require(receipt.optString("status") == "complete" && imported in 0..count && skipped == count - imported) {
        "暂未确认 Foliant 入账，可以重试。"
    }
    return "Foliant 已新增 $imported 笔，跳过已录入 $skipped 笔。"
}
