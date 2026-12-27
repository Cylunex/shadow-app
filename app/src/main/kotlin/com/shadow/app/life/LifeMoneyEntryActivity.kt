package com.shadow.app.life

import com.shadow.app.bestEffort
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewmodel.compose.SavedStateHandleSaveableApi
import androidx.lifecycle.viewmodel.compose.saveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.app.SecureStateStore
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@OptIn(SavedStateHandleSaveableApi::class)
internal class MoneyEntryDraft(saved: SavedStateHandle) : JournalCommandDraft(saved) {
    private var initialType by saved.saveable { mutableStateOf("expense") }
    private var initialDate by saved.saveable { mutableStateOf(saved.get<String>("defaultDate") ?: LocalDate.now().toString()) }
    private var initialCurrency by saved.saveable { mutableStateOf("CNY") }
    var type by saved.saveable { mutableStateOf(initialType) }
    var dateText by saved.saveable { mutableStateOf(initialDate) }
    var amount by saved.saveable { mutableStateOf("") }
    var currency by saved.saveable { mutableStateOf(initialCurrency) }
    var counterparty by saved.saveable { mutableStateOf("") }
    private var expenseCategory by saved.saveable { mutableStateOf("") }
    private var incomeCategory by saved.saveable { mutableStateOf("") }
    var category: String
        get() = if (type == "income") incomeCategory else expenseCategory
        set(value) { if (type == "income") incomeCategory = value else expenseCategory = value }
    var note by saved.saveable { mutableStateOf("") }

    val changed get() = type != initialType || dateText != initialDate || currency.trim().uppercase(java.util.Locale.ROOT) != initialCurrency ||
        amount.isNotBlank() || counterparty.isNotBlank() || expenseCategory.isNotBlank() || incomeCategory.isNotBlank() || note.isNotBlank()
    fun restart() {
        draftId = journalCommandId(UUID.randomUUID().toString())
        amount = ""; counterparty = ""; expenseCategory = ""; incomeCategory = ""; note = ""
        initialType = type
        initialDate = dateText
        initialCurrency = currency.trim().uppercase(java.util.Locale.ROOT)
    }
}

class LifeMoneyEntryActivity : ComponentActivity() {
    companion object {
        internal fun intent(context: Context, owner: ProductSession, date: LocalDate? = null): Intent =
            Intent(context, LifeMoneyEntryActivity::class.java).putExtra("owner", owner.accountId)
                .putExtra("subject", owner.subjectId).putExtra("generation", owner.generation).putExtra("defaultDate", date?.toString())
    }

