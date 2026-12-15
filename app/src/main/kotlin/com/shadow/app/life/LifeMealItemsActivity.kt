package com.shadow.app.life

import androidx.compose.ui.text.input.ImeAction
import com.shadow.app.attachmentSize
import com.shadow.app.fileTypeTitle
import com.shadow.app.ShadowCheckRow

import com.shadow.app.ShadowTopAppBar

import com.shadow.app.Mark
import com.shadow.app.ShadowTextField
import com.shadow.app.ShadowFilterChip
import com.shadow.app.ShadowSearchBar

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDate

class LifeMealItemsActivity : ComponentActivity() {
    companion object {
        internal fun intent(context: Context, account: String, subject: String, generation: Long, day: LocalDate, mealId: String? = null) =
            Intent(context, LifeMealItemsActivity::class.java).putExtra("owner", account).putExtra("subject", subject)
                .putExtra("generation", generation).putExtra("day", day.toString()).putExtra("mealId", mealId)
    }
    private val model by viewModels<MealItemsModel>()
    override fun onResume() { super.onResume(); model.resume() }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        setContent { BotTheme {
            WatchLifeBrowseOwner(application as com.shadow.life.ShadowApp) { model.resume() }
            val openChild = rememberLifeChildLauncher(this@LifeMealItemsActivity)
            val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture(),model::cameraResult)
            val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia(),model::galleryResult)
            val receipt = model.receipt
            LaunchedEffect(receipt) {
                if (receipt != null && receipt.status != JournalStatus.FAILED) setResult(Activity.RESULT_OK)
            }
            val back = com.shadow.app.rememberDraftBack(model.visible && model.draftChanged && receipt == null, model.busy) {
                if (model.visible && model.mealId != null && model.mode != null) model.returnToMeal() else finish()
            }
            BackHandler(onBack = back)
            Scaffold(topBar = { ShadowTopAppBar(title = { Text(when (model.mode) {
                MealAction.Create -> if (model.draft.optBoolean("repeated")) "再吃一次" else "逐项记一餐"; MealAction.AddFood -> "添加菜品"; MealAction.EditFood -> "更正菜品"; MealAction.RemoveFood -> "移除菜品"
                MealAction.Payment -> "补记实际付款"; MealAction.LinkPayment -> "关联已有支出"; MealAction.Photo -> "添加餐照"
                null -> "菜品与付款"
            }) }, navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") } }) }) { padding ->
                Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                    when {
                        !model.ready || !model.visible -> model.message?.let { JournalError(it, model::resume) }
                            ?: LinearProgressIndicator(Modifier.fillMaxWidth())
                        receipt != null -> Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(receipt.message, style = MaterialTheme.typography.titleMedium)
                            if (receipt.conflict || receipt.canCorrect) OutlinedButton(onClick = model::revise) {
                                Text(if (model.mealId == null) "修改后重新提交" else "重新读取这餐")
                            } else if (receipt.status != JournalStatus.COMMITTED) TextButton(onClick = model::retry, enabled = !model.busy) { Text("按原记录重试") }
                            model.message?.let { Text(it) }
                            if (model.createdMealId != null) OutlinedButton(onClick = {
                                model.createdMealIntent(this@LifeMealItemsActivity)?.let(openChild)
                            }) { Text("打开这餐") }
                            Button(onClick = back) { Text(if (model.mealId == null) "完成" else "返回这餐") }
                        }
                        model.mode == MealAction.Create && model.draft.optBoolean("repeated") -> RepeatMealEditor(model)
                        model.mode != null -> key(model.mode) { MealItemsEditor(model,
                            takePhoto={runCatching { camera.launch(model.cameraUri()) }.onFailure{model.cameraUnavailable()}},
                            pickPhoto={gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))}) }
                        else -> model.details?.let { MealItemsList(it, model::begin, model::preview,
                            saveTemplate = { model.templateIntent(this@LifeMealItemsActivity)?.let(openChild) },
                            openPayment = { payment -> model.paymentIntent(this@LifeMealItemsActivity, payment)?.let(openChild) })
                        }
                    }
                }
            }
        } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun MealItemsList(data: MealDetails, begin: (MealAction, MealItemData?) -> Unit,
    preview: suspend (String, Int) -> android.graphics.Bitmap, saveTemplate: () -> Unit, openPayment: (MealPayment) -> Unit) {
    val foods = remember(data.items) { data.items.map { JSONObject(it.input).mealFoodForDisplay() } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Text("${data.meal.date} · ${mealLabels[data.meal.type] ?: data.meal.type}", style = MaterialTheme.typography.titleLarge)
            data.meal.recordedTime()?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
            mealEnergy(foods)?.let { (value,coverage) ->
                ValuePanel("本餐已记录摄入",value, Mark.Meal) { Text(coverage,style = MaterialTheme.typography.bodySmall) }
            }
            data.meal.note?.let { Text(it) }
        }
        item { FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { begin(MealAction.AddFood, null) }) { Text("添加菜品") }
            if (foods.isNotEmpty()) TextButton(onClick = saveTemplate) { Text("存为餐食模板") }
        } }
        items(data.items.size,key = { data.items[it].id }) { index ->
            val item = data.items[index]
            MealFoodRow(foods[index]) {
                FlowRow {
                    TextButton(onClick = { begin(MealAction.EditFood, item) }) { Text("更正这道菜") }
                    TextButton(onClick = { begin(MealAction.RemoveFood, item) }) { Text("移除此项") }
                }
            }
        }
        item { Text("付款记录", style = MaterialTheme.typography.titleLarge) }
        if (data.payments.isEmpty()) item { Text("暂无可见的付款记录。") }
        for ((currency, payments) in data.payments.groupBy { it.currency }) {
            if (currency != null) item { Text("$currency · ${payments.size} 笔",style = MaterialTheme.typography.labelLarge) }
            items(payments,key = { it.recordId }) { payment ->
                if (payment.currency != null) ValueEntry("付款",payment.label,payment.description) { openPayment(payment) }
                else ReviewRow(payment.label.ifBlank { "关联收支" }, "", { openPayment(payment) })
            }
        }
        item { FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { begin(MealAction.LinkPayment, null) }) { Text("关联已有支出") }
            OutlinedButton(onClick = { begin(MealAction.Payment, null) }) { Text("补记实际付款") }
        } }
        item { Text("餐照与凭据", style = MaterialTheme.typography.titleLarge) }
        if (data.sources.any { it.imageId != null }) item { MealPhotoGallery(data.sources, showHeading = false, preview = preview) }
        items(data.sources.filter { it.imageId == null }) { source -> Text(source.label) }
        item { OutlinedButton(onClick = { begin(MealAction.Photo, null) }) { Text("添加餐照") } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun MealItemsEditor(model: MealItemsModel,takePhoto: ()->Unit,pickPhoto: ()->Unit) {
    var picker by rememberSaveable { mutableStateOf<String?>(null) }
    val mode = model.mode ?: return
    // Older saved drafts can exceed the current input limit. Keep every row editable for recovery.
    val rowCount = model.draft.optJSONArray("foods")?.length() ?: 0
    var savedKeys by rememberSaveable(mode) { mutableStateOf((0 until 100).toList()) }
    val foodKeys = if (rowCount > savedKeys.size) savedKeys + (savedKeys.size until rowCount) else savedKeys
    var toggledFoods by rememberSaveable(mode) { mutableStateOf(emptyList<Int>()) }
    val draft = model.draft
    val editable = !model.busy
    val needsPayment = mode == MealAction.Payment || mode == MealAction.Create && draft.optString("paymentMode") == "new"
    val needsLedger = mode == MealAction.LinkPayment || mode == MealAction.Create && draft.optString("paymentMode") == "existing"
    val missingLedger = needsLedger && draft.mealText("recordId") == null
    val currency = draft.optString("paymentCurrency", "CNY")
    var currencyDialog by rememberSaveable(mode, needsPayment) { mutableStateOf(false) }
    var checkCurrency by remember { mutableIntStateOf(0) }
    val support by produceState(MealCurrencySupport.Checking, mode, needsPayment, checkCurrency) {
        value = MealCurrencySupport.Checking
        if (needsPayment) value = model.paymentSupport(mode)
    }
    if (needsPayment && currencyDialog && support.available) {
        LifeCurrencyDialog(currency, { currencyDialog = false }) {
            model.change("paymentCurrency", it)
            currencyDialog = false
        }
    }
    val checkingCurrency = needsPayment && currency != "CNY" && support == MealCurrencySupport.Checking
    val paymentError = if (needsPayment && !checkingCurrency) {
        val amount = draft.optString("amount")
        when {
            currency != "CNY" && !support.available -> when (support) {
                MealCurrencySupport.Unsupported -> "当前服务不支持原币实付。"
                else -> "暂时无法核实原币支持，请重新检查。"
            }
            amount.isBlank() -> "请填写实付金额。"
            else -> lifeAmountError(amount, currency)
        }
    } else null
    val openPicker = picker
    if (openPicker != null) {
        BackHandler { picker = null }
        if(openPicker=="foods") MealFoodPicker(model){picker=null}
        else MealSourcePicker(model, openPicker == "photo") { picker = null }
        return
    }
    val list = rememberLazyListState()
    val requester = remember { FocusRequester() }
    val invalid = model.invalidFood
    LaunchedEffect(invalid) {
        val row = invalid?.row ?: return@LaunchedEffect
        if (invalid.field != "name") {
            val key = foodKeys[row]
            toggledFoods = if (mode == MealAction.Create) (toggledFoods - key) + key else toggledFoods - key
        }
        // The meal header precedes the editable rows in Create mode.
        val offset = when (mode) {
            MealAction.Create -> 1
            MealAction.EditFood -> 1
            MealAction.AddFood -> if (draft.getJSONArray("foods").getJSONObject(0).optString("name").isBlank()) 1 else 0
            else -> 0
        }
        list.scrollToItem(row + offset)
        withFrameNanos { }
        requester.requestFocus()
    }
    @Composable fun PaymentFields() {
        if (needsPayment) {
            if (checkingCurrency) {
                Text("正在检查原币支持…", style = MaterialTheme.typography.bodySmall)
            } else if (support.available) {
                TextButton(onClick = { currencyDialog = true }, enabled = editable) { Text("实付币种 · $currency") }
                if (support == MealCurrencySupport.Cached) {
                    Text("暂时无法联网核实，沿用本次已确认的原币设置。", style = MaterialTheme.typography.bodySmall)
                }
            } else if (support == MealCurrencySupport.Unavailable || currency != "CNY") {
                FlowRow {
                    TextButton(onClick = { checkCurrency++ }, enabled = editable) { Text("重新检查原币支持") }
                    if (currency != "CNY") TextButton(onClick = {
                        model.change("paymentCurrency", "CNY")
                        model.change("amount", "")
                    }, enabled = editable) { Text("改用人民币并重填") }
                }
            }
            MealField(if (currency == "CNY") "实付金额（元）" else "实付金额（$currency）", draft, "amount", editable, number = true, error = paymentError?.takeIf { draft.optString("amount").isNotBlank() || currency != "CNY" && !support.available }) {
                model.change("amount", normalizeLifeAmountInput(it))
            }
            Text("付款日期")
            JournalDateSelector(LocalDate.parse(draft.getString("paymentDate")), { model.change("paymentDate", it.toString()) }, step = false)
            Text("付款方式")
            var methods by remember { mutableStateOf(false) }
            Box {
                OutlinedButton(onClick = { methods = true }, enabled = editable) { Text(mealPaymentMethods[draft.optString("method")] ?: "未填写") }
                DropdownMenu(expanded = methods, onDismissRequest = { methods = false }) {
                    mealPaymentMethods.forEach { (code, label) -> DropdownMenuItem(text = { Text(label) }, onClick = { model.change("method", code); methods = false }) }
                }
            }
        }
        if (needsLedger) {
            draft.mealText("recordLabel")?.let { Text(it) }
            OutlinedButton(onClick = { picker = "ledger" }, enabled = editable) { Text("从账本选择实付记录") }
            if (missingLedger) Text("请选择要关联的支出。")
        }
    }
    @Composable fun PhotoActions() {
        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick=takePhoto,enabled=editable){ Text("拍摄餐照") }
            OutlinedButton(onClick=pickPhoto,enabled=editable){ Text("从系统相册选择") }
        }
        OutlinedButton(onClick = { picker = "photo" }, enabled = editable) { Text("从资料选择餐照") }
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        LazyColumn(Modifier.weight(1f), state = list, contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (mode == MealAction.Create) {
                item {
                    JournalDateSelector(LocalDate.parse(draft.getString("date")), { next ->
                        val previous = draft.getString("date")
                        if (draft.getString("paymentDate") == previous) model.change("paymentDate", next.toString())
                        if (draft.getString("photoDate") == previous) model.change("photoDate", next.toString())
                        model.change("date", next.toString())
                    }, step = false)
                    MealChoiceRow(mealLabels, draft.getString("type"), editable) { model.change("type", it) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { picker = "foods" }, enabled = editable) { Text("常吃菜品或门店") }
                        OutlinedButton(onClick = takePhoto, enabled = editable) { Text("拍摄餐照") }
                        var more by remember { mutableStateOf(false) }
                        Box {
                            TextButton(onClick = { more = true }, enabled = editable) { Text("选照片") }
                            DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                                DropdownMenuItem(text = { Text("从系统相册选择") }, onClick = { more = false; pickPhoto() })
                                DropdownMenuItem(text = { Text("从资料选择餐照") }, onClick = { more = false; picker = "photo" })
                            }
                        }
                    }
                }
            }
            if (mode == MealAction.RemoveFood) item {
                val food = JSONObject(draft.getString("originalFood"))
                Text(food.getString("name"), style = MaterialTheme.typography.titleLarge)
                Text("从这餐的摄入明细中移除这道菜？")
                if (model.details?.items?.size == 1) Text("移除最后一道菜时，这餐需要保留图片来源。")
            }
            if (mode == MealAction.Create || mode == MealAction.AddFood || mode == MealAction.EditFood) {
                if (mode == MealAction.EditFood) item {
                    ShadowCheckRow("只更正实际食用比例", draft.optBoolean("fractionOnly"), { model.change("fractionOnly", it) }, enabled = editable)
                }
                if (mode == MealAction.AddFood && draft.getJSONArray("foods").getJSONObject(0).optString("name").isBlank())
                    item { OutlinedButton(onClick = { picker="foods" },enabled=editable) { Text("从常吃菜品或门店选择") } }
                val foods = draft.getJSONArray("foods")
                items(foods.length(), key = { foodKeys[it] }) { index ->
                    val row = foods.getJSONObject(index)
                    val error = invalid?.takeIf { it.row == index }
                    fun focus(field: String) = if (error?.field == field) Modifier.focusRequester(requester) else Modifier
                    fun errorText(field: String) = error?.takeIf { it.field == field }?.message
                    val foodKey = foodKeys[index]
                    val expanded = (mode != MealAction.Create) != (foodKey in toggledFoods)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (draft.optBoolean("fractionOnly")) {
                            MealPercentField(row, editable) { model.changeFood(index, "consumed_percent", it) }
                        } else {
                            if (row.has("food_ref_id") || row.optString("provenance") == "reference_snapshot") {
                                ShadowCheckRow("仅改显示名，保留原菜品和营养", row.optBoolean("_renameOnly"),
                                    { model.changeFood(index, "_renameOnly", it) }, enabled = editable)
                                if (!row.optBoolean("_renameOnly")) Text("修改名称会清除原菜品自动带入的数据。", style = MaterialTheme.typography.bodySmall)
                            }
                            if (!expanded) {
                                val summary = listOfNotNull(row.mealText("quantity")?.plus(row.mealText("unit").orEmpty()),
                                    row.mealText("amount_g")?.plus(" 克"), row.mealText("energy_kcal")?.plus(" 千卡"))
                                if (summary.isNotEmpty()) Text(summary.joinToString(" · "))
                            }
                            MealField("菜品名称", row, "name", editable, next = true, modifier = focus("name"), error = errorText("name")) { model.changeFood(index, "name", it) }
                            TextButton(onClick = {
                                toggledFoods = if (foodKey in toggledFoods) toggledFoods - foodKey else toggledFoods + foodKey
                            }) { Text(if (expanded) "收起份量和营养" else "填写份量、营养和食用比例") }
                            if (expanded) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Box(Modifier.weight(1f)) { MealField("份量", row, "quantity", editable, number = true, next = true, modifier = focus("quantity"), error = errorText("quantity")) { model.changeFood(index, "quantity", it) } }
                                    Box(Modifier.weight(1f)) { MealField("单位", row, "unit", editable, modifier = focus("unit"), error = errorText("unit")) { model.changeFood(index, "unit", it) } }
                                }
                                nutrientFields.forEach { (key, label) ->
                                    if (key == "consumed_fraction") MealPercentField(row, editable, focus(key), errorText(key)) { model.changeFood(index, "consumed_percent", it) }
                                    else MealField(label, row, key, editable, number = true, next = true, modifier = focus(key), error = errorText(key)) { model.changeFood(index, key, it) }
                                }
                                ShadowCheckRow("使用估算数据", row.optBoolean("estimate"),
                                    { model.changeFood(index, "estimate", it) }, enabled = editable)
                                MealField("营养或估算依据", row, "evidence_note", editable, modifier = focus("evidence_note"), error = errorText("evidence_note")) { model.changeFood(index, "evidence_note", it) }
                            }
                            if (mode == MealAction.Create && foods.length() > 1) TextButton(onClick = {
                                model.removeDraftFood(index)
                                savedKeys = foodKeys.toMutableList().apply { add(removeAt(index)) }
                                toggledFoods = toggledFoods - foodKey
                            }, enabled = editable) { Text("移除此行") }
                        }
                        HorizontalDivider()
                    }
                }
                if (mode == MealAction.Create) item { OutlinedButton(onClick = model::addFood, enabled = editable) { Text("再加一道菜") } }
            }
            if (mode == MealAction.Create) item {
                Text("本餐付款", style = MaterialTheme.typography.titleMedium)
                MealChoiceRow(mapOf("none" to "不记录", "existing" to "关联已有支出", "new" to "新增实付"),
                    draft.optString("paymentMode", "none"), editable) { model.change("paymentMode", it) }
                PaymentFields()
            }
            if (mode == MealAction.Create) item {
                MealField("餐食备注", draft, "note", editable) { model.change("note", it) }
            }
            if (mode == MealAction.Payment || mode == MealAction.LinkPayment) item { PaymentFields() }
            if (mode == MealAction.Photo || mode == MealAction.Create) item {
                draft.mealText("assetLabel")?.let { label ->
                    Text("餐照 · $label")
                    Text("照片日期")
                    JournalDateSelector(LocalDate.parse(draft.getString("photoDate")), { model.change("photoDate", it.toString()) }, step = false)
                    TextButton(onClick = model::clearImage, enabled = editable) { Text("移除所选照片") }
                }
            }
            if (mode == MealAction.Photo) item {
                PhotoActions()
            }
        }
        model.message?.takeIf { invalid == null }?.let { message ->
            Text(message, Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.error)
        }
        Button(onClick = model::submit, enabled = editable && !missingLedger && !checkingCurrency && paymentError == null, modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text(if (!editable) "正在保存…" else when (mode) {
                MealAction.Create -> "保存这餐"; MealAction.Payment -> "保存实付"; MealAction.LinkPayment -> "关联所选支出"
                MealAction.Photo -> "关联所选餐照"; MealAction.RemoveFood -> "确认移除"; else -> "保存菜品"
            })
        }
    }
}

