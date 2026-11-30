package com.shadow.app.life

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

internal const val AFTER_SALE_SAVE = "money.save_return_case"
private val afterSaleIdPattern = Regex("[a-z][a-z0-9_]{7,127}")
internal fun afterSaleId(value: String) = value.also { require(afterSaleIdPattern.matches(it)) { "售后来源编号无效。" } }
private val decimalMoney = Regex("(?:0|[1-9]\\d{0,17})(?:\\.\\d{1,6})?")
private fun valueAmount(value: String, zero: Boolean = false): BigDecimal {
    val text = value.trim()
    require(decimalMoney.matches(text)) { "金额最多 18 位整数和 6 位小数。" }
    return text.toBigDecimal().also { require(zero || it.signum() > 0) { "预计退款须大于零。" } }
}

internal data class AfterSaleItem(val id: String, val record: String, val name: String, val currency: String, val lineAmount: String?) {
    companion object {
        fun price(raw: JSONObject) = AfterSaleItem(afterSaleId(raw.getString("id")), afterSaleId(raw.getString("record_id")),
            raw.getString("raw_name"),raw.getString("currency"), raw.managedText("line_amount").ifBlank { null })
        fun purchase(raw: JSONObject, id: String): List<AfterSaleItem> {
            val purchase = raw.getJSONObject("purchase")
            val record = afterSaleId(raw.getString("record_id"))
            check(raw.getString("kind") == "record" && raw.getString("state") == "confirmed" && purchase.getString("record_id") == record &&
                id in setOf(record, purchase.getString("id"))) { "这笔购买已无法办理售后。" }
            return raw.children("purchase_items").map { child ->
                check(child.getString("purchase_id") == purchase.getString("id")) { "商品不属于这笔购买。" }
                AfterSaleItem(afterSaleId(child.getString("id")),record,child.getString("raw_name"),purchase.getString("currency"),child.managedText("line_amount").ifBlank { null })
            }
        }
    }
}

internal data class AfterSaleRefund(val id: String, val total: String, val allocated: String, val available: String) {
    val needsReview get() = allocated.toBigDecimal().signum() > 0 && allocated.toBigDecimal() > available.toBigDecimal()
}
internal class AfterSaleCase(val raw: JSONObject) {
    val id = afterSaleId(raw.getString("id"))
    val product = AfterSaleItem(afterSaleId(raw.getString("purchase_item_id")),afterSaleId(raw.getString("record_id")),raw.getString("name"),raw.getString("currency"),null)
    val revision = raw.getInt("revision").also { require(it > 0) }
    val expected = raw.getString("expected_amount")
    val received = raw.getString("received")
    val remaining = raw.getString("remaining")
    val returned = raw.managedText("returned_on")
    val note = raw.managedText("note")
    val refunds = raw.children("refunds").map { row -> AfterSaleRefund(afterSaleId(row.getString("refund_entry_id")),row.getString("amount"),row.getString("allocated"),row.getString("available")) }
    val inactive = raw.optJSONArray("inactive_allocations")?.let { a -> (0 until a.length()).map { n ->
        val row = a.getJSONObject(n)
        afterSaleId(row.getString("refund_entry_id")) to row.getString("allocated")
    } }.orEmpty()
    val progress: String get() = when {
        refunds.any { it.needsReview } -> "分摊待核对"
        remaining.toBigDecimal().signum() < 0 -> "到账超出预计"
        remaining.toBigDecimal().signum() == 0 -> "已足额到账"
        received.toBigDecimal().signum() > 0 -> "部分到账"
        returned.isNotEmpty() -> "已寄回，待到账"
        else -> "待到账"
    }
    init {
        check(refunds.map { it.id }.toSet().size == refunds.size && product.currency.matches(Regex("[A-Z]{3}")))
        check(expected.toBigDecimal().subtract(received.toBigDecimal()).compareTo(remaining.toBigDecimal()) == 0)
    }
}

