package com.shadow.app.life

import androidx.core.net.toUri
import com.shadow.auth.OidcConnections
import com.shadow.bot.ApiFailure
import com.shadow.life.BuildConfig
import com.shadow.life.InvestmentEvidence
import com.shadow.life.InvestmentScene
import com.shadow.life.ProductSession
import com.shadow.life.SessionRefresh
import com.shadow.life.ShadowApp
import com.shadow.life.fresh
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal class CapturedTradeImport(val body: JSONObject, val count: Int, val key: String)

internal fun ProductSession.captureUsesShadowSession(): Boolean =
    oidcSub.isNotBlank() && issuer == BuildConfig.SHADOW_OIDC_ISSUER && issuer.isNotBlank() &&
        apiBase.trimEnd('/') == BuildConfig.SHADOW_API_BASE.trimEnd('/')

internal suspend fun CapturedTradeImport.record(app: ShadowApp, owner: ProductSession): JSONObject = withContext(Dispatchers.IO) {
    val base = URI(owner.apiBase.trimEnd('/'))
    check(owner.captureUsesShadowSession() && base.scheme == "https" && base.host != null && base.rawUserInfo == null &&
        base.path.isEmpty() && base.query == null && base.fragment == null)
    fun checkOwner() {
        val active = app.sessions.active()
        check(active?.accountId == owner.accountId && active.subjectId == owner.subjectId && active.generation == owner.generation) {
            "Shadow 登录账号已切换。"
        }
    }
    checkOwner()
    val session = when (val fresh = app.sessions.fresh(owner.accountId, app)) {
        is SessionRefresh.Ready -> fresh.value
        SessionRefresh.ReauthRequired -> throw ApiFailure(401, "Shadow 登录已失效，请回到账号页登录。")
        SessionRefresh.Retryable -> throw java.io.IOException("暂时无法刷新 Shadow 登录。")
    }
    checkOwner()
    val connection = OidcConnections.openConnection("$base/api/life/foliant/trades/capture".toUri())
    try {
        val bytes = body.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= 96_000)
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Authorization", "Bearer ${session.accessToken}")
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("Content-Type", "application/json")
        connection.setRequestProperty("Idempotency-Key", key)
        connection.setFixedLengthStreamingMode(bytes.size)
        connection.outputStream.use { it.write(bytes) }
        val status = connection.responseCode
        if (status != 200) {
            val detail = if (status == 409 || status == 422) runCatching {
                connection.errorStream?.use { JSONObject(it.captureResponse()).opt("detail") as? String }
            }.getOrNull()?.take(200) else null
            throw ApiFailure(status, when (status) {
                401 -> "当前 Shadow 登录未通过验证，请回到账号页查看登录状态。"
                403 -> "当前账号未绑定这个 Foliant 账本。"
                404 -> "当前服务尚未启用 Shadow 成交录入。"
                409, 422 -> detail ?: "请核对采集的成交，再重试录入。"
                else -> "暂未确认 Foliant 入账，可以重试。"
            })
        }
        checkOwner()
        JSONObject(connection.inputStream.use { it.captureResponse() })
    } finally { connection.disconnect() }
}

private fun InputStream.captureResponse(): String {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(4096)
    while (true) {
        val read = read(buffer)
        if (read < 0) break
        require(output.size() + read <= 16_384) { "成交回执超出限制。" }
        output.write(buffer, 0, read)
    }
    return output.toString("UTF-8")
}

private val fullDate = Regex("[0-9]{4}[-/.][0-9]{1,2}[-/.][0-9]{1,2}")
private val fullTime = Regex("[0-9]{1,2}:[0-9]{2}:[0-9]{2}")
private val tradeTimestamp = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ssXXX")

internal fun InvestmentEvidence.needsTradeDate(excluded: Set<Int> = emptySet()): Boolean {
    val fields = fieldNames
    val dateIndex = fields.indexOf("成交日期")
    return !todayTrades && "成交时间" in fields &&
        rows.withIndex().any { (index, row) -> index !in excluded && (dateIndex < 0 || !fullDate.matches(row[dateIndex])) }
}

internal fun InvestmentEvidence.capturedTradeImport(confirmedDate: LocalDate? = null, excluded: Set<Int> = emptySet(),
    charges: Map<Int, TradeCharges> = emptyMap()): CapturedTradeImport {
    require(scene == InvestmentScene.Trades) { "这份资料需要是同花顺成交列表。" }
    val fields = fieldNames
    require(excluded.all { it in rows.indices } && excluded.size < rows.size) { "请至少选择一笔成交录入。" }
    val result = rows.mapIndexedNotNull { index, row ->
        if (index in excluded) return@mapIndexedNotNull null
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
            else -> throw IllegalArgumentException("第 ${index + 1} 行的方向无法录入，请点「选择录入行或填写费税」跳过该行。")
        }
        val timestamp = tradeDate.atTime(LocalTime.parse(time.padStart(8, '0'))).atOffset(ZoneOffset.ofHours(8))
        fun charge(raw: String?, label: String): String? {
            val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            require(Regex("[0-9]{1,14}([.][0-9]{1,4})?").matches(value)) {
                "第 ${index + 1} 行的$label 需为非负金额，最多 14 位整数、4 位小数。"
            }
            return value.toBigDecimal().stripTrailingZeros().toPlainString()
        }
        JSONObject().put("name", cells["名称"]).put("code", cells["代码"]?.substringBefore('.'))
            .put("trade_time", tradeTimestamp.format(timestamp)).put("trade_type", direction)
            .put("quantity", quantityInt).put("price", price.stripTrailingZeros().toPlainString())
            .put("amount", amount?.stripTrailingZeros()?.toPlainString())
            .put("commission", charge(charges[index]?.commission, "佣金"))
            .put("tax", charge(charges[index]?.tax, "印花税"))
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
    val rows = body.getJSONArray("rows")
    val hasCharges = (0 until rows.length()).any { rows.getJSONObject(it).run { has("commission") || has("tax") } }
    return "Foliant 已新增 $imported 笔，跳过已录入 $skipped 笔。" +
        if (skipped > 0 && hasCharges) "已有成交的费税未修改。" else ""
}
