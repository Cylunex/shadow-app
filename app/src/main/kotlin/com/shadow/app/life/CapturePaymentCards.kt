package com.shadow.app.life

import android.app.KeyguardManager
import android.os.PowerManager
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shadow.app.Mark
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowRow
import com.shadow.life.PendingCommand
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

private fun JSONObject.paymentResult(): CapturePaymentResult? = runCatching {
    CapturePaymentResult(
        getString("source_id"), travelId(getString("capture_id")), getString("platform"),
        getString("outcome"), getString("reason"), travelText("record_id")?.let(::travelId),
        optInt("record_revision").takeIf { it > 0 }, travelText("amount"), travelText("record_amount"),
        travelText("payment_method"), travelText("category"), travelText("refund_observed"),
        travelText("related_record_id")?.let(::travelId), optString("entry_type") == "refund"
    )
}.getOrNull()

internal fun JSONObject.currentPayment() = optJSONObject("payment_result")?.paymentResult()?.let {
    if (optBoolean("conflict") && it.outcome != "conflict")
        it.copy(outcome = "conflict", reason = "来源有冲突，请对照付款原文与原账。")
    else it
}
internal fun JSONObject.ungroupedPayments() = optJSONArray("ungrouped_payments")?.let { rows ->
    (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.paymentResult() }
}.orEmpty()

internal fun JSONObject.paymentReceipt(captureId: String, sourceId: String) = runCatching {
    val rows = JSONArray(getString("payment_results"))
    require(rows.length() in 1..100)
    (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.paymentResult() }
        .singleOrNull { it.captureId == captureId && it.sourceId == sourceId }
}.getOrNull()

internal fun JSONObject.matchesOrderFilter(filter: String): Boolean {
    if (optBoolean("conflict")) return filter != "已关联账目"
    currentPayment()?.let { return it.matches(filter) }
    // Older responses describe the external payment, with no guarantee it reached the ledger.
    return when (filter) {
        "待核对" -> travelText("status") == "unknown" ||
            runCatching { JSONObject(getString("fields")).opt("complete") == false }.getOrDefault(false) ||
            travelText("status") == "paid" && travelText("platform") in setOf("wechat","alipay") && isNull("record_id")
        "已关联账目" -> !isNull("record_id")
        else -> true
    }
}

@Composable internal fun PaymentFacts(result: CapturePaymentResult, receipt: CapturePaymentResult? = null) {
    val heading = result.title(receipt)
    val meta = listOfNotNull(capturePlatforms[result.platform], correctionPaymentMethods[result.paymentMethod],
        result.category).joinToString(" · ")
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(heading, style = MaterialTheme.typography.titleMedium,
            color = if (result.matches("待核对")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        if (meta.isNotBlank()) DataCaption(meta)
        val amounts = listOfNotNull(
            result.amount?.let { if (result.isRefund) "本次退款 $it" else "材料实付 $it" },
            result.recordAmount?.let { "账目金额 $it" }
        ).joinToString(" · ")
        if (amounts.isNotBlank()) Text(amounts)
        result.refundObserved?.let { Text("累计已退观察 $it，到账以退款流水为准") }
        if (result.outcome != "linked" && result.reason.isNotBlank() && result.reason != heading) Text(result.reason)
    }
}

@Composable internal fun UngroupedPaymentCard(result: CapturePaymentResult, open: () -> Unit) {
    ShadowCard(onClick = open, padding = 14.dp) {
        PaymentFacts(result)
        DataCaption("查看付款原文")
    }
}

private data class PaymentNotice(
    val state: String,
    val receipt: CapturePaymentResult? = null,
    val current: CapturePaymentResult? = null,
    val legacyCapture: String? = null,
)

private fun ShadowApp.unlockedForPayment() = getSystemService(PowerManager::class.java).isInteractive &&
    !getSystemService(KeyguardManager::class.java).isKeyguardLocked

private suspend fun recentPayment(
    app: ShadowApp, owner: ProductSession, command: PendingCommand, day: LocalDate,
): PaymentNotice? = withContext(Dispatchers.IO) {
    app.checkLifeAccount(owner)
    if (command.accountId != owner.accountId || command.subjectId != owner.subjectId ||
        Instant.ofEpochMilli(command.createdAt).atZone(ZoneId.systemDefault()).toLocalDate() != day ||
        !app.unlockedForPayment()) return@withContext null
    if (command.state != "committed") return@withContext PaymentNotice(command.state)
    val ack = JSONObject(app.queue.receiptBody(command))
    check(ack.getString("protocol") == "shadow.execution-result" && ack.getString("status") == "committed" &&
        ack.getString("command_id") == command.commandId && ack.getString("capability") == command.capability)
    val source = JSONObject(app.queue.commandBody(command)).getJSONObject("input").getJSONArray("items")
    check(source.length() == 1)
    val sourceId = source.getJSONObject(0).getString("source_id")
    val id = ack.travelRows("resources").single { it.getString("type") == "activity_capture" }.getString("id")
    val receipt = ack.getJSONObject("actual_values").paymentReceipt(id, sourceId)
    val page = CapturePage("activity_capture", id)
    val live = page.read(captureRead(app, owner, page.path))
    check(live.getString("source_id") == sourceId)
    val current = live.currentPayment()
    if (current != null) check(current.captureId == id && current.sourceId == sourceId)
    app.checkLifeAccount(owner)
    if (!app.unlockedForPayment()) return@withContext null
    if (current == null) PaymentNotice(command.state, legacyCapture = id)
    else PaymentNotice(command.state, receipt, current)
}

/** Only the newest local payment is featured. A late receipt from an older command cannot replace it. */
@Composable internal fun RecentPayment(
    app: ShadowApp, owner: ProductSession, day: LocalDate, revision: Int, open: (String?) -> Unit,
) {
    val rows by remember(owner) { app.database.commands().observeRecentCaptures(owner.accountId, owner.subjectId) }
        .collectAsStateWithLifecycle(emptyList())
    val command = rows.firstOrNull { it.capability == "life.ingest_activity" && it.commandId.startsWith("cmd_payment_") } ?: return
    var notice by remember(owner, command, day, revision) { mutableStateOf<PaymentNotice?>(null) }
    LaunchedEffect(owner, command, day, revision) {
        notice = try { recentPayment(app,owner,command,day) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
    }
    val item = notice ?: return
    val current = item.current
    if (item.legacyCapture != null) {
        ShadowRow(Mark.Money, "已同步付款材料", "查看原文并核对账目", open = { open(item.legacyCapture) })
    } else if (current == null) {
        val pending = when (item.state) {
            "failed", "blocked" -> "付款材料同步遇到问题"
            "unknown" -> "付款材料待核对回执"
            else -> "付款材料已存手机，待同步"
        }
        ShadowRow(Mark.Money, pending, "查看同步", open = { open(null) })
    } else Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        PaymentFacts(current,item.receipt)
        TravelButton("查看付款原文及记账记录") { open(current.captureId) }
    }
}
