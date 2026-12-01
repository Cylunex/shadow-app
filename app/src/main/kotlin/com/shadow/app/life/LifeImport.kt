package com.shadow.app.life

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONObject

internal const val IMPORT_STAGE = "money.stage_import"
internal const val IMPORT_FILE = "money.import_file"
internal const val IMPORT_RESOLVE = "money.resolve_import_candidate"
internal val importPlatforms = linkedMapOf("" to "自动识别", "generic" to "通用账单", "alipay" to "支付宝", "wechat" to "微信", "meituan" to "美团", "jd" to "京东", "taobao" to "淘宝")
internal val importKinds = linkedMapOf("expense" to "支出", "income" to "收入", "refund" to "退款")
internal val importPayments = linkedMapOf("" to "未指定", "alipay" to "支付宝", "wechat" to "微信", "jd_pay" to "京东支付", "jd_baitiao" to "京东白条", "huabei" to "花呗", "gift_card" to "礼品卡", "cash" to "现金", "bank_card" to "银行卡", "bank_transfer" to "银行转账", "mixed" to "组合支付", "other" to "其他")
private val importIdPattern = Regex("[a-z][a-z0-9_]{7,127}")
internal fun importId(id: String) = id.also { require(importIdPattern.matches(it)) { "账单来源编号无效。" } }
internal fun JSONObject.importText(key: String): String? = if (isNull(key)) null else getString(key).takeIf(String::isNotBlank)
internal fun JSONObject.importStrings(key: String): List<String> = getJSONArray(key).let { a -> (0 until a.length()).map(a::getString) }

