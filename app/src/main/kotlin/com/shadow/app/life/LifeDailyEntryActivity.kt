package com.shadow.app.life

import androidx.compose.foundation.text.input.TextFieldLineLimits
import com.shadow.app.rememberBoundTextField
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import com.shadow.app.ShadowTopAppBar

import com.shadow.app.ShadowTextField
import com.shadow.app.ShadowFilterChip

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.app.Mark
import com.shadow.app.ShadowCard
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@Composable internal fun DailyEntryButton(
    form: DailyEntry, owner: ProductSession, parent: String? = null, currency: String? = null,
    zone: String? = null, date: LocalDate? = null, open: ((Intent) -> Unit)? = null,
) {
    val context = LocalContext.current
    TextButton(onClick = {
        val route = LifeDailyEntryActivity.intent(context, owner, form, parent, currency, zone, date)
        if (open == null) context.startActivity(route) else open(route)
    }) { Text(form.label) }
}

class LifeDailyEntryActivity : ComponentActivity() {
    companion object {
        internal fun recipeIntent(context: Context, owner: ProductSession, recipeId: String, revision: Int, title: String, date: LocalDate? = null): Intent {
            require(revision > 0 && title.isNotBlank())
            return intent(context, owner, DailyEntry.RecipeMeal, recipeId, date = date)
                .putExtra("recipeRevision", revision).putExtra("recipeTitle", title)
        }

        internal fun templateIntent(context: Context, owner: ProductSession, template: MealTemplate, date: LocalDate): Intent =
            intent(context, owner, DailyEntry.TemplateMeal, template.id, date = date)
                .putExtra("recipeRevision", template.revision).putExtra("recipeTitle", template.name)
                .putExtra("templatePreview", template.foods.joinToString("、", limit = 12, truncated = "…") { it.optString("name") })
                .putExtra("templateEnergy", mealEnergy(template.foods.map { it.mealFoodForDisplay() })?.first)

        internal fun weightIntent(context: Context, owner: ProductSession, date: LocalDate): Intent =
            intent(context, owner, DailyEntry.Measurement, date = date).putExtra("metric", "weight")

        internal fun intent(context: Context, owner: ProductSession, form: DailyEntry, parent: String? = null,
                            currency: String? = null, zone: String? = null, date: LocalDate? = null, visitPlaceTitle: String? = null): Intent {
            form.checkOrigin(parent, currency)
            require(visitPlaceTitle == null || form == DailyEntry.Visit && visitPlaceTitle.trim().length in 1..200)
            return Intent(context, LifeDailyEntryActivity::class.java)
                .putExtra("owner", owner.accountId).putExtra("subject", owner.subjectId).putExtra("generation", owner.generation)
                .putExtra("form", form.name).putExtra("parent", parent).putExtra("currency", currency)
                .putExtra("zone", zone).putExtra("date", date?.toString()).putExtra("visitPlaceTitle", visitPlaceTitle?.trim())
        }
    }

