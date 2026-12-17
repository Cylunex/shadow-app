package com.shadow.app.life

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

internal fun measurementCorrection(target: DayRecordTarget, record: JSONObject): RecoveredForm {
    val fact = record.getJSONObject("fact")
    check(target.domain == "health" && target.kind == "measurement" && record.getString("kind") == "measurement" &&
        fact.getString("id") == target.id && record.isNull("raw") && fact.isNull("raw_id") &&
        fact.optBoolean("effective", true)) { "原记录不是可更正的手动测量。" }
    val revision = fact.getInt("revision")
    require(revision > 0)
    val labels = linkedMapOf("primary" to "测量值", "secondary" to "原单位", "option" to "自定义标签",
        "date" to "发生日期", "note" to "备注", "reason" to "更正说明")
    val defaults = mapOf("metric" to fact.getString("metric"), "primary" to fact.getString("value"), "secondary" to fact.getString("unit"),
        "option" to fact.mealText("label").orEmpty(), "date" to fact.getString("occurred_on"),
        "note" to fact.mealText("note").orEmpty(), "reason" to "", "revision" to revision.toString(),
        "canChangeDate" to fact.isNull("occurred_at").toString(),
        "canVoid" to fact.optBoolean("can_void").toString())
    return RecoveredForm("更正手动测量", labels, defaults, target) { values ->
        val day = LocalDate.parse(values.getValue("date"))
        val at = fact.mealText("occurred_at")
        val zone = ZoneId.of(fact.getString("time_zone"))
        require(at == null || Instant.parse(at).atZone(zone).toLocalDate() == day) { "有精确时间的测量不能改到其他日期。" }
        val value = measurementValue(fact.getString("metric"), values.getValue("primary"))
        val reason = values["reason"].orEmpty().trim()
        require(reason.length in 1..500) { "请填写更正原因。" }
        val unit = values.getValue("secondary").trim()
        require(unit.length in 1..32)
        val input = JSONObject().put("measurement_id", target.id).put("expected_revision", revision)
            .put("metric", fact.getString("metric")).put("value", value)
            .put("unit", unit).put("time_zone", zone.id).put("occurred_on", day.toString())
            .put("occurred_at", at).put("reason", reason)
        values["option"]?.trim()?.takeIf { it.isNotEmpty() }?.let { input.put("label", it) }
        values["note"]?.trim()?.takeIf { it.isNotEmpty() }?.let { input.put("note", it) }
        val clear = listOf("label" to "option", "note" to "note").mapNotNull { (field, key) ->
            field.takeIf { !defaults[key].isNullOrBlank() && values[key]?.isBlank() == true }
        }
        if (clear.isNotEmpty()) input.put("clear_fields", org.json.JSONArray(clear))
        JournalCommand("health.correct_measurement", input)
    }
}

internal fun visitCorrection(target: DayRecordTarget, record: JSONObject): RecoveredForm? {
    if (target.kind != "visit" || target.domain != "travel") return null
    val visit = if (target.parentId == null) record else {
        if (record.optJSONObject("trip")?.optString("id") != target.parentId) return null
        record.optJSONArray("visits")?.mealRows()?.singleOrNull { it.optString("id") == target.id } ?: return null
    }
    if (!visit.optBoolean("can_edit") || visit.optString("id") != target.id ||
        visit.mealText("trip_id") != target.parentId || visit.optInt("revision") <= 0) return null
    val defaults = mapOf("primary" to visit.getString("place_name"), "note" to visit.mealText("note").orEmpty(),
        "revision" to visit.getInt("revision").toString(), "canVoid" to "true")
    return RecoveredForm("更正到访", mapOf("primary" to "地点名称"), defaults, target) { values ->
        val title = values.getValue("primary").trim()
        require(title.length in 1..200) { "请填写地点名称，最多 200 字。" }
        val input = editIdentity(target, defaults, values.getValue("reason")).put("place_name", title)
        values["note"]?.trim()?.let { input.put("note", it) }
        JournalCommand("travel.correct_visit", input)
    }
}