@Composable private fun RepeatMealEditor(model: MealItemsModel) {
    val draft = model.draft
    val foods = draft.getJSONArray("foods").mealRows()
    var foodKeys by rememberSaveable { mutableStateOf(foods.indices.toList()) }
    val editable = !model.busy
    val list = rememberLazyListState()
    val error = model.invalidFood
    LaunchedEffect(error) { error?.row?.let { list.scrollToItem(it + 1) } }
    LazyColumn(Modifier.fillMaxSize().imePadding(), state = list, contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            JournalDateSelector(LocalDate.parse(draft.getString("date")), { model.change("date",it.toString()) }, step = false)
            MealChoiceRow(mealLabels,draft.getString("type"),editable) { model.change("type",it) }
            DataCaption("按原份量估算本次摄入。付款、照片、备注和原餐时刻不会带入。")
        }
        items(foods.size, key = { foodKeys[it] }) { index ->
            val food = foods[index]
            val preview = runCatching { mealFoodInput(food).mealFoodForDisplay() }.getOrNull()
            val amount = listOfNotNull(food.mealText("quantity")?.let { it.decimalText() + food.optString("unit") },
                food.mealText("amount_g")?.let { "${it.decimalText()} 克" }).distinct().joinToString(" · ")
            com.shadow.app.ShadowCard(padding = 14.dp) {
                Text(food.getString("name"),style = MaterialTheme.typography.titleMedium)
                if (amount.isNotEmpty()) DataCaption("原份量 $amount")
                MealPercentField(food,editable,error = error?.takeIf { it.row == index }?.detail) {
                    model.changeFood(index,"consumed_percent",it)
                }
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    val energy = preview?.takeIf { mealConsumptionPercent(food).isNotBlank() }?.let { mealEnergy(listOf(it)) }
                    if (energy != null) Text("估算摄入 ${energy.first}", Modifier.weight(1f), color = Mark.Meal.ink)
                    if (foods.size > 1) TextButton(onClick = {
                        model.removeDraftFood(index)
                        foodKeys = foodKeys.toMutableList().apply { removeAt(index) }
                    }, enabled = editable) { Text("移除") }
                }
            }
        }
        item {
            if (error == null) model.message?.let { Text(it,color = MaterialTheme.colorScheme.error) }
            Button(onClick = model::submit, enabled = editable, modifier = Modifier.fillMaxWidth()) { Text("记录本次餐食") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun MealChoiceRow(choices: Map<String,String>, selected: String, editable: Boolean, onSelect: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        choices.forEach { (code, label) -> ShadowFilterChip(selected == code, { onSelect(code) }, label = { Text(label) }, enabled = editable) }
    }
}
@Composable internal fun MealPercentField(row: JSONObject, editable: Boolean, modifier: Modifier = Modifier, error: String? = null, change: (String) -> Unit) {
    val value = mealConsumptionPercent(row)
    ShadowTextField(value, { if (it.length <= 8) change(normalizeLifeAmountInput(it)) }, modifier.fillMaxWidth(), enabled = editable, isError = error != null,
        supportingText = error?.let { { Text(it) } }, label = { Text("实际食用比例（%）") }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
    MealChoiceRow(linkedMapOf("50" to "50%", "75" to "75%", "100" to "100%"), value, editable, change)
}

@Composable internal fun MealField(label: String, row: JSONObject, key: String, editable: Boolean, modifier: Modifier = Modifier,
    number: Boolean = false, next: Boolean = false, error: String? = null, change: (String) -> Unit) {
    ShadowTextField(value = row.optString(key), onValueChange = { change(if (number) normalizeLifeAmountInput(it) else it) }, modifier = modifier.fillMaxWidth(),
        isError = error != null, supportingText = error?.let { { Text(it) } },
        enabled = editable, label = { Text(label) }, singleLine = key !in setOf("note", "evidence_note"),
        keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Decimal else KeyboardType.Text),
        imeAction = if (next) ImeAction.Next else ImeAction.Unspecified)
}

@Composable private fun MealSourcePicker(model: MealItemsModel, photo: Boolean, close: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var revision by remember { mutableIntStateOf(0) }
    var cursor by remember { mutableStateOf<String?>(null) }
    var next by remember { mutableStateOf<String?>(null) }
    var rows by remember { mutableStateOf(emptyList<CollectionRow>()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var originals by remember { mutableStateOf<Pair<CollectionRow,List<LifeOriginal>>?>(null) }
    val used = remember { mutableSetOf<String>() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(revision) {
        loading = true; error = null
        try {
            val page = model.choices(photo, query, cursor)
            check(page.next == null || page.next != cursor && page.next !in used) { "分页未能继续，请重新搜索。" }
            rows = ((if (cursor == null) emptyList() else rows) + page.rows).distinctBy { it.id }
            cursor?.let(used::add)
            next = page.next
        } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { error = "未能读取，请重新搜索。" }
        loading = false
    }
    LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            TextButton(onClick = close) { Text("返回编辑") }
            fun search(value: String) {
                query = value.trim()
                cursor = null
                used.clear()
                rows = emptyList()
                next = null
                originals = null
                revision++
            }
            ShadowSearchBar(text, { text = it }, if (photo) "搜索资料" else "搜索支出", submitEnabled = !loading,
                onSubmit = { search(text) }, onClear = { text = ""; search("") })
        }
        if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
        originals?.let { (row, files) ->
            item { Text(row.title) }
            items(files, key = { "image-" + it.id }) { file -> OutlinedButton(onClick = { model.chooseImage(row, file); close() }) {
                Text("${fileTypeTitle(file.mime)} · ${attachmentSize(file.bytes)}")
            } }
        }
        if (!loading && rows.isEmpty()) item { Text(if (photo) "本页没有可选资料。" else "本页没有支出记录。") }
        items(rows, key = { it.id }) { row ->
            TextButton(enabled = !loading, onClick = {
                loading = true
                scope.launch {
                    try {
                        if (photo) {
                            val candidates = model.images(row)
                            when (candidates.size) {
                                0 -> { originals = null; error = "这条资料没有图片原件。" }
                                1 -> { model.chooseImage(row, candidates.single()); close() }
                                else -> { originals = row to candidates; error = null }
                            }
                        } else { model.selectPayment(row); close() }
                    } catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { error = "当前账号无法读取此记录。" }
                    finally { loading = false }
                }
            }) { Column { Text(row.title); Text(row.subtitle, style = MaterialTheme.typography.bodySmall) } }
        }
        next?.let { token -> item { OutlinedButton(onClick = { cursor = token; revision++ }, enabled = !loading) { Text("加载更多") } } }
    }
}
