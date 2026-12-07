package com.shadow.app.life

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.shadow.app.*
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID

private const val IMPORT_RULE = "money.set_import_rule"
private val ruleTypes = linkedMapOf("" to "保留来源", "expense" to "支出", "income" to "收入")

internal fun importRuleCommand(merchant: String, fields: JSONObject, base: JSONObject?): JournalCommand {
    val match = merchant.trim()
    require(match.length in 1..200) { "请填写原始商户名称，最多 200 字。" }
    val replacements = JSONObject()
    val type = fields.optString("entry_type")
    require(type in ruleTypes) { "请选择有效的收支类型。" }
    if (type.isNotEmpty()) replacements.put("entry_type", type)
    val method = fields.optString("payment_method")
    require(method in mealPaymentMethods) { "请选择有效的支付方式。" }
    if (method.isNotEmpty()) replacements.put("payment_method", method)
    for ((name, limit) in mapOf("counterparty" to 200, "category" to 80)) {
        val text = fields.optString(name).trim()
        require(text.length <= limit) { "请缩短商户名称或分类。" }
        if (text.isNotEmpty()) replacements.put(name, text)
    }
    require(replacements.length() > 0) { "请至少设置一项替换内容。" }
    val input = JSONObject().put("match_value", match).put("replacements", replacements)
        .put("state", if (fields.optBoolean("enabled", true)) "active" else "disabled")
    if (base != null) {
        check(base.getString("match_value").trim().equals(match, ignoreCase = true)) { "原始商户名称已变化，请重新查询。" }
        input.put("rule_id", importId(base.getString("id"))).put("expected_revision", base.getInt("revision"))
    }
    return JournalCommand(IMPORT_RULE, input)
}

class LifeImportRulesActivity : ComponentActivity() {
    companion object {
        internal fun intent(context: Context, owner: ProductSession, merchant: String = "") =
            Intent(context, LifeImportRulesActivity::class.java).putExtra("owner", owner.accountId)
                .putExtra("subject", owner.subjectId).putExtra("generation", owner.generation).putExtra("merchant", merchant.take(200))
    }

    private val draft by viewModels<JournalCommandDraft>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val app = application as ShadowApp
        setContent { BotTheme {
            val store = remember(app) { AndroidLifeJournalStore(app) }
            var owner by remember { mutableStateOf<ProductSession?>(null) }
            var ownerError by remember { mutableStateOf<String?>(null) }
            var verification by remember { mutableIntStateOf(0) }
            WatchLifeBrowseOwner(app) { owner = null; verification++ }
            LaunchedEffect(verification) {
                owner = try {
                    withContext(Dispatchers.IO) { store.active() }?.takeIf {
                        it.accountId == intent.getStringExtra("owner") && it.subjectId == intent.getStringExtra("subject") &&
                            it.generation == intent.getLongExtra("generation", -1)
                    }
                } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { null }
                ownerError = if (owner == null) "请从当前生活账号重新打开导入规则。" else null
            }
            val session = owner
            if (session == null) Scaffold(topBar = { RuleTopBar(::finish) }) { padding ->
                Column(Modifier.padding(padding).padding(20.dp)) {
                    ownerError?.let { Text(it) } ?: LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            } else key(session.accountId, session.subjectId, session.generation) {
                ImportRules(app, session, store, draft, intent.getStringExtra("merchant").orEmpty(), ::finish)
            }
        } }
    }
}

private data class ImportRulePage(val rules: List<JSONObject>, val next: String?)

