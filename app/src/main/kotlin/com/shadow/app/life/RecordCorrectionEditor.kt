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
    val defaults = mapOf("primary" to fact.getString("value"), "secondary" to fact.getString("unit"),
        "option" to fact.mealText("label").orEmpty(), "date" to fact.getString("occurred_on"),
        "note" to fact.mealText("note").orEmpty(), "reason" to "", "revision" to revision.toString(),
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
        values["note"]?.trim()?.takeIf { it.isNotEmpty() }?.let { input.put("note", it) }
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

internal fun correctionChanged(visit: Boolean, primary: String, note: String, base: Map<String, String>): Boolean {
    val text = primary.trim()
    if (text.isEmpty()) return false
    val original = base.getValue("primary").trim()
    val different = if (visit) text != original else {
        val value = normalizeLifeAmountInput(text).toBigDecimalOrNull() ?: return false
        value.compareTo(original.toBigDecimal()) != 0
    }
    return different || note.trim() != base["note"].orEmpty().trim()
}

@Composable internal fun RecordCorrectionEditor(app: ShadowApp, owner: ProductSession, form: RecoveredForm,
    loading: Boolean, refresh: () -> Unit, close: () -> Unit) {
    val base = form.defaults
    val visit = form.source?.kind == "visit"
    val title = if (visit) "到访" else "手动测量"
    val revision = base.getValue("revision")
    key(owner.generation, owner.accountId, owner.subjectId, form.source?.id) {
        var editingRevision by rememberSaveable { mutableStateOf(revision) }
        var originalPrimary by rememberSaveable { mutableStateOf(base.getValue("primary")) }
        var originalNote by rememberSaveable { mutableStateOf(base.getValue("note")) }
        var editing by rememberSaveable { mutableStateOf(false) }
        var voiding by rememberSaveable { mutableStateOf(false) }
        var primary by rememberSaveable { mutableStateOf(base.getValue("primary")) }
        var note by rememberSaveable { mutableStateOf(base.getValue("note")) }
        var reason by rememberSaveable { mutableStateOf("") }
        var id by rememberSaveable { mutableStateOf(journalCommandId(UUID.randomUUID().toString())) }
        var refreshed by rememberSaveable { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        val scope = rememberCoroutineScope()
        val store = remember(app) { AndroidLifeJournalStore(app) }
        var receipt by remember(id) { mutableStateOf<JournalSubmission?>(null) }
        var checked by remember(id) { mutableStateOf(false) }
        val currentRefresh by rememberUpdatedState(refresh)
        val currentClose by rememberUpdatedState(close)
        fun reset(keepChanges: Boolean) {
            if (!keepChanges || primary == originalPrimary) primary = base.getValue("primary")
            if (!keepChanges || note == originalNote) note = base.getValue("note")
            originalPrimary = base.getValue("primary")
            originalNote = base.getValue("note")
            editingRevision = revision
            if (!keepChanges) {
                editing = false
                voiding = false
                reason = ""
            }
            error = null
            refreshed = false
            id = journalCommandId(UUID.randomUUID().toString())
        }
        LaunchedEffect(owner, id) {
            try {
                store.submission(owner, id).collect {
                    checked = true
                    receipt = it
                    if (it != null) busy = false
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { checked = false; error = "暂时无法核对提交结果，请重新打开记录。" }
        }
        LaunchedEffect(receipt?.status, loading, revision, checked) {
            if (loading || !checked) return@LaunchedEffect
            if (receipt?.status == JournalStatus.COMMITTED) {
                when {
                    voiding -> currentClose()
                    revision != editingRevision -> reset(false)
                    !refreshed -> { refreshed = true; currentRefresh() }
                }
            } else if (!editing && revision != editingRevision) reset(false)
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
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            val result = receipt
            val changed = revision != editingRevision
            if (checked && editing && (result?.conflict == true ||
                    changed && (result == null || result.canCorrect))) {
                Text(if (changed) "原记录已更新，已保留你的输入。" else "记录版本冲突，请核对后继续。")
                Text("当前记录 · " + listOfNotNull(base["primary"], base["secondary"],
                    base["note"]?.takeIf(String::isNotBlank)).joinToString(" "))
                if (!voiding) Text("你的修改 · " + listOf(primary, note).filter(String::isNotBlank).joinToString(" "))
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
                OutlinedButton(onClick = { voiding = false; editing = true }, enabled = checked && !loading) { Text(form.title) }
                if (base["canVoid"] == "true") TextButton(onClick = {
                    voiding = true
                    reason = ""
                    editing = true
                }, enabled = checked && !loading, colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error)) { Text("作废$title") }
            } else {
                val enabled = checked && !busy && !loading && !changed
                val validChange = if (voiding) base["canVoid"] == "true" else
                    correctionChanged(visit, primary, note, base)
                if (voiding) {
                    Text("作废后这条${title}记录将不再计入列表和统计，历史版本会保留。")
                } else {
                    if (visit) Text("保留原到访时间和坐标。", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(primary, {
                        if (visit && it.length <= 200) primary = it
                        if (!visit && it.length <= 32) primary = normalizeLifeAmountInput(it)
                    }, modifier = Modifier.fillMaxWidth(), label = { Text(if (visit) "地点名称" else "测量值（" + base["secondary"] + "）") }, enabled = enabled,
                        keyboardOptions = KeyboardOptions(keyboardType = if (visit) KeyboardType.Text else KeyboardType.Decimal), singleLine = true)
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
                                else form.command(base + mapOf("primary" to primary, "note" to note, "reason" to reason))
                            store.enqueue(owner, id, command)
                        }
                    }, enabled = enabled && reason.isNotBlank() && validChange,
                        colors = if (voiding) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError) else ButtonDefaults.buttonColors()) {
                        Text(if (voiding) "确认作废" else "保存更正")
                    }
                    TextButton(onClick = { editing = false; reason = ""; error = null }, enabled = enabled) { Text(if (voiding) "取消" else "收起") }
                }
            }
        }
    }
}
