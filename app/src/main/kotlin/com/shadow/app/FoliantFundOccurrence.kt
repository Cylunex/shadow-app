package com.shadow.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import org.json.JSONObject

internal enum class FundOccurrenceAction(val wire: String, val title: String) {
    Confirm("confirm", "确认实际成交"), Skip("skip", "跳过本期");
}

internal data class FundOccurrenceTarget(
    val id: String, val revision: String, val name: String, val execution: LocalDate, val remaining: BigDecimal,
    val actions: List<FundOccurrenceAction>,
)

private val fingerprint = Regex("[a-f0-9]{64}")

internal fun JSONObject.fundOccurrenceTarget(): FundOccurrenceTarget? {
    val id = folioText("occurrence_id")?.takeIf(fingerprint::matches) ?: return null
    val revision = folioText("revision")?.takeIf(fingerprint::matches) ?: return null
    val execution = runCatching { LocalDate.parse(folioText("execution_date")) }.getOrNull() ?: return null
    val remaining = folioNumber("amount")?.minus(folioNumber("confirmed_amount") ?: BigDecimal.ZERO) ?: return null
    val capabilities = optJSONArray("actions") ?: return null
    val actions = FundOccurrenceAction.entries.filter { action ->
        (0 until capabilities.length()).any { capabilities.optString(it) == action.wire }
    }
    return FundOccurrenceTarget(id, revision, folioText("name") ?: folioText("code") ?: "基金定投", execution, remaining, actions)
        .takeIf { it.actions.isNotEmpty() }
}

internal data class FundOccurrenceSelection(val target: FundOccurrenceTarget, val action: FundOccurrenceAction)

internal data class FundOccurrenceDecision(val occurrenceId: String, val action: FundOccurrenceAction, val requestKey: String, val body: JSONObject)

private val moneyTolerance = BigDecimal(".01")
private val externalId = Regex("[A-Za-z0-9._:-]{1,96}")
private val decimalInput = Regex("[0-9]+(\\.[0-9]+)?")