    private val draft by viewModels<JournalCommandDraft>()
    private var visibility by mutableIntStateOf(0)
    override fun onResume() { super.onResume(); visibility++ }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        val app = application as ShadowApp
        val store = AndroidLifeJournalStore(app)
        val form = DailyEntry.entries.find { it.name == intent.getStringExtra("form") }
        val parent = intent.getStringExtra("parent")
        val currency = intent.getStringExtra("currency")
        if (form == null || runCatching { form.checkOrigin(parent, currency) }.isFailure) { finish(); return }
        val templatePreview = listOfNotNull(intent.getStringExtra("templatePreview"), intent.getStringExtra("templateEnergy"))
        val initialMetric = intent.getStringExtra("metric")?.takeIf { form == DailyEntry.Measurement && it in healthMeasures } ?: "heart_rate"
        setContent { BotTheme {
            val launchChild = rememberLifeChildLauncher(this@LifeDailyEntryActivity)
            var owner by remember { mutableStateOf<ProductSession?>(null) }
            var error by remember { mutableStateOf<String?>(null) }
            val draftState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
            WatchLifeBrowseOwner(app) { owner = null; visibility++ }
            LaunchedEffect(visibility) {
                try {
                    error = null
                    val session = withContext(Dispatchers.IO) { app.sessions.active() }
                    check(session != null && session.accountId == intent.getStringExtra("owner") &&
                        session.subjectId == intent.getStringExtra("subject") && session.generation == intent.getLongExtra("generation", -1)) {
                        "生活账号已切换，请从当前账号重新打开。"
                    }
                    draft.observe(session, store)
                    owner = session
                } catch (cancel: CancellationException) { throw cancel }
                catch (failure: Exception) { owner = null; error = failure.message ?: "无法读取本机账号。" }
            }
            var formDirty by remember(owner) { mutableStateOf(false) }
            var formSaving by remember(owner) { mutableStateOf(false) }
            val back = com.shadow.app.rememberDraftBack(owner != null && formDirty, formSaving, ::finish)
            androidx.activity.compose.BackHandler(onBack = back)
            Scaffold(topBar = { ShadowTopAppBar(title = { Text(form.label) }, navigationIcon = {
                IconButton(onClick = back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") }
            }) }) { padding ->
                Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                    val active = owner
                    when {
                        error != null -> JournalError(requireNotNull(error)) { visibility++ }
                        active == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        else -> draftState.SaveableStateProvider(active.generation) {
                            DailyForm(form, active, parent, currency, intent.getStringExtra("zone"), intent.getStringExtra("date"),
                                intent.getIntExtra("recipeRevision",0), intent.getStringExtra("recipeTitle").orEmpty(), intent.getStringExtra("visitPlaceTitle").orEmpty(),
                                draft, store, templatePreview = templatePreview, initialMetric = initialMetric, onBack = back, editing = { dirty, saving ->
                                    formDirty = dirty
                                    formSaving = saving
                                }, open = { target ->
                                    launchChild(LifeDayDetailActivity.intent(this@LifeDailyEntryActivity, active, target))
                                })
                        }
                    }
                }
            }
        } }
    }
}