internal data class AfterSaleHistory(val revision: Int, val recordedAt: Instant)
internal data class AfterSaleDetail(val case: AfterSaleCase, val history: List<AfterSaleHistory>, val before: Int?) {
    companion object {
        fun read(raw: JSONObject, id: String, item: String?, record: String?, before: Int? = null): AfterSaleDetail {
            val rows = raw.children("items")
            check(rows.size == 1 && rows.single().getString("id") == id) { "当前生活账号无法查看这条售后。" }
            val value = AfterSaleCase(rows.single())
            check((item == null || value.product.id == item) && (record == null || value.product.record == record)) { "售后单与原商品不一致。" }
            val events = raw.children("history").map { AfterSaleHistory(it.getInt("revision"),Instant.parse(it.getString("recorded_at"))) }
            check(events.all { it.revision in 1..value.revision && (before == null || it.revision < before) } && events.zipWithNext().all { (a,b) -> a.revision > b.revision })
            val next = if (raw.isNull("next_history_before_revision")) null else raw.getInt("next_history_before_revision")
            check(next == null || next == events.lastOrNull()?.revision)
            return AfterSaleDetail(value,events,next)
        }
    }
}

internal fun afterSaleDraft(item: AfterSaleItem, case: AfterSaleCase?) = JSONObject()
    .put("item",item.id).put("record",item.record).put("name",item.name).put("currency",item.currency)
    .put("expected",case?.expected.orEmpty()).put("note",case?.note.orEmpty()).put("returned",case?.returned.orEmpty())
    .put("changes",JSONObject()).also { if (case != null) it.put("case",case.id).put("revision",case.revision) }

internal fun afterSaleCommand(draft: JSONObject, case: AfterSaleCase?): JournalCommand {
    val item = afterSaleId(draft.getString("item"))
    val money = valueAmount(draft.getString("expected"))
    val currency = draft.getString("currency")
    val input = JSONObject().put("purchase_item_id",item).put("currency",currency).put("expected_amount",money.toPlainString())
    val date = draft.getString("returned")
    if (date.isNotEmpty()) input.put("returned_on",runCatching { LocalDate.parse(date) }.getOrElse { throw IllegalArgumentException("请选择有效的寄回日期。") }.toString())
    val note = draft.getString("note").trim().also { require(it.length <= 2000) { "备注最多 2000 字。" } }
    if (note.isNotEmpty()) input.put("note",note)
    val changes = draft.getJSONObject("changes")
    if (case == null) check(!draft.has("case") && changes.length() == 0) { "缺少售后原单，无法提交。" }
    else {
        check(case.id == draft.getString("case") && case.product.id == item && case.product.record == draft.getString("record") &&
            case.product.currency == currency && case.revision == draft.getInt("revision")) { "售后已更新，请载入最新版后重新填写。" }
        input.put("case_id",case.id).put("expected_revision",case.revision)
        val delta = JSONArray()
        for (id in changes.keys().asSequence().sorted()) {
            val refund = case.refunds.singleOrNull { it.id == id } ?: error("这笔退款已不在当前账单中，请重新读取。")
            val allocation = valueAmount(changes.getString(id).ifBlank { "0" },zero = true)
            if (allocation.compareTo(refund.allocated.toBigDecimal()) == 0) continue
            require(allocation.signum() == 0 || allocation <= refund.available.toBigDecimal()) { "分摊金额超过该笔已到账退款的可用余额。" }
            delta.put(JSONObject().put("refund_entry_id",id).put("amount",allocation.toPlainString()))
        }
        require(delta.length() <= 100) { "每次最多调整 100 笔退款分摊。" }
        require(delta.length() > 0 || case.expected.toBigDecimal().compareTo(money) != 0 || date != case.returned || note != case.note) { "请先修改一项售后资料。" }
        input.put("allocation_changes",delta)
    }
    return JournalCommand(AFTER_SALE_SAVE,input)
}

internal fun afterSaleAck(raw: JSONObject, command: String, draft: JSONObject): Pair<String,Int> {
    check(raw.getString("protocol") == "shadow.execution-result" && raw.getString("command_id") == command &&
        raw.getString("status") == "committed" && raw.getString("capability") == AFTER_SALE_SAVE)
    val actual = raw.getJSONObject("actual_values")
    val id = afterSaleId(actual.getString("case_id"))
    val ref = raw.children("resources").single { it.getString("type") == "return_case" && it.getString("id") == id }
    val revision = actual.getInt("revision")
    check((draft.isNull("case") || id == draft.getString("case")) && revision == draft.optInt("revision",0) + 1 && revision == ref.getInt("revision"))
    return id to revision
}