private fun editIdentity(target: DayRecordTarget, base: Map<String,String>, reason: String): JSONObject {
    require(reason.trim().length in 1..500) { "请填写原因。" }
    return JSONObject().put("record_id", target.id).put("expected_revision", base.getValue("revision").toInt())
        .put("reason", reason.trim())
}

internal fun RecoveredForm.voidCommand(reason: String): JournalCommand {
    val target = requireNotNull(source)
    require(defaults["canVoid"] == "true")
    val capability = when (target.kind) {
        "measurement" -> "health.void_measurement"
        "visit" -> "travel.void_visit"
        else -> error("不支持作废该记录。")
    }
    return JournalCommand(capability, editIdentity(target, defaults, reason))
}

private fun primaryChanged(visit: Boolean, primary: String, original: String): Boolean {
    if (visit) return primary.trim() != original.trim()
    val value = normalizeLifeAmountInput(primary).trim().toBigDecimalOrNull() ?: return true
    return original.trim().toBigDecimalOrNull()?.compareTo(value) != 0
}

private fun primaryError(visit: Boolean, primary: String, base: Map<String, String>): String? {
    if (visit) return if (primary.trim().length in 1..200) null else "请填写地点名称，最多 200 字。"
    return try {
        measurementValue(base.getValue("metric"), primary)
        null
    } catch (invalid: IllegalArgumentException) { invalid.message }
}

internal fun correctionChanged(visit: Boolean, primary: String, note: String, base: Map<String, String>): Boolean =
    primaryError(visit, primary, base) == null &&
        (primaryChanged(visit, primary, base.getValue("primary")) || note.trim() != base["note"].orEmpty().trim())

internal class CorrectionPanel(val dirty: Boolean, val busy: Boolean, val content: @Composable () -> Unit)