internal data class FundReceiptDraft(
    val amount: String = "", val nav: String = "", val shares: String = "", val fee: String = "",
    val application: String = "", val navDate: String = "", val confirmation: String = "", val settlement: String = "",
    val reference: String = "",
) {
    fun withApplicationDate(date: String) = copy(application = date,
        navDate = if (navDate == application) date else navDate, settlement = if (settlement == application) date else settlement)

    fun suggestedShares(): String? {
        val paid = amount.toBigDecimalOrNull() ?: return null
        val price = nav.toBigDecimalOrNull() ?: return null
        val charge = fee.toBigDecimalOrNull() ?: return null
        if (!decimalInput.matches(amount) || !decimalInput.matches(nav) || !decimalInput.matches(fee) ||
            paid <= charge || price.signum() <= 0) return null
        val shares = (paid - charge).divide(price, 4, RoundingMode.HALF_UP)
        return shares.takeIf { it.signum() > 0 && (paid - (price * it + charge).setScale(2, RoundingMode.HALF_UP)).abs() <= moneyTolerance }
            ?.stripTrailingZeros()?.toPlainString()
    }

    fun receipt(target: FundOccurrenceTarget, today: LocalDate = LocalDate.now(ZoneId.of("Asia/Shanghai"))): JSONObject {
        fun number(raw: String, places: Int, digits: Int, label: String, allowZero: Boolean = false): BigDecimal {
            val value = raw.toBigDecimalOrNull()?.stripTrailingZeros()
            require(value != null && decimalInput.matches(raw) && value.scale() <= places &&
                value.precision() + maxOf(0, -value.scale()) <= digits &&
                value.precision() - value.scale() <= digits - places && (allowZero || value.signum() > 0)) {
                "请填写有效的$label，最多 ${places} 位小数。"
            }
            return value
        }
        fun day(raw: String, label: String) = runCatching { LocalDate.parse(raw) }.getOrNull()
            ?: throw IllegalArgumentException("请选择$label。")
        val paid = number(amount, 2, 18, "实际金额")
        val price = number(nav, 6, 14, "成交净值")
        val units = number(shares, 4, 18, "成交份额")
        val charge = number(fee, 2, 18, "费用", allowZero = true)
        require(paid > charge && (paid - (price * units + charge).setScale(2, RoundingMode.HALF_UP)).abs() <= moneyTolerance) {
            "金额应与净值 × 份额 + 费用一致。"
        }
        require(paid <= target.remaining + moneyTolerance) { "实付金额超过本期剩余待确认金额。" }
        val applied = day(application, "申请日")
        val priced = day(navDate, "净值日")
        val confirmed = day(confirmation, "确认日")
        val settled = day(settlement, "扣款日")
        require(applied <= priced && priced <= confirmed && confirmed in target.execution..today && settled >= applied) {
            "请核对回执日期。申请日、净值日、确认日应顺序一致，扣款日应在申请日当天或之后。"
        }
        val source = reference.trim().takeIf { it.isNotEmpty() }
        require(source == null || externalId.matches(source)) { "回执编号最多 96 位，只能包含字母、数字及常用分隔符。" }
        return JSONObject().put("amount", paid.toPlainString()).put("nav", price.toPlainString())
            .put("shares", units.toPlainString()).put("fee", charge.toPlainString())
            .put("application_date", applied.toString()).put("nav_date", priced.toString())
            .put("confirmation_date", confirmed.toString()).put("settlement_date", settled.toString())
            .put("external_id", source)
    }

    companion object {
        fun from(target: FundOccurrenceTarget): FundReceiptDraft {
            val date = target.execution.toString()
            return FundReceiptDraft(amount = target.remaining.stripTrailingZeros().toPlainString(), fee = "0",
                application = date, navDate = date, settlement = date)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun FundOccurrenceDialog(selection: FundOccurrenceSelection, busy: Boolean, serverError: String?,
    close: () -> Unit, submit: (FundOccurrenceDecision) -> Unit) {
    val target = selection.target
    val action = selection.action
    var draft by remember(selection) { mutableStateOf(FundReceiptDraft.from(target)) }
    var problem by remember(selection) { mutableStateOf<String?>(null) }
    var lastRequest by remember(selection) { mutableStateOf<Pair<String, String>?>(null) }
    fun send() {
        problem = null
        val body = JSONObject().put("action", action.wire).put("revision", target.revision)
        if (action == FundOccurrenceAction.Confirm) {
            val receipt = try { draft.receipt(target) }
            catch (error: IllegalArgumentException) { problem = error.message; return }
            body.put("receipt", receipt)
        }
        val payload = body.toString()
        val key = lastRequest?.takeIf { it.first == payload }?.second ?: ("dca_" + UUID.randomUUID().toString().replace("-", ""))
        lastRequest = payload to key
        submit(FundOccurrenceDecision(target.id, action, key, body))
    }
    @Composable fun number(value: String, label: String, change: (String) -> Unit) {
        ShadowTextField(value, { change(it.take(24)) }, Modifier.fillMaxWidth(), enabled = !busy,
            label = { Text(label) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), imeAction = ImeAction.Next)
    }
    val installment = "${target.name} · ${shortDay(target.execution.toString())}"
    if (action == FundOccurrenceAction.Skip) {
        AlertDialog(onDismissRequest = { if (!busy) close() }, title = { Text(action.title) }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(installment)
                Text("跳过后，本期从待确认列表移除。")
                serverError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = { Button(onClick = ::send, enabled = !busy) { Text(if (busy) "处理中…" else "确认跳过") } },
            dismissButton = { TextButton(onClick = close, enabled = !busy) { Text("取消") } })
        return
    }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { !busy })
    ModalBottomSheet(onDismissRequest = { if (!busy) close() }, sheetState = sheet, sheetGesturesEnabled = !busy) {
        Column(Modifier.fillMaxHeight(.96f).navigationBarsPadding().imePadding().padding(start = 20.dp, end = 20.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(action.title, style = MaterialTheme.typography.headlineSmall)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(installment, style = MaterialTheme.typography.titleSmall)
                Text("剩余待确认 ${target.remaining.investmentAmount()} 元。请按渠道回执核对预填值。",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                number(draft.amount, "实际金额（元，含费用）") { draft = draft.copy(amount = it) }
                number(draft.fee, "费用（元）") { draft = draft.copy(fee = it) }
                number(draft.nav, "成交净值") { draft = draft.copy(nav = it) }
                number(draft.shares, "成交份额") { draft = draft.copy(shares = it) }
                draft.suggestedShares()?.takeIf { it.toBigDecimalOrNull() != draft.shares.toBigDecimalOrNull()?.stripTrailingZeros() }?.let { estimate ->
                    TextButton(onClick = { draft = draft.copy(shares = estimate) }, enabled = !busy) { Text("填入估算份额 $estimate") }
                }
                ShadowDateField(draft.application, "申请日", !busy, clearable = false, initialDate = target.execution) { draft = draft.withApplicationDate(it) }
                ShadowDateField(draft.navDate, "净值日", !busy, clearable = false, initialDate = target.execution) { draft = draft.copy(navDate = it) }
                ShadowDateField(draft.confirmation, "确认日", !busy, clearable = false, initialDate = target.execution) { draft = draft.copy(confirmation = it) }
                ShadowDateField(draft.settlement, "扣款日", !busy, clearable = false, initialDate = target.execution) { draft = draft.copy(settlement = it) }
                ShadowTextField(draft.reference, { draft = draft.copy(reference = it.take(96)) }, Modifier.fillMaxWidth(),
                    enabled = !busy, singleLine = true, label = { Text("渠道回执编号（选填）") })
            }
            (problem ?: serverError)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = close, enabled = !busy) { Text("取消") }
                Button(onClick = ::send, enabled = !busy) { Text(if (busy) "处理中…" else "确认入账") }
            }
        }
    }
}