@Composable private fun DailyForm(
    form: DailyEntry, owner: ProductSession, parent: String?, currency: String?, originZone: String?, originDate: String?,
    recipeRevision: Int, recipeTitle: String, visitPlaceTitle: String, draft: JournalCommandDraft, store: AndroidLifeJournalStore,
    templatePreview: List<String>, initialMetric: String, onBack: () -> Unit, editing: (Boolean, Boolean) -> Unit, open: (DayRecordTarget) -> Unit,
) {
    var zone by rememberSaveable { mutableStateOf(originZone ?: ZoneId.systemDefault().id) }
    val initialDate = remember(originZone, originDate) { originDate ?: LocalDate.now(originZone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()).toString() }
    var date by rememberSaveable { mutableStateOf(initialDate) }
    var end by rememberSaveable { mutableStateOf(initialDate) }
    var name by rememberSaveable { mutableStateOf(if (form == DailyEntry.Visit) visitPlaceTitle else "") }
    var note by rememberSaveable { mutableStateOf("") }
    var lines by rememberSaveable { mutableStateOf("") }
    var amount by rememberSaveable { mutableStateOf(if (form == DailyEntry.RecipeMeal) "100" else "") }
    var purchaseCurrency by rememberSaveable { mutableStateOf("CNY") }
    var choosingCurrency by rememberSaveable { mutableStateOf(false) }
    var currencyDraft by rememberSaveable { mutableStateOf("CNY") }
    val usesMealSource = form == DailyEntry.RecipeMeal || form == DailyEntry.TemplateMeal
    var error by remember { mutableStateOf<String?>(null) }
    var includePayment by rememberSaveable { mutableStateOf(false) }
    var paymentDate by rememberSaveable { mutableStateOf<String?>(null) }
    var paymentCheck by remember { mutableIntStateOf(0) }
    val life = LocalContext.current.applicationContext as ShadowApp
    var verifiedPayment by rememberSaveable { mutableStateOf<String?>(null) }
    val support by produceState(MealCurrencySupport.Checking, includePayment, owner, paymentCheck, draft.receipt, draft.draftId) {
        value = MealCurrencySupport.Checking
        if (includePayment && form == DailyEntry.TemplateMeal && draft.receipt == null) {
            val scope = mealPaymentScope(owner, form.capability, draft.draftId)
            val supported = readMealCurrencySupport(life, owner, form.capability)
            if (supported == false || supported == null && verifiedPayment != scope) choosingCurrency = false
            if (supported != null) verifiedPayment = scope.takeIf { supported }
            value = when (supported) {
                true -> MealCurrencySupport.Supported
                false -> MealCurrencySupport.Unsupported
                null -> if (verifiedPayment == scope) MealCurrencySupport.Cached else MealCurrencySupport.Unavailable
            }
        }
    }
    val paymentBlocked = includePayment && purchaseCurrency != "CNY" && !support.available
    @Composable fun CurrencyPicker() {
        if (!choosingCurrency) return
        LifeCurrencyOptions(currencyDraft) { currencyDraft = it }
        Row {
            TextButton(onClick = { choosingCurrency = false }) { Text("取消") }
            TextButton(onClick = {
                purchaseCurrency = currencyDraft
                choosingCurrency = false
                error = null
            }, enabled = isLifeCurrency(currencyDraft)) { Text("应用") }
        }
    }
    val initialChoice = rememberSaveable {
        if (usesMealSource) suggestedMeal(java.time.LocalTime.now(runCatching { ZoneId.of(zone.trim()) }.getOrDefault(ZoneId.systemDefault())).hour) else "offline_purchase"
    }
    var choice by rememberSaveable { mutableStateOf(initialChoice) }
    var minutes by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    var metric by rememberSaveable { mutableStateOf(initialMetric) }
    var unit by rememberSaveable { mutableStateOf("") }
    var distance by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val receipt = draft.receipt
    val initialName = if (form == DailyEntry.Visit) visitPlaceTitle else ""
    val initialAmount = if (form == DailyEntry.RecipeMeal) "100" else ""
    val dirty = receipt == null && (zone.trim() != (originZone ?: ZoneId.systemDefault().id) || date != initialDate ||
        end != initialDate || name != initialName || note.isNotEmpty() || lines.isNotEmpty() || includePayment ||
        (form != DailyEntry.TemplateMeal && (amount != initialAmount || paymentDate != null || purchaseCurrency != "CNY")) || choice != initialChoice || minutes.isNotEmpty() || url.isNotEmpty() || metric != initialMetric || unit.isNotEmpty() || distance.isNotEmpty())
    androidx.compose.runtime.SideEffect { editing(dirty, busy) }
    var destination by remember(receipt) { mutableStateOf<DayRecordTarget?>(null) }
    LaunchedEffect(receipt, owner) {
        if (receipt?.status == JournalStatus.COMMITTED) {
            try {
                destination = store.committedTarget(owner, receipt.commandId)
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { error = "暂时无法读取原记录回执，可返回分类列表查看。" }
        }
    }
    val keyboard = LocalSoftwareKeyboardController.current
    val measurementFocus = remember { FocusRequester() }
    var focusNext by rememberSaveable { mutableStateOf(false) }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(focusNext, draft.checking, draft.observationError, receipt) {
        if (focusNext && !draft.checking && !draft.observationError && receipt == null) {
            if (list.layoutInfo.visibleItemsInfo.none { it.key == "measurement-value" }) {
                // Date and metric picker precede the value, plus label and unit for custom measurements.
                list.scrollToItem(if (metric == "custom") 4 else 2)
            }
        }
    }
    LazyColumn(Modifier.fillMaxSize().imePadding(), state = list, contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when {
            draft.checking -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            draft.observationError -> item { JournalError("无法读取本机提交记录。") { draft.observe(owner, store, force = true) } }
            receipt != null -> item {
                Text(receipt.message)
                when {
                    receipt.conflict && form == DailyEntry.RecipeMeal -> TextButton(onClick = onBack) { Text("返回食谱，核对最新版本") }
                    receipt.conflict && form == DailyEntry.TemplateMeal -> TextButton(onClick = onBack) { Text("返回餐食模板，核对最新版本") }
                    receipt.canCorrect || receipt.conflict -> TextButton(onClick = {
                        draft.draftId = journalCommandId(UUID.randomUUID().toString())
                        draft.observe(owner, store)
                        error = null
                    }) { Text("调整后重新登记") }
                    receipt.status != JournalStatus.COMMITTED -> TextButton(enabled = !busy, onClick = {
                        scope.launch {
                            busy = true
                            try { store.retry(owner, receipt.commandId) }
                            catch (cancel: CancellationException) { throw cancel }
                            catch (_: Exception) { error = "暂时无法同步，请重试。" }
                            finally { busy = false }
                        }
                    }) { Text("重新同步") }
                }
                if (form == DailyEntry.Measurement && receipt.status == JournalStatus.COMMITTED) {
                    OutlinedButton(onClick = {
                        focusNext = true
                        amount = ""
                        note = ""
                        error = null
                        draft.draftId = journalCommandId(UUID.randomUUID().toString())
                        draft.observe(owner, store)
                    }) { Text("再记一条") }
                }
                destination?.let { target -> Button(onClick = { open(target) }) { Text("查看已保存记录") } }
                TextButton(onClick = onBack) { Text("返回") }
            }
            else -> {
                if (form != DailyEntry.Trip && runCatching { ZoneId.of(zone.trim()) }.isFailure) item {
                    Text("原时区无效，保存前请核对日期。")
                    TextButton(onClick = { zone = ZoneId.systemDefault().id }) { Text("使用设备时区 ${ZoneId.systemDefault().id}") }
                }
                if (form == DailyEntry.Trip) item { Text("起止日期", style = MaterialTheme.typography.labelLarge) }
                if (form !in setOf(DailyEntry.Library, DailyEntry.Purchase)) item { JournalDateSelector(LocalDate.parse(date), { selected ->
                    if (form == DailyEntry.Trip && LocalDate.parse(end) < selected) end = selected.toString()
                    date = selected.toString()
                }, step = false) }
                if (form == DailyEntry.Trip) item {
                    Text("结束日期")
                    JournalDateSelector(LocalDate.parse(end), { end = it.toString() }, step = false)
                    DailyField("旅程时区", zone, { zone = it }, next = true)
                }
                if (usesMealSource) {
                    item {
                        Text(recipeTitle, style = MaterialTheme.typography.titleLarge)
                        if (form == DailyEntry.TemplateMeal) templatePreview.forEach { DataCaption(it) }
                    }
                    item {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            mealLabels.forEach { (key, label) ->
                                ShadowFilterChip(choice == key, { choice = key }, { Text(label) })
                            }
                        }
                    }
                    if (form == DailyEntry.RecipeMeal) item {
                        DailyField("吃了整份食谱的百分之几（%）", amount, { amount = normalizeLifeAmountInput(it) },
                            keyboard = KeyboardType.Decimal, next = true)
                    }
                }
                if (form == DailyEntry.TemplateMeal) {
                    item {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ShadowFilterChip(!includePayment, { includePayment = false; choosingCurrency = false; error = null }, { Text("不记实付") }, enabled = !busy)
                            ShadowFilterChip(includePayment, { includePayment = true; error = null }, { Text("新增实付") }, enabled = !busy)
                        }
                    }
                    if (includePayment) item {
                        ShadowCard(padding = 14.dp) {
                            when {
                                support.available -> {
                                    TextButton(onClick = {
                                        currencyDraft = purchaseCurrency
                                        choosingCurrency = !choosingCurrency
                                    }, enabled = !busy) { Text("实付币种 · $purchaseCurrency") }
                                    CurrencyPicker()
                                }
                                support == MealCurrencySupport.Checking -> DataCaption("正在检查原币支持…")
                                else -> {
                                    DataCaption(if (support == MealCurrencySupport.Unsupported) "当前服务仅支持人民币实付。"
                                        else "暂时无法核对原币支持，仍可记录人民币实付。")
                                    TextButton(onClick = { paymentCheck++ }) { Text("重新检查原币支持") }
                                    if (paymentBlocked) TextButton(onClick = {
                                        purchaseCurrency = "CNY"
                                        amount = ""
                                        error = null
                                    }) { Text("改用人民币并重填") }
                                }
                            }
                            if (support == MealCurrencySupport.Cached) DataCaption("暂时无法联网核实，沿用本次已确认的原币设置。")
                            DailyField("实付金额（$purchaseCurrency）", amount, {
                                amount = normalizeLifeAmountInput(it)
                                error = null
                            }, keyboard = KeyboardType.Decimal)
                            Text("付款日期")
                            JournalDateSelector(LocalDate.parse(paymentDate ?: date), {
                                paymentDate = it.toString().takeUnless { day -> day == date }
                            }, step = false)
                        }
                    }
                }
                if (!usesMealSource && form !in setOf(DailyEntry.Purchase, DailyEntry.Refund, DailyEntry.Measurement)) item {
                    DailyField(when (form) {
                        DailyEntry.Workout -> "训练名称"
                        DailyEntry.Trip -> "旅程名称"
                        DailyEntry.Library -> "资料标题"
                        else -> "到访地点"
                    }, name, { name = it }, next = true)
                }
                if (form == DailyEntry.Purchase) {
                    item {
                        PurchaseAmount(amount, { amount = normalizeLifeAmountInput(it) }, !busy, purchaseCurrency) {
                            currencyDraft = purchaseCurrency
                            choosingCurrency = !choosingCurrency
                        }
                        CurrencyPicker()
                    }
                    item { PurchaseContext(LocalDate.parse(date), { date = it.toString() }, choice, { choice = it }) }
                    item {
                        ShadowCard(padding = 16.dp) {
                            PurchaseField("商户（选填）", name, { name = it }, next = true)
                            PurchaseField("商品名称，每行一种", lines, { lines = it }, multiline = true)
                            PurchaseField("备注（选填）", note, { note = it }, multiline = true)
                        }
                    }
                }
                if (form == DailyEntry.Refund) item {
                    DailyField("到账退款金额（$currency）", amount, { amount = normalizeLifeAmountInput(it) },
                        keyboard = KeyboardType.Decimal, next = true)
                }
                if (form == DailyEntry.Measurement) {
                    item {
                        var expanded by remember { mutableStateOf(false) }
                        Box {
                            val current = healthMeasures.getValue(metric)
                            OutlinedButton(onClick = { expanded = true }) { Text("指标 · " + current.first) }
                            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                                healthMeasures.forEach { (key, value) ->
                                    DropdownMenuItem(text = { Text(value.first) }, onClick = { metric = key; expanded = false })
                                }
                            }
                        }
                    }
                    if (metric == "custom") {
                        item { DailyField("指标名称", name, { name = it }, next = true) }
                        item { DailyField("单位", unit, { unit = it }, next = true) }
                    }
                    item("measurement-value") {
                        DailyField(if (metric == "custom") "测量值" else "测量值（" + healthMeasures.getValue(metric).second + "）",
                            amount, { amount = normalizeLifeAmountInput(it) }, modifier = Modifier.focusRequester(measurementFocus),
                            keyboard = KeyboardType.Decimal, next = true)
                        LaunchedEffect(focusNext) {
                            if (focusNext) {
                                withFrameNanos { }
                                measurementFocus.requestFocus()
                                keyboard?.show()
                                focusNext = false
                            }
                        }
                    }
                }
                if (form == DailyEntry.Library) item { DailyField("网页链接（选填）", url, { url = it }, keyboard = KeyboardType.Uri, next = true) }
                if (form == DailyEntry.Workout) {
                    item { DailyField("训练时长（分钟，选填）", minutes, { minutes = it }, keyboard = KeyboardType.Number, next = true) }
                    item { DailyField("距离（公里，选填）", distance, { distance = it }, keyboard = KeyboardType.Decimal) }
                } else if (form != DailyEntry.Purchase) item {
                    DailyField(if (form == DailyEntry.Library) "正文" else "备注（选填）", note, { note = it }, multiline = true)
                }
                error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
                item {
                    Button(enabled = !busy && !choosingCurrency && !paymentBlocked, onClick = {
                        keyboard?.hide()
                        if (runCatching { ZoneId.of(zone.trim()) }.isFailure) {
                            error = "时区无效，请选择有效时区。"
                            return@Button
                        }
                        val input = DailyEntryInput(LocalDate.parse(date), zone.trim(), name, note, amount, lines, choice, minutes, distance, LocalDate.parse(end), metric, unit, url, recipeRevision, purchaseCurrency,
                            templatePaymentDate = if (includePayment) LocalDate.parse(paymentDate ?: date) else null)
                        busy = true
                        scope.launch {
                            try { store.enqueue(owner, draft.draftId, input.command(form, parent, currency)); error = null }
                            catch (cancel: CancellationException) { throw cancel }
                            catch (invalid: IllegalArgumentException) { error = invalid.message }
                            catch (_: Exception) { error = "未能保存到本机，请重试。" }
                            finally { busy = false }
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("保存记录") }
                }
            }
        }
        if (receipt != null) error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
    }
}