private suspend fun readImportRules(app: ShadowApp, owner: ProductSession, merchant: String?, after: String? = null): ImportRulePage {
    val parameters = when {
        merchant != null -> "?match_value=${Uri.encode(merchant)}"
        after != null -> "?after=${Uri.encode(after)}"
        else -> ""
    }
    return readLifeApi(app, owner, "/api/money/import-rules$parameters") { input ->
        val data = input.readLifeJson()
        val rules = data.getJSONArray("rules").mealRows().onEach {
            check((merchant == null || it.getString("match_value").trim().equals(merchant, ignoreCase = true)) &&
                it.getInt("revision") > 0)
            importId(it.getString("id"))
        }
        val next = data.importText("next_after")?.let(::importId)
        check(next == null || next != after && rules.lastOrNull()?.optString("id") == next)
        ImportRulePage(rules, next)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun RuleTopBar(back: () -> Unit) = ShadowTopAppBar(title = { Text("账单导入规则") }, navigationIcon = {
    IconButton(onClick = back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") }
})

@Composable private fun ImportRules(app: ShadowApp, owner: ProductSession, store: AndroidLifeJournalStore, command: JournalCommandDraft,
    initialMerchant: String, exit: () -> Unit) {
    var query by rememberSaveable { mutableStateOf(initialMerchant.trim()) }
    var merchant by rememberSaveable { mutableStateOf(initialMerchant.trim().takeIf(String::isNotBlank)) }
    var form by rememberSaveable { mutableStateOf<String?>(null) }
    var base by rememberSaveable { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var readback by remember { mutableIntStateOf(0) }
    var rules by remember(merchant, revision) { mutableStateOf<List<JSONObject>?>(null) }
    var next by remember(merchant, revision) { mutableStateOf<String?>(null) }
    var listing by remember { mutableStateOf(false) }
    var exactOnly by remember { mutableStateOf(false) }
    var canWrite by remember { mutableStateOf(false) }
    var checkingPermission by remember { mutableStateOf(false) }
    var permissionError by remember { mutableStateOf(false) }
    var permissionRetry by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val receipt = command.receipt?.takeIf { it.commandId == command.draftId }
    val matched = merchant
    val original = remember(base) { base?.let(::JSONObject) }
    val editingMerchant = original?.getString("match_value")?.trim() ?: matched
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val resumed = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(owner.accountId, owner.generation, resumed, permissionRetry) {
        if (!resumed) return@LaunchedEffect
        checkingPermission = true
        permissionError = false
        try {
            canWrite = readLifeApi(app, owner, "/api/capabilities/$IMPORT_RULE") { it.readLifeJson().optString("name") == IMPORT_RULE }
        } catch (cancel: CancellationException) { throw cancel }
        catch (failure: Exception) {
            canWrite = false
            permissionError = failure !is LifeHttpFailure || failure.status !in setOf(403, 404)
        } finally { checkingPermission = false }
    }
    LaunchedEffect(matched, revision) {
        exactOnly = false
        try {
            val page = readImportRules(app, owner, matched)
            rules = page.rules
            next = page.next
        }
        catch (cancel: CancellationException) { throw cancel }
        catch (failure: Exception) {
            if (matched == null && listOf("HTTP 400", "HTTP 422").any { it in failure.message.orEmpty() }) exactOnly = true
            else error = failure.message ?: "规则暂时无法读取。"
        }
    }
    LaunchedEffect(command.draftId, form != null) {
        if (form != null) command.observe(owner, store)
    }
    LaunchedEffect(receipt?.commandId, receipt?.status, readback) {
        if (receipt?.status != JournalStatus.COMMITTED || editingMerchant == null || form == null) return@LaunchedEffect
        val id = command.draftId
        try {
            val result = store.committedReceipt(owner, id, IMPORT_RULE)
            val ref = result.getJSONArray("resources").mealRows().single { it.getString("type") == "money_import_rule" }
            val fresh = readImportRules(app, owner, editingMerchant).rules
            check(fresh.any { it.getString("id") == ref.getString("id") && it.getInt("revision") >= ref.getInt("revision") }) { "已提交，最新规则暂未读到。" }
            if (matched == null) revision++ else rules = fresh
            form = null
            base = null
            error = null
            notice = "导入规则已保存。"
        } catch (cancel: CancellationException) { throw cancel }
        catch (failure: Exception) { error = failure.message ?: "暂时无法核对规则回执。" }
    }
    val fields = remember(form) { form?.let(::JSONObject) }
    fun defaults(row: JSONObject?) = JSONObject(row?.optJSONObject("replacements")?.toString() ?: "{}")
        .put("enabled", row?.optString("state") != "disabled")
    fun start(row: JSONObject?) {
        notice = null; error = null; base = row?.toString(); form = defaults(row).toString()
        command.draftId = journalCommandId(UUID.randomUUID().toString())
    }
    fun change(key: String, value: Any) { fields?.let { form = JSONObject(it.toString()).put(key, value).toString() }; error = null }
    val back = rememberDraftBack(fields != null && receipt == null && fields.toString() != defaults(original).toString(), busy) {
        if (form != null) {
            form = null; base = null; error = null
            if (receipt != null) {
                revision++
                notice = receipt.message
            }
        } else exit()
    }
    BackHandler(onBack = back)
    Scaffold(topBar = { RuleTopBar(back) }) { insets ->
        LazyColumn(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets).imePadding(), contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (permissionError) item {
                JournalError("暂时无法读取规则编辑权限。") { permissionRetry++ }
            }
            if (fields == null) {
                item {
                    ShadowTextField(query, { query = it.take(200) }, Modifier.fillMaxWidth(), label = { Text("原始商户名称") }, singleLine = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { merchant = query.trim(); revision++; error = null; notice = null },
                            enabled = query.isNotBlank() && !listing) { Text("查询导入规则") }
                        if (matched != null) TextButton(onClick = { query = ""; merchant = null; revision++; error = null },
                            enabled = !listing) { Text("全部规则") }
                    }
                    matched?.let { DataCaption("精确匹配 $it · 用于后续导入") }
                    notice?.let { Text(it) }
                }
                if (rules == null && error == null && !exactOnly) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                if (exactOnly) item { Text("请输入原始商户名称查询规则。") }
                if (rules?.isEmpty() == true) item { Text(if (matched == null) "还没有导入规则。" else "该商户还没有导入规则。") }
                items(rules.orEmpty(), key = { it.getString("id") }) { rule -> ShadowCard(padding = 14.dp) {
                    Text(rule.getString("match_value"), style = MaterialTheme.typography.titleMedium)
                    DataCaption(if (rule.getString("state") == "active") "已启用" else "已停用")
                    val replacements = rule.getJSONObject("replacements")
                    val facts = listOfNotNull(replacements.importText("counterparty")?.let { "导入商户" to it },
                        replacements.importText("category")?.let { "分类" to it }, ruleTypes[replacements.importText("entry_type")]?.let { "收支类型" to it },
                        mealPaymentMethods[replacements.importText("payment_method")]?.let { "支付方式" to it })
                    ValueFacts(facts)
                    if (canWrite) TextButton(onClick = { start(rule) }) { Text("编辑规则") }
                } }
                next?.let { cursor -> item {
                    TextButton(enabled = !listing, onClick = {
                        listing = true; error = null
                        scope.launch {
                            try {
                                val page = readImportRules(app, owner, null, cursor)
                                rules = (rules.orEmpty() + page.rules).distinctBy { it.getString("id") }
                                next = page.next
                            } catch (cancel: CancellationException) { throw cancel }
                            catch (failure: Exception) { error = failure.message ?: "暂时无法读取更多规则。" }
                            finally { listing = false }
                        }
                    }) { Text("加载更多规则") }
                } }
                if (canWrite && matched != null && rules?.isEmpty() == true) item { OutlinedButton(onClick = { start(null) }) { Text("新建导入规则") } }
            } else {
                val editable = canWrite && !checkingPermission && !busy && !command.checking && !command.observationError && receipt == null
                item { Text(editingMerchant.orEmpty(), style = MaterialTheme.typography.titleLarge) }
                item { ShadowTextField(fields.optString("counterparty"), { change("counterparty", it.take(200)) }, Modifier.fillMaxWidth(), enabled = editable,
                    singleLine = true, label = { Text("导入商户（选填）") }) }
                item { ShadowTextField(fields.optString("category"), { change("category", it.take(80)) }, Modifier.fillMaxWidth(), enabled = editable,
                    singleLine = true, label = { Text("分类（选填）") }) }
                item { ImportRuleChoice("收支类型", ruleTypes, fields.optString("entry_type"), editable) { change("entry_type", it) } }
                item { ImportRuleChoice("支付方式", mealPaymentMethods + ("" to "保留来源"), fields.optString("payment_method"), editable) { change("payment_method", it) } }
                item { ShadowSwitchRow("启用规则", fields.optBoolean("enabled", true), { change("enabled", it) }, enabled = editable) }
                if (receipt == null) item { Button(onClick = {
                    val request = try { importRuleCommand(requireNotNull(editingMerchant), fields, original) }
                    catch (failure: Exception) { error = failure.message; return@Button }
                    busy = true; error = null
                    scope.launch {
                        try { store.enqueue(owner, command.draftId, request) }
                        catch (cancel: CancellationException) { throw cancel }
                        catch (failure: Exception) { error = failure.message ?: "无法保存到本机队列。" }
                        finally { busy = false }
                    }
                }, enabled = editable) { Text("保存导入规则") } }
                if (command.observationError) item { JournalError("暂时无法读取本机回执。") { command.observe(owner, store, force = true) } }
                receipt?.let { status -> item {
                    Text(status.message)
                    when {
                        status.status == JournalStatus.COMMITTED -> TextButton(onClick = { readback++ }) { Text("重新核对已保存规则") }
                        status.conflict -> TextButton(onClick = { form = null; base = null; revision++; error = null }) { Text("读取当前规则") }
                        status.canCorrect -> TextButton(onClick = { command.draftId = journalCommandId(UUID.randomUUID().toString()) }) { Text("继续编辑") }
                        status.status == JournalStatus.FAILED -> TextButton(enabled = !busy, onClick = {
                            if (busy) return@TextButton
                            busy = true
                            scope.launch { try { store.retry(owner, status.commandId) } catch (cancel: CancellationException) { throw cancel }
                                catch (failure: Exception) { error = failure.message }
                                finally { busy = false } }
                        }) { Text("按原请求重试") }
                    }
                } }
            }
            error?.let { problem ->
                item {
                    if (fields == null) JournalError(problem) { error = null; revision++; permissionRetry++ }
                    else Text(problem, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable private fun ImportRuleChoice(label: String, choices: Map<String, String>, value: String, enabled: Boolean, select: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, enabled = enabled) { Text("$label · ${choices[value] ?: choices.getValue("")}") }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            choices.forEach { (id, name) -> DropdownMenuItem(text = { Text(name) }, onClick = { open = false; select(id) }) }
        }
    }
}
