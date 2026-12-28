package com.shadow.app.life

import org.junit.Assert.*
import org.junit.Test

class CapturePaymentResultTest {
    private val current = CapturePaymentResult(
        "source_A","activity_a","wechat","linked","已验证","record_a",1,
        "38.00","38.00","bank_card","餐饮",null
    )

    @Test fun oldReceiptsNeverOverrideALiveConflictOrManualEdit() {
        val receipt = current.copy(outcome="created")
        assertEquals("已新增支出", current.title(receipt))
        assertEquals("已关联原账，未新增", current.title(current))
        assertEquals("已关联原账", current.title(null))
        for (old in listOf(receipt.copy(recordRevision=2),receipt.copy(sourceId="source_B"),
            receipt.copy(category="交通"),receipt.copy(recordAmount="6.00"),receipt.copy(amount="6.00"),
            receipt.copy(paymentMethod="cash"),
            receipt.copy(recordId="record_b"),receipt.copy(captureId="activity_b"))) {
            assertEquals("已关联原账", current.title(old))
        }
        assertEquals("待核对", current.copy(outcome="conflict").title(receipt))
        assertEquals("尚未入账", current.copy(outcome="unrecorded",recordId=null).title(receipt))
        assertEquals("仅保存材料", current.copy(outcome="saved",recordId=null).title(receipt))
    }

    @Test fun incompletePaymentsAppearInReviewAndConflictsTakePriority() {
        assertTrue(current.copy(outcome="unrecorded").matches("待核对"))
        assertTrue(current.copy(outcome="conflict").matches("待核对"))
        assertFalse(current.copy(outcome="conflict").matches("已关联账目"))
        assertFalse(current.copy(outcome="saved").matches("待核对"))
        assertTrue(current.matches("已关联账目"))
    }
    @Test fun refundReceiptsMustMatchBothTheRefundAndOriginalPayment() {
        val refund = current.copy(isRefund=true,relatedRecordId="original_a")
        val receipt = refund.copy(outcome="created")
        assertEquals("已新增退款", refund.title(receipt))
        assertEquals("已关联退款，未重复入账", refund.title(refund))
        assertEquals("已关联退款", refund.title(receipt.copy(relatedRecordId="original_b")))
        assertEquals("已关联退款", refund.title(receipt.copy(isRefund=false)))
        assertEquals("待核对", refund.copy(outcome="conflict").title(receipt))
    }
}
