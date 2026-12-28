package com.shadow.app.life

/** Receipt outcomes describe one command. Only a fresh server read can describe the current ledger. */
internal data class CapturePaymentResult(
    val sourceId: String,
    val captureId: String,
    val platform: String,
    val outcome: String,
    val reason: String,
    val recordId: String?,
    val recordRevision: Int?,
    val amount: String?,
    val recordAmount: String?,
    val paymentMethod: String?,
    val category: String?,
    val refundObserved: String?,
    val relatedRecordId: String? = null,
    val isRefund: Boolean = false,
) {
    fun matches(filter: String): Boolean = when (filter) {
        "待核对" -> outcome == "unrecorded" || outcome == "conflict"
        "已关联账目" -> outcome == "linked" && recordId != null
        else -> true
    }

    fun title(receipt: CapturePaymentResult? = null): String = when (outcome) {
        "conflict" -> "待核对"
        "unrecorded" -> "尚未入账"
        "saved" -> "仅保存材料"
        "linked" -> when {
            recordId == null -> "待核对"
            receipt == null || receipt.sourceId != sourceId || receipt.captureId != captureId ||
                receipt.platform != platform || receipt.recordId != recordId || recordRevision == null ||
                receipt.recordRevision != recordRevision || receipt.recordAmount != recordAmount ||
                receipt.amount != amount || receipt.category != category || receipt.paymentMethod != paymentMethod ||
                receipt.refundObserved != refundObserved || receipt.isRefund != isRefund ||
                receipt.relatedRecordId != relatedRecordId -> if (isRefund) "已关联退款" else "已关联原账"
            isRefund && receipt.outcome == "created" -> "已新增退款"
            isRefund -> "已关联退款，未重复入账"
            receipt.outcome == "created" -> "已新增支出"
            receipt.outcome == "linked" -> "已关联原账，未新增"
            else -> "已关联原账"
        }
        else -> "待核对"
    }
}