@Composable internal fun rememberCorrectionPanel(app: ShadowApp, owner: ProductSession?, form: RecoveredForm?,
    loading: Boolean, refresh: () -> Unit, close: () -> Unit): CorrectionPanel {
    // The activity is bound to one record and login generation. A reload can temporarily hide the form.
    var original by rememberSaveable { mutableStateOf<HashMap<String, String>?>(null) }
    val editing = original != null
    val editingRevision = original?.get("revision")
    val originalUnit = original?.get("secondary")
    val originalMetric = original?.get("metric")
    var collapsed by rememberSaveable { mutableStateOf(false) }
    var voiding by rememberSaveable { mutableStateOf(false) }
    var primary by rememberSaveable { mutableStateOf("") }
    var date by rememberSaveable { mutableStateOf("") }
    var option by rememberSaveable { mutableStateOf("") }
    var note by rememberSaveable { mutableStateOf("") }
    var reason by rememberSaveable { mutableStateOf("") }
    var id by rememberSaveable { mutableStateOf(journalCommandId(UUID.randomUUID().toString())) }
    var refreshed by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val store = remember(app) { AndroidLifeJournalStore(app) }
    var receipt by remember(id) { mutableStateOf<JournalSubmission?>(null) }
    var checked by remember(id) { mutableStateOf(!editing) }
    val currentRefresh by rememberUpdatedState(refresh)
    val currentClose by rememberUpdatedState(close)
    val visit = originalMetric == null
    val primaryEdited = editing && primaryChanged(visit, primary, original?.get("primary").orEmpty())
    val noteEdited = editing && note.trim() != original?.get("note").orEmpty().trim()
    val dateEdited = editing && original?.get("canChangeDate") == "true" && date != original?.get("date")
    val labelEdited = editing && originalMetric == "custom" && option.trim() != original?.get("option")
    val dirty = editing && receipt == null && (dateEdited || labelEdited || primaryEdited || noteEdited || reason.isNotBlank())
    if (owner == null) return CorrectionPanel(false, false) {}
    if (editing) LaunchedEffect(owner, id) {
        try {
            store.submission(owner, id).collect {
                checked = true
                receipt = it
                if (it != null) busy = false
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { checked = false; error = "暂时无法核对提交结果，请重新打开记录。" }
    }
    fun discard() {
        original = null
        primary = ""
        note = ""
        voiding = false
        collapsed = false
        reason = ""
        error = null
        refreshed = false
        id = journalCommandId(UUID.randomUUID().toString())
    }
    if (form == null) {
        val result = receipt
        LaunchedEffect(result?.status, voiding) {
            if (voiding && result?.status == JournalStatus.COMMITTED) currentClose()
        }
        return CorrectionPanel(dirty, busy) {
            if (editing && (dirty || busy || result != null)) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("原记录已无法编辑，不能继续提交修改。")
                if (result != null) {
                    Text("提交记录 · " + result.message)
                } else if (busy) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else {
                    Text("未提交的内容可长按复制。", style = MaterialTheme.typography.bodySmall)
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        Column {
                            if (primaryEdited && primary.isNotBlank()) Text(primary)
                            if (noteEdited && note.isNotBlank()) Text(note)
                            if (reason.isNotBlank()) Text(reason)
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (dirty && !busy) TextButton(onClick = ::discard) { Text("放弃修改") }
            }
        }
    }
    val base = form.defaults
    val revision = base.getValue("revision")
    val title = if (form.source?.kind == "visit") "到访" else "手动测量"
    val measureChanged = originalUnit != base["secondary"] || originalMetric != base["metric"]
    fun bind(keepChanges: Boolean) {
        original = HashMap(base)
        if (!keepChanges || !dateEdited || base["canChangeDate"] != "true") date = base["date"].orEmpty()
        if (!keepChanges || !labelEdited || measureChanged) option = base["option"].orEmpty()
        if (!keepChanges || !primaryEdited) primary = base.getValue("primary")
        else if (measureChanged) primary = ""
        if (!keepChanges || !noteEdited) note = base["note"].orEmpty()
        collapsed = false
        error = null
    }
    fun reset(keepChanges: Boolean) {
        if (!keepChanges) return discard()
        bind(true)
        refreshed = false
        id = journalCommandId(UUID.randomUUID().toString())
    }
    LaunchedEffect(receipt?.status, loading, revision, checked) {
        if (loading || !checked) return@LaunchedEffect
        if (receipt?.status == JournalStatus.COMMITTED) {
            when {
                voiding -> currentClose()
                revision != editingRevision -> reset(false)
                !refreshed -> { refreshed = true; currentRefresh() }
            }
        }
    }
    fun submit(action: suspend () -> Unit) {
        if (busy || loading || !checked) return
        busy = true
        error = null
        scope.launch {
            try { action() }
            catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) {
                busy = false
                error = (failure as? IllegalArgumentException)?.message ?: "未能提交，请重新核对记录。"
            }
        }
    }
    return CorrectionPanel(dirty, busy) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            val result = receipt
            val changed = editing && revision != editingRevision
            if (checked && editing && (result?.conflict == true ||
                    changed && (result == null || result.canCorrect))) {
                Text(if (changed) "原记录已更新，已保留你的输入。" else "记录版本冲突，请核对后继续。")
                Text("当前记录 · " + listOfNotNull(base["primary"], base["secondary"],
                    base["note"]?.takeIf(String::isNotBlank)).joinToString(" "))
                if (!voiding) {
                    Text("你的修改 · " + listOfNotNull(primary, originalUnit, note).filter(String::isNotBlank).joinToString(" "))
                    if (measureChanged && primaryEdited) Text("指标或单位已变更，继续编辑后请重新输入测量值。")
                }
                TextButton(onClick = refresh, enabled = !loading) { Text("读取最新版本") }
                Row {
                    Button(onClick = { reset(true) }, enabled = !loading && !busy && (!voiding || base["canVoid"] == "true")) {
                        Text("继续编辑")
                    }
                    TextButton(onClick = { reset(false) }, enabled = !loading && !busy) { Text("放弃修改") }
                }
            } else if (result != null) {
                Text(result.message)
                when {
                    result.canCorrect -> TextButton(onClick = { reset(true) }) { Text("修改后重新提交") }
                    result.status != JournalStatus.COMMITTED -> TextButton(onClick = {
                        submit { store.retry(owner, id); busy = false }
                    }, enabled = !busy && !loading) { Text("按原记录重试") }
                }
            } else if (!editing) {
                OutlinedButton(onClick = { voiding = false; bind(false) }, enabled = checked && !loading) { Text(form.title) }
                if (base["canVoid"] == "true") TextButton(onClick = {
                    voiding = true
                    reason = ""
                    bind(false)
                }, enabled = checked && !loading, colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error)) { Text("作废$title") }
            } else if (collapsed) {
                Row {
                    OutlinedButton(onClick = { collapsed = false }) { Text("展开更正") }
                    TextButton(onClick = { reset(false) }, enabled = checked && !busy) { Text("放弃修改") }
                }
            } else {
                val enabled = checked && !busy && !loading && !changed
                val validChange = if (voiding) base["canVoid"] == "true" else
                    (base["metric"] != "custom" || option.isNotBlank()) &&
                        (correctionChanged(visit, primary, note, base) ||
                            (dateEdited || labelEdited) && primaryError(visit, primary, base) == null)
                if (voiding) {
                    Text("作废后这条${title}记录将不再计入列表和统计，历史版本会保留。")
                } else {
                    if (visit) Text("保留原到访时间和坐标。", style = MaterialTheme.typography.bodySmall)
                    val invalid = primaryError(visit, primary, base)
                    OutlinedTextField(primary, {
                        if (visit && it.length <= 200) primary = it
                        if (!visit && it.length <= 32) primary = normalizeLifeAmountInput(it)
                    }, modifier = Modifier.fillMaxWidth(), label = { Text(if (visit) "地点名称" else "测量值（" + base["secondary"] + "）") }, enabled = enabled,
                        isError = invalid != null,
                        supportingText = invalid?.let { message -> { Text(message) } },
                        keyboardOptions = KeyboardOptions(keyboardType = if (visit) KeyboardType.Text else KeyboardType.Decimal), singleLine = true)
                    if (!visit && base["canChangeDate"] == "true") {
                        JournalDateSelector(LocalDate.parse(date), { if (enabled) date = it.toString() }, step = false)
                    }
                    if (base["metric"] == "custom") {
                        OutlinedTextField(option, { if (it.length <= 100) option = it }, modifier = Modifier.fillMaxWidth(),
                            label = { Text("自定义标签") }, enabled = enabled, singleLine = true)
                    }
                    OutlinedTextField(note, { if (it.length <= 2000) note = it }, modifier = Modifier.fillMaxWidth(), label = { Text("备注") }, enabled = enabled)
                }
                OutlinedTextField(reason, { if (it.length <= 500) reason = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text(if (voiding) "作废原因（必填）" else "更正原因（必填）") }, enabled = enabled)
                if (reason.isBlank()) com.shadow.app.ShadowChipRow {
                    val suggestions = if (voiding) listOf("重复记录", "误录") else listOf("录入有误", "补充备注")
                    suggestions.forEach { label ->
                        com.shadow.app.ShadowFilterChip(false, { reason = label }, { Text(label) }, enabled = enabled)
                    }
                }
                Row {
                    Button(onClick = {
                        submit {
                            val command = if (voiding) form.voidCommand(reason)
                                else form.command(base + mapOf("date" to date, "option" to option, "primary" to primary, "note" to note, "reason" to reason))
                            store.enqueue(owner, id, command)
                        }
                    }, enabled = enabled && reason.isNotBlank() && validChange,
                        colors = if (voiding) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError) else ButtonDefaults.buttonColors()) {
                        Text(if (voiding) "确认作废" else "保存更正")
                    }
                    TextButton(onClick = {
                        if (!voiding && dirty) collapsed = true else reset(false)
                    }, enabled = enabled) { Text(if (voiding) "取消" else "收起") }
                }
            }
        }
    }
}