@Composable private fun PurchaseAmount(value: String, change: (String) -> Unit, enabled: Boolean, currency: String, chooseCurrency: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val focusManager = LocalFocusManager.current
    val digits = MaterialTheme.typography.displayMedium.copy(color = colors.onSurface, fontFeatureSettings = "tnum")
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var focusedOnEntry by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(enabled) {
        if (enabled && !focusedOnEntry) {
            withFrameNanos { }
            focus.requestFocus()
            keyboard?.show()
            focusedOnEntry = true
        }
    }
    ShadowCard(padding = 16.dp) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (currency != "CNY") Text("按原币 $currency 记入支出", color = Mark.Money.ink)
            Text("实付金额（选填）", style = MaterialTheme.typography.labelLarge, color = Mark.Money.ink)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = {
                    focusManager.clearFocus()
                    keyboard?.hide()
                    chooseCurrency()
                }, enabled = enabled, modifier = Modifier.semantics {
                    contentDescription = "切换实付币种"
                }) { Text(currency) }
                BasicTextField(rememberBoundTextField(value, change), Modifier.weight(1f, fill = false).width(IntrinsicSize.Min).widthIn(min = 92.dp).heightIn(min = 48.dp)
                    .focusRequester(focus).semantics { contentDescription = if (currency == "CNY") "实付金额（人民币，选填）" else "实付金额（$currency，选填）" },
                    enabled = enabled, lineLimits = TextFieldLineLimits.SingleLine, textStyle = digits, cursorBrush = SolidColor(colors.primary),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    onKeyboardAction = { focusManager.clearFocus(); keyboard?.hide() },
                    decorator = { field ->
                        Box {
                            if (value.isEmpty()) Text("0.00", style = digits, color = colors.onSurfaceVariant)
                            field()
                        }
                    })
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun PurchaseContext(date: LocalDate, onDate: (LocalDate) -> Unit, scene: String, onScene: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), modifier = Modifier.fillMaxWidth()) {
        JournalDateSelector(date, onDate, step = false, compact = true)
        Box {
            OutlinedButton(onClick = { expanded = true }, contentPadding = PaddingValues(horizontal = 12.dp)) {
                Text("购买场景 · " + purchaseScenes.getValue(scene))
                Icon(Icons.Outlined.KeyboardArrowDown, null, Modifier.size(16.dp))
            }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                purchaseScenes.forEach { (key, label) ->
                    DropdownMenuItem(text = { Text(label) }, onClick = { onScene(key); expanded = false })
                }
            }
        }
    }
}

@Composable private fun PurchaseField(label: String, value: String, change: (String) -> Unit, multiline: Boolean = false, next: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(label, Modifier.clearAndSetSemantics { }, style = MaterialTheme.typography.labelMedium)
        ShadowTextField(value, change, Modifier.fillMaxWidth().semantics { contentDescription = label }, singleLine = !multiline,
            imeAction = if (next) ImeAction.Next else ImeAction.Unspecified)
    }
}

@Composable private fun DailyField(
    label: String,
    value: String,
    change: (String) -> Unit,
    modifier: Modifier = Modifier,
    keyboard: KeyboardType = KeyboardType.Text,
    multiline: Boolean = false,
    next: Boolean = false,
) {
    ShadowTextField(value, change, modifier.fillMaxWidth(), label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = keyboard), singleLine = !multiline,
        imeAction = if (next) ImeAction.Next else ImeAction.Unspecified)
}
