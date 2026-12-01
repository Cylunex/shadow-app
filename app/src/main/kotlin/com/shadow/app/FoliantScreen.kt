package com.shadow.app

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.shadow.bot.ApiFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private fun JSONArray.rows() = List(length()) { getJSONObject(it) }
private fun JSONObject.value(key: String) = if (isNull(key)) "—" else get(key).toString()
private fun JSONObject.tradeTitle() = "${value("name")} · ${value("code")} · ${value("trade_type")}"

/** Data from the native grant never enters the Losna snapshot or its offline cache. */
@Composable internal fun FoliantScreen(vm: BotViewModel, initialTrade: String? = null) {
    val context = LocalContext.current
    val store = remember(context) { SecureStateStore(context) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    var revision by remember { mutableIntStateOf(0) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { revision++ }
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable(initialTrade) { mutableStateOf(initialTrade?.substringBefore('_')?.toLong()) }
    var selectedScope by rememberSaveable(initialTrade) { mutableStateOf(initialTrade?.substringAfter('_')) }
    androidx.activity.compose.BackHandler(selected != null && initialTrade == null) { selected = null }
    if (!lifecycle.isAtLeast(Lifecycle.State.RESUMED)) return
    key(revision) {
        val jobs = key(query, selected) { rememberCoroutineScope() }
        var owner by remember { mutableStateOf<String?>(null) }
        var generation by remember { mutableStateOf<String?>(null) }
        var sourceScope by remember { mutableStateOf<String?>(null) }
        var info by remember { mutableStateOf<JSONObject?>(null) }
        var detail by remember(selected) { mutableStateOf<JSONObject?>(null) }
        var rows by remember(query) { mutableStateOf(emptyList<JSONObject>()) }
        var cursor by remember(query) { mutableStateOf<String?>(null) }
        var notice by remember { mutableStateOf<String?>(null) }
        var loading by remember { mutableStateOf(true) }
        suspend fun read(action: suspend () -> Unit) {
            loading = true
            notice = null
            try { action() }
            catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) {
                if (error is ApiFailure && error.status in setOf(401, 403)) {
                    generation = null; sourceScope = null; owner = null; info = null; rows = emptyList(); detail = null; cursor = null
                }
                notice = (error as? ApiFailure)?.message ?: "投资服务暂时不可用。"
            } finally { loading = false }
        }
        suspend fun page(id: String, next: String?) {
            val result = FoliantClient.read(context, if (next == null) "trades" else "trades?cursor=$next", id, query)
            rows = (rows + result.getJSONArray("records").rows()).distinctBy { it.getLong("id") }
            cursor = result.optString("next_cursor").takeUnless { result.isNull("next_cursor") }
        }
        LaunchedEffect(selected, query) {
            read {
                val id = withContext(Dispatchers.IO) { FoliantClient.generation(store) } ?: return@read
                generation = id
                sourceScope = withContext(Dispatchers.IO) { FoliantClient.ledgerScope(store) }
                val target = selected
                if (target != null) {
                    val ledger = sourceScope
                    if (ledger == null || ledger != selectedScope) throw ApiFailure(403, "这笔成交属于另一个账本。")
                    detail = FoliantClient.read(context, "trades/$target", id)
                }
                else {
                    if (query.isNotEmpty()) kotlinx.coroutines.delay(250)
                    if (info == null) info = FoliantClient.read(context, "portfolio", id)
                    rows = emptyList()
                    page(id, null)
                }
                owner = withContext(Dispatchers.IO) { FoliantClient.identity(store) }
            }
        }
        LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            notice?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
            if (!loading && generation == null) item {
                Text(if (FoliantClient.configured) "授权后可读取本人投资账本。" else "此版本尚未配置投资服务。")
                if (FoliantClient.configured) Button(onClick = {
                    launcher.launch(Intent(context, OidcLoginActivity::class.java).putExtra("foliant", true))
                }) { Text("使用统一账号授权") }
            }
            detail?.let { row -> item {
                Text(row.tradeTitle(), style = MaterialTheme.typography.headlineSmall)
                val summary = listOf("成交时间" to "trade_time", "成交数量" to "quantity", "成交价（元）" to "price",
                    "成交金额（元）" to "amount", "佣金（元）" to "commission", "税费（元）" to "tax")
                    .joinToString("\n") { (label, field) -> "$label  ${row.value(field)}" }
                Text(summary)
                TextButton(onClick = {
                    val scope = selectedScope ?: return@TextButton
                    val ref = com.shadow.bot.ResourceRef("foliant.trade", "${row.getLong("id")}_$scope")
                    val directory = vm.state.value.bot.projectDirectory
                    if (directory == null || !directory.nativeResources) vm.shareError("连接支持投资卡片的助手后即可提问。")
                    else jobs.launch {
                        try {
                            val page = vm.readResource(directory, ref)
                            check(page.ref == ref && vm.state.value.bot.projectDirectory == directory)
                            vm.shareResource(ref, row.tradeTitle())
                        } catch (error: CancellationException) { throw error }
                        catch (_: Exception) { vm.shareError("当前助手连接无法核对这笔成交的账本。") }
                    }
                }) { Text("问助手") }
            } }
            if (selected != null && initialTrade == null) item { TextButton(onClick = { selected = null }) { Text("返回投资组合") } }
            if (selected == null) info?.let { data ->
                item {
                    InvestmentValuation(data)
                }
                item {
                    OutlinedTextField(query, { query = it.take(120) }, label = { Text("搜索持仓或成交") }, singleLine = true)
                }
                item { Text("持仓 · ${data.value("holdings_count")}", style = MaterialTheme.typography.titleLarge) }
                val holdings = data.getJSONArray("holdings").rows().filter { (it.value("code")+it.value("name")).contains(query.trim(), true) }
                items(holdings) { row -> ListItem(headlineContent = { Text("${row.value("name")} · ${row.value("code")}") },
                    supportingContent = { Text("数量 ${row.value("quantity")} · 单位成本 ${row.value("cost_price")} 元") }) }
                item { Text("近期成交", style = MaterialTheme.typography.titleLarge) }
                items(rows, key = { it.getLong("id") }) { row ->
                    OutlinedButton(onClick = { selectedScope = sourceScope; selected = row.getLong("id") }) { Text("${row.tradeTitle()} · ${row.value("trade_time")}") }
                }
                if (rows.isEmpty() && !loading && notice == null) item { Text("暂无成交记录") }
                cursor?.let { next -> item { TextButton(enabled = !loading, onClick = { generation?.let { id -> jobs.launch { read { page(id, next) } } } }) { Text("更多成交") } } }
            }
            item {
                TextButton(enabled = !loading, onClick = { revision++ }) { Text("刷新投资信息") }
                if (owner != null || generation != null) TextButton(onClick = {
                    jobs.launch { FoliantClient.logout(store); selected = null; revision++ }
                }) { Text("断开投资授权") }
            }
        }
    }
}

@Composable internal fun InvestmentValuation(data: JSONObject) {
    val valuation = data.optJSONObject("valuation")
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.large) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("组合市值 · CNY", style = MaterialTheme.typography.titleMedium)
            Text(valuation?.value("total_mv") ?: "暂无估值", style = MaterialTheme.typography.headlineMedium)
            valuation?.let { Text("估值日期 · ${it.value("snap_date")}") }
            Text("持仓成本 · ${data.value("total_cost")} 元", style = MaterialTheme.typography.bodyMedium)
        }
    }
}
