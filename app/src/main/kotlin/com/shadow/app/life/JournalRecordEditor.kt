package com.shadow.app.life

import com.shadow.app.ShadowTextField
import com.shadow.app.ShadowFilterChip

import androidx.compose.foundation.layout.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun JournalRecordEditor(
    form: JournalForm,
    state: LifeJournalState,
    onDate: (LocalDate) -> Unit,
    onSaveMeal: (String, List<String>, String, String) -> Unit,
    onSaveWeight: (String, String, String) -> Unit,
    onRetry: (String) -> Unit,
    draftChanged: (Boolean) -> Unit,
    onTemplate: (() -> Unit)? = null,
    onAccepted: () -> Unit,
) {
    var draftId by rememberSaveable { mutableStateOf(UUID.randomUUID().toString()) }
    val initialMealType = rememberSaveable { suggestedMeal(LocalTime.now().hour) }
    val initialDate = rememberSaveable { state.date.toString() }
    var mealType by rememberSaveable { mutableStateOf(initialMealType) }
    var foodText by rememberSaveable { mutableStateOf("") }
    var showNote by rememberSaveable { mutableStateOf(false) }
    var note by rememberSaveable { mutableStateOf("") }
    var kg by rememberSaveable { mutableStateOf("") }
    var inputError by remember { mutableStateOf<String?>(null) }
    var attempted by rememberSaveable { mutableStateOf(false) }
    val commandId = remember(draftId) { journalCommandId(draftId) }
    val ownReceipt = state.submissions.find { it.commandId == commandId }
    val editable = !state.saving && (ownReceipt == null || ownReceipt.canCorrect)
    SideEffect {
        draftChanged(ownReceipt == null && (state.date.toString() != initialDate || mealType != initialMealType ||
            foodText.isNotEmpty() || note.isNotEmpty() || kg.isNotEmpty()))
    }
    val complete by rememberUpdatedState(onAccepted)
    LaunchedEffect(ownReceipt?.status) {
        if (ownReceipt?.status == JournalStatus.COMMITTED || ownReceipt?.status == JournalStatus.QUEUED) complete()
    }
    fun edit() {
        attempted = false
        inputError = null
        // A corrected, previously rejected command is a new operation. A retry keeps its identity.
        if (ownReceipt?.canCorrect == true) draftId = UUID.randomUUID().toString()
    }
    val foods = foodText.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
    val hasInput = if (form == JournalForm.Meal) foods.isNotEmpty() else kg.isNotBlank()
    val context = LocalContext.current
    val host = androidx.activity.compose.LocalActivity.current as? androidx.activity.ComponentActivity
    val gateway = host?.intent?.getStringExtra(LifeWorkspaceActivity.GATEWAY_SESSION)?.takeIf { host.callingActivity?.packageName == host.packageName }
    val advanced = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            val data = result.data
            if (gateway != null && data?.getStringExtra(LifeWorkspaceActivity.GATEWAY_SESSION) == gateway) {
                host?.setResult(android.app.Activity.RESULT_OK, data)
                host?.finish()
            } else complete()
        }
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize().imePadding(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("记录日期", style = MaterialTheme.typography.labelLarge)
            JournalDateSelector(state.date, onDate = { if (editable) { edit(); onDate(it) } }, step = false)
        }
        if (form == JournalForm.Meal) {
            if (onTemplate != null) item {
                OutlinedButton(enabled = editable, onClick = onTemplate) { Text("按模板记录") }
            }
            if (state.accountId != null && state.subjectId != null && state.sessionGeneration != null) item {
                OutlinedButton(enabled = editable, onClick = {
                    val invalid = quickMealTransferError(foods)
                    if (invalid != null) {
                        inputError = invalid
                        return@OutlinedButton
                    }
                    val request = LifeMealItemsActivity.intent(context, state.accountId, state.subjectId, state.sessionGeneration, state.date)
                        .putExtra("initialType", mealType).putExtra("initialNote", note.trim()).putStringArrayListExtra("names", ArrayList(foods))
                        .putExtra("command", commandId)
                    if (gateway != null) request.putExtra(LifeWorkspaceActivity.GATEWAY_SESSION, gateway)
                        .putStringArrayListExtra(LifeWorkspaceActivity.CARD_FEATURES, host?.intent?.getStringArrayListExtra(LifeWorkspaceActivity.CARD_FEATURES))
                        .putExtra(LifeWorkspaceActivity.RECORD_CARDS, host?.intent?.getBooleanExtra(LifeWorkspaceActivity.RECORD_CARDS, false) == true)
                    advanced.launch(request)
                }) { Text("逐项记餐 · 份量、营养、照片和付款") }
            }
            item {
                Text("快速记餐 · 餐别", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    mealLabels.forEach { (value, label) ->
                        ShadowFilterChip(selected = mealType == value, onClick = { edit(); mealType = value },
                            enabled = editable, label = { Text(label) })
                    }
                }
            }
            item {
                ShadowTextField(value = foodText, onValueChange = {
                    if (it.length <= 20_200) { edit(); foodText = it }
                    else inputError = "每餐最多填写 100 种食物，每个名称最多 200 字。"
                },
                    modifier = Modifier.fillMaxWidth(), minLines = 2, enabled = editable,
                    label = { Text("食物") }, supportingText = { Text("每行填写一种食物") })
            }
        } else item {
            ShadowTextField(value = kg, onValueChange = {
                if (it.length <= 25) { edit(); kg = normalizeLifeAmountInput(it) } else inputError = "公斤数最多 18 位整数和 6 位小数。"
            },
                modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = editable,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                label = { Text("体重（kg）") })
        }
        if (form == JournalForm.Weight && !showNote && note.isBlank()) item {
            TextButton(onClick = { showNote = true }) { Text("添加备注") }
        } else {
            item {
                ShadowTextField(value = note, onValueChange = {
                    if (it.length <= 2000) { edit(); note = it } else inputError = "备注最多 2000 字。"
                },
                    modifier = Modifier.fillMaxWidth(), minLines = 1, enabled = editable,
                    label = { Text("备注（选填）") })
            }
        }
        if (ownReceipt?.status == JournalStatus.FAILED) item {
            Text(ownReceipt.message, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { onRetry(ownReceipt.commandId) }) { Text("按原记录重试") }
        }
        inputError?.let { error -> item { Text(error, color = MaterialTheme.colorScheme.error) } }
        if (attempted && state.formError != null) item { Text(state.formError, color = MaterialTheme.colorScheme.error) }
        item {
            Button(onClick = {
                attempted = true
                if (form == JournalForm.Meal) onSaveMeal(mealType, foods, note.trim(), draftId)
                else onSaveWeight(kg.trim(), draftId, note.trim())
            }, enabled = hasInput && !state.saving && ownReceipt == null, modifier = Modifier.fillMaxWidth()) {
                Text(if (state.saving) "正在保存…" else "保存记录")
            }
        }
    }
}

internal fun suggestedMeal(hour: Int): String = when (hour) {
    in 5..10 -> "breakfast"
    in 11..14 -> "lunch"
    in 17..21 -> "dinner"
    else -> "snack"
}