    private val draft by viewModels<MoneyEntryDraft>()
    private var revision by mutableIntStateOf(0)
    override fun onResume() { super.onResume(); revision++ }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        val app = application as ShadowApp
        val store = AndroidLifeJournalStore(app)
        setContent { BotTheme {
            WatchLifeBrowseOwner(app) { revision++ }
            val back = com.shadow.app.rememberDraftBack(draft.changed && draft.receipt == null, leave = ::finish)
            androidx.activity.compose.BackHandler { back() }
            val child = rememberLifeChildLauncher(this@LifeMoneyEntryActivity)
            var owner by remember { mutableStateOf<ProductSession?>(null) }
            var error by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(revision) {
                try {
                    error = null
                    val session = withContext(Dispatchers.IO) { store.active() }
                    check(session != null && session.accountId == intent.getStringExtra("owner") &&
                        session.subjectId == intent.getStringExtra("subject") && session.generation == intent.getLongExtra("generation", -1)) {
                        "生活账号已切换，请从当前账本重新打开。"
                    }
                    draft.observe(session, store)
                    owner = session
                } catch (failure: Exception) {
                    if (failure is CancellationException) throw failure
                    owner = null
                    error = (failure as? IllegalStateException)?.message ?: "无法读取生活账号。"
                }
            }
            val scroll = TopAppBarDefaults.pinnedScrollBehavior()
            Scaffold(Modifier.nestedScroll(scroll.nestedScrollConnection), topBar = { ShadowTopAppBar(title = { Text("记收支") }, navigationIcon = {
                IconButton(onClick = back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") }
            }, scrollBehavior = scroll) }) { padding ->
                Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                    val session = owner
                    when {
                        error != null -> JournalError(requireNotNull(error)) { revision++ }
                        session == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        else -> MoneyEntryEditor(session, store, draft, onDone = ::finish, open = {
                            child(LifeDayDetailActivity.intent(this@LifeMoneyEntryActivity, session, it))
                        })
                    }
                }
            }
        } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun MoneyEntryEditor(owner: ProductSession, store: AndroidLifeJournalStore, draft: MoneyEntryDraft, onDone: () -> Unit, open: (DayRecordTarget) -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var submitted by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    val vault = remember(context) { SecureStateStore(context) }
    val recentKey = remember(owner.accountId, owner.subjectId, owner.apiBase) {
        val identity = JSONArray(listOf(owner.accountId, owner.subjectId, owner.apiBase)).toString()
        "money-recent-" + MessageDigest.getInstance("SHA-256").digest(identity.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
    val categoryKey = "$recentKey-${draft.type}"
    var recentCategories by remember(categoryKey) { mutableStateOf(emptyList<String>()) }
    val counterpartyKey = "$recentKey-counterparty"
    var recentCounterparties by remember(counterpartyKey) { mutableStateOf(emptyList<String>()) }
    fun readRecent(key: String): List<String> = runCatching {
        val stored = JSONArray(vault.readPrivate(key) ?: "[]")
        (0 until stored.length()).mapNotNull { stored.optString(it).takeIf(String::isNotBlank) }.take(5)
    }.getOrDefault(emptyList())

    LaunchedEffect(categoryKey) {
        val (categories, counterparties) = withContext(Dispatchers.IO) {
            readRecent(categoryKey) to readRecent(counterpartyKey)
        }
        recentCategories = categories
        recentCounterparties = counterparties
    }
    var editingCurrency by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    if (editingCurrency) LifeCurrencyDialog(draft.currency, { editingCurrency = false }) { draft.currency = it }
    var focusAmount by androidx.compose.runtime.saveable.rememberSaveable(draft.draftId) {
        mutableStateOf(draft.amount.isBlank())
    }
    LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val status = draft.receipt
        when {
            draft.checking -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            draft.observationError -> item { JournalError("无法读取本机同步状态。") { draft.observe(owner, store, force = true) } }
            status != null -> item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(status.message, style = MaterialTheme.typography.titleMedium)
                    if (status.canCorrect) TextButton(enabled = !busy, onClick = {
                        submitted = false
                        error = null
                        draft.draftId = journalCommandId(UUID.randomUUID().toString())
                        draft.observe(owner, store)
                    }) { Text("修改收支") }
                    if (status.status != JournalStatus.COMMITTED) TextButton(enabled = !busy, onClick = {
                        busy = true
                        scope.launch {
                            try { store.retry(owner, draft.draftId); error = null }
                            catch (cancel: CancellationException) { throw cancel }
                            catch (_: Exception) { error = "暂时无法重新同步，请重试。" }
                            finally { busy = false }
                        }
                    }) { Text("重新同步") }
                    if (status.status == JournalStatus.COMMITTED) FilledTonalButton(enabled = !busy, onClick = {
                        scope.launch {
                            busy = true
                            try { open(requireNotNull(store.committedTarget(owner, status.commandId))) }
                            catch (cancel: CancellationException) { throw cancel }
                            catch (_: Exception) { error = "无法读取这次提交的原记录。" }
                            finally { busy = false }
                        }
                    }) { Text("查看已保存记录") }
                    if (status.status != JournalStatus.FAILED) OutlinedButton(enabled = !busy, onClick = {
                        submitted = false
                        error = null
                        draft.restart()
                        draft.observe(owner, store)
                    }) { Text("再记一笔") }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Button(onClick = onDone) { Text("完成") }
                }
            }
            else -> {
                val enabled = !busy && !submitted
                val amountError = draft.amount.takeIf { it.isNotBlank() }?.let { lifeAmountError(it, draft.currency) }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        for ((code, label) in listOf("expense" to "支出", "income" to "收入")) {
                            ShadowFilterChip(selected = draft.type == code, onClick = { draft.type = code }, enabled = enabled, label = { Text(label) })
                        }
                    }
                }
                item {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text("交易日期 · ${draft.currency}", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                        if (draft.dateText != LocalDate.now().toString()) TextButton(enabled = enabled,
                            onClick = { draft.dateText = LocalDate.now().toString() }) { Text("切回今天") }
                    }
                    JournalDateSelector(LocalDate.parse(draft.dateText), { if (enabled) draft.dateText = it.toString() }, step = false)
                }
                item {
                    ShadowTextField(draft.amount, { draft.amount = normalizeLifeAmountInput(it) }, Modifier.fillMaxWidth().focusRequester(focus), enabled = enabled,
                        singleLine = true, label = { Text("金额") },
                        isError = amountError != null, supportingText = amountError?.let { { Text(it) } },
                        trailingIcon = {
                            TextButton(enabled = enabled, onClick = { editingCurrency = true },
                                modifier = Modifier.semantics { contentDescription = "切换原币币种" }) { Text(draft.currency) }
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next))
                    LaunchedEffect(draft.draftId) {
                        if (focusAmount) {
                            focusAmount = false
                            focus.requestFocus()
                        }
                    }
                }
                item {
                    ShadowTextField(draft.counterparty, { draft.counterparty = it }, Modifier.fillMaxWidth(), enabled = enabled,
                        singleLine = true, label = { Text("交易对方（选填）") }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next))
                    if (recentCounterparties.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (counterparty in recentCounterparties) {
                            ShadowFilterChip(selected = draft.counterparty == counterparty,
                                onClick = { draft.counterparty = counterparty }, enabled = enabled,
                                label = { Text(counterparty, maxLines = 1) })
                        }
                    }
                }
                item {
                    ShadowTextField(draft.category, { draft.category = it }, Modifier.fillMaxWidth(), enabled = enabled,
                        singleLine = true, label = { Text("分类（选填）") }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next))
                    val defaults = if (draft.type == "income") listOf("工资", "奖金", "报销")
                        else listOf("餐饮", "交通", "购物", "居住")
                    val suggestions = (recentCategories + defaults).distinct().take(5)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (category in suggestions) {
                            ShadowFilterChip(selected = draft.category == category, onClick = { draft.category = category },
                                enabled = enabled, label = { Text(category, maxLines = 1) })
                        }
                    }
                }
                item {
                    ShadowTextField(draft.note, { draft.note = it }, Modifier.fillMaxWidth(), enabled = enabled, label = { Text("备注（选填）") })
                }
                item {
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Button(onClick = {
                        keyboard?.hide()
                        busy = true
                        error = null
                        val input = LifeMoneyInput(LocalDate.parse(draft.dateText), draft.type, draft.amount, draft.currency, draft.counterparty, draft.category, draft.note)
                        scope.launch {
                            try {
                                val command = input.command(ZoneId.systemDefault())
                                store.enqueue(owner, draft.draftId, command)
                                submitted = true
                                val category = input.category.trim()
                                val counterparty = input.counterparty.trim()
                                if (category.isNotEmpty()) recentCategories = (listOf(category) + recentCategories).distinct().take(5)
                                if (counterparty.isNotEmpty()) recentCounterparties = (listOf(counterparty) + recentCounterparties).distinct().take(5)
                                val categories = recentCategories
                                val counterparties = recentCounterparties
                                withContext(Dispatchers.IO) {
                                    fun saveRecent(key: String, items: List<String>) {
                                        bestEffort("Save recent transaction suggestions") {
                                            vault.writePrivate(key, JSONArray(items).toString())
                                        }
                                    }
                                    if (category.isNotEmpty()) saveRecent(categoryKey, categories)
                                    if (counterparty.isNotEmpty()) saveRecent(counterpartyKey, counterparties)
                                }
                            } catch (cancel: CancellationException) { throw cancel }
                            catch (invalid: IllegalArgumentException) { error = invalid.message ?: "请核对交易信息。" }
                            catch (_: Exception) { error = "未能保存到本机，请重试。" }
                            finally { busy = false }
                        }
                    }, enabled = enabled && draft.amount.isNotBlank() && amountError == null, modifier = Modifier.fillMaxWidth()) {
                        Text(if (busy || submitted) "正在保存…" else "保存收支")
                    }
                }
            }
        }
    }
}

@Composable internal fun LifeCurrencyDialog(currency: String, dismiss: () -> Unit, applyCurrency: (String) -> Unit) {
    var value by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(currency) }
    val valid = remember(value) { isLifeCurrency(value) }
    AlertDialog(onDismissRequest = { dismiss() }, title = { Text("原币币种") }, text = {
        LifeCurrencyOptions(value) { value = it }
    }, dismissButton = { TextButton(onClick = { dismiss() }) { Text("取消") } },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                applyCurrency(value)
                dismiss()
            }) { Text("应用") }
        })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun LifeCurrencyOptions(value: String, change: (String) -> Unit) {
    val invalid = value.length == 3 && !isLifeCurrency(value)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ShadowTextField(value, { change(it.trim().uppercase(java.util.Locale.ROOT).take(3)) }, Modifier.fillMaxWidth(),
            isError = invalid, supportingText = if (invalid) ({ Text("币种代码无效。") }) else null,
            label = { Text("三位币种代码") }, singleLine = true, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (code in listOf("CNY", "USD", "JPY")) {
                ShadowFilterChip(selected = value == code, onClick = { change(code) }, label = { Text(code) })
            }
        }
    }
}