internal data class ImportCandidate(val raw: JSONObject) {
    val id = importId(raw.getString("id"))
    val position = raw.getInt("position")
    val revision = raw.getInt("revision").also { require(it > 0) }
    val status = raw.getString("status").also { require(it in setOf("pending","invalid","confirmed","ignored")) }
    val proposed = raw.getJSONObject("proposed")
    val issues = raw.importStrings("issues")
    val warnings = raw.importStrings("warnings")
    val original = raw.importText("linked_record_id")?.let(::importId)
    val duplicateRecord = raw.importText("duplicate_of_record_id")?.let(::importId)
    val duplicateCandidate = raw.importText("duplicate_of_candidate_id")?.let(::importId)
    val editable get() = status in setOf("pending","invalid")
    val bulkConfirmable get() = status == "pending" && proposed.importText("entry_type") in listOf("expense","income") &&
        issues.isEmpty() && warnings.isEmpty() && duplicateRecord == null && duplicateCandidate == null
}
internal data class ImportBatch(val header: JSONObject, val rows: List<ImportCandidate>) {
    val id = importId(header.getString("id"))
    fun exact(id: String) = rows.singleOrNull { it.id == id } ?: error("本批次中找不到这条候选账目。")
    companion object {
        fun read(value: JSONObject, id: String): ImportBatch {
            val header = value.getJSONObject("batch")
            require(header.getString("id") == importId(id)) { "返回的账单批次与入口不一致。" }
            val rows = value.children("candidates").map(::ImportCandidate)
            require(rows.size <= 500 && rows.size == header.getInt("total") && rows.distinctBy { it.id }.size == rows.size) { "批次中的候选账目不完整。" }
            return ImportBatch(header, rows)
        }
    }
}
internal fun importFileStatus(value: JSONObject, id: String, hash: String? = null): JSONObject {
    require(value.getString("file_id") == importId(id) && (hash == null || hash == value.getString("sha256")) &&
        value.getString("sha256").matches(Regex("[0-9a-f]{64}")) && value.getString("status") in setOf("completed","needs_input")) { "无法核对账单原件。" }
    importId(value.getString("asset_version_id"))
    val batches = value.children("batches").map { importId(it.getString("batch_id")) }
    require(batches.distinct() == batches)
    return value
}
internal fun importSourceOptions(name: String, platform: String, account: String, zone: String): JSONObject {
    require(name.isNotBlank() && name.length <= 200 && account.trim().length <= 200 && platform in importPlatforms) { "请核对文件名、平台与来源账户。" }
    require(runCatching { ZoneId.of(zone) }.isSuccess) { "请输入有效时区，如 Asia/Shanghai。" }
    return JSONObject().put("source_name",name).put("time_zone",zone).apply {
        if (platform.isNotBlank()) put("platform",platform)
        if (account.isNotBlank()) put("source_account",account.trim())
    }
}
internal fun importDecision(row: ImportCandidate, revision: Int, decision: String, edits: JSONObject = JSONObject(), original: String? = null,
                            remember: Boolean = false, reason: String): JournalCommand {
    require(row.editable && revision == row.revision) { "候选已变化，请读取最新版本后再处理。" }
    val note = reason.trim()
    require(note.length in 1..500 && decision in setOf("confirm","ignore")) { "请填写 1 至 500 字的处理说明。" }
    val input = JSONObject().put("candidate_id",row.id).put("expected_revision",revision).put("decision",decision).put("reason",note)
    if (decision == "ignore") return JournalCommand(IMPORT_RESOLVE, input)
    require(row.duplicateRecord == null) { "账本中已有相同交易，可查看原交易或忽略此行。" }
    val diff = JSONObject()
    fun value(key: String) = if (edits.has(key)) edits.importText(key)?.trim() else row.proposed.importText(key)
    val type = value("entry_type")
    require(type in importKinds) { "请选择收支类型。" }
    val amount = runCatching { BigDecimal(value("amount").orEmpty()).setScale(2,RoundingMode.UNNECESSARY) }.getOrNull()
    require(amount != null && amount.signum() > 0 && amount.precision() <= 18) { "金额须大于零，且至多有两位小数。" }
    require(runCatching { LocalDate.parse(value("occurred_on")); ZoneId.of(value("time_zone")) }.isSuccess) { "请核对交易日期和时区。" }
    require(value("currency") == "CNY") { "请核对来源币种，并明确填写折算后的人民币金额。" }
    for (key in edits.keys()) {
        val text = value(key)
        val normalized: Any = when (key) {
            "amount" -> amount.toPlainString()
            "currency", "entry_type", "occurred_on", "time_zone" -> requireNotNull(text)
            "occurred_at" -> { require(text == null || runCatching { Instant.parse(text) }.isSuccess) { "交易时刻须含时区，例如 2026-11-30T08:00:00Z。" }; text ?: JSONObject.NULL }
            "payment_method" -> { require(text == null || text in importPayments); text ?: JSONObject.NULL }
            "counterparty", "category", "note" -> {
                val limit = when (key) { "counterparty" -> 200; "category" -> 80; else -> 2000 }
                require((text?.length ?: 0) <= limit) { "更正内容过长。" }; text ?: JSONObject.NULL
            }
            else -> error("不支持的更正字段。")
        }
        if (normalized.toString() != row.proposed.opt(key)?.toString() || key == "currency" && "unsupported_currency" in row.issues)
            diff.put(key,normalized)
    }
    if (diff.length() > 0) input.put("corrections",diff)
    if (type == "refund") input.put("original_entry_id",importId(requireNotNull(original) { "请先选择退款对应的原支出。" }))
    if (remember) input.put("remember_rule",true)
    return JournalCommand(IMPORT_RESOLVE,input)
}
internal data class ImportAck(val cap: String, val id: String, val batch: String?, val revision: Int, val status: String?, val duplicate: Boolean)
internal fun importAck(json: JSONObject, command: String, plan: JSONObject): ImportAck {
    val cap = plan.getString("cap")
    require(json.getString("protocol") == "shadow.execution-result" && json.getString("status") == "committed" &&
        json.getString("command_id") == command && json.getString("capability") == cap) { "服务端回执来源不一致。" }
    val actual = json.getJSONObject("actual_values")
    val (field, type) = when (cap) {
        IMPORT_STAGE -> "batch_id" to "money_import_batch"
        IMPORT_FILE -> "file_id" to "money_import_file"
        IMPORT_RESOLVE -> "candidate_id" to "money_import_candidate"
        else -> error("未知的导入回执。")
    }
    val id = importId(actual.getString(field))
    val rev = json.children("resources").single { it.getString("type") == type && it.getString("id") == id }.getInt("revision")
    val batch = actual.importText("batch_id")?.let(::importId)
    val status = actual.importText("status")
    if (cap == IMPORT_RESOLVE) require(id == plan.getString("row") && batch == plan.getString("batch") &&
        rev == plan.getInt("rev") + 1 && status == if (plan.getString("decision") == "confirm") "confirmed" else "ignored") { "无法核对此行的处理结果。" }
    return ImportAck(cap,id,batch,rev,status,actual.optBoolean("duplicate_source"))
}
