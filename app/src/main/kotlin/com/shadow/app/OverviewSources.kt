package com.shadow.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.shadow.app.life.*
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private class OverviewAuthorization(val explanation: String) : Exception(explanation)

private data class OverviewRow(
    val title: String, val subtitle: String, val fields: List<Pair<String, String>> = emptyList(), val open: () -> Unit,
)

@Composable private fun <T> SourceRows(
    query: String, source: Any?, label: String, noResults: String,
    status: @Composable () -> Unit = {}, refresh: Boolean = true, render: @Composable (T) -> Unit, read: suspend () -> List<T>,
) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    if (!lifecycle.isAtLeast(Lifecycle.State.RESUMED)) return
    var retry by remember { mutableIntStateOf(0) }
    var result by remember(query, source, retry) { mutableStateOf<List<T>?>(null) }
    var grantMessage by remember(query, source, retry) { mutableStateOf<String?>(null) }
    var failed by remember(query, source, retry) { mutableStateOf(false) }
    LaunchedEffect(query, source, retry) {
        try {
            if (query.isNotEmpty()) delay(300)
            result = read()
        } catch (cancel: CancellationException) { throw cancel }
        catch (error: OverviewAuthorization) { grantMessage = error.explanation }
        catch (error: com.shadow.bot.ApiFailure) {
            if (error.status in setOf(401, 403)) grantMessage = error.message else failed = true
        }
        catch (error: LifeHttpFailure) { if (error.status == 403) grantMessage = error.message else failed = true }
        catch (_: Exception) { failed = true }
    }
    Column(Modifier.fillMaxWidth()) {
        if (result != null) status()
        when {
            grantMessage != null -> Text(requireNotNull(grantMessage))
            failed -> TextButton(onClick = { retry++ }) { Text("暂时无法读取，点击重试") }
            result == null -> ReadingSkeleton()
            result!!.isEmpty() -> Text(noResults)
            else -> result.orEmpty().forEachIndexed { index, row ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                render(row)
            }
        }
        if (refresh && result != null) IconButton(onClick = { retry++ }, modifier = Modifier.align(Alignment.End)) { Icon(Icons.Outlined.Refresh, "刷新${label}摘要") }
    }
}

@Composable private fun OverviewReading(row: OverviewRow) {
    Column(Modifier.fillMaxWidth().clickable(onClick = row.open).padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(row.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (row.subtitle.isNotBlank()) DataCaption(row.subtitle)
            }
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        MetricGrid(row.fields, MaterialTheme.typography.titleMedium, MaterialTheme.colorScheme.surfaceContainerLow)
    }
}

@Composable internal fun LocalLifeOverview(query: String, vm: BotViewModel, state: ScreenState, day: LocalDate = LocalDate.now(), fallback: @Composable () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as? ShadowApp
    if (app == null) { fallback(); return }
    val launch = rememberUpdatedState(rememberLifeIntentLauncher(vm, state))
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    if (!lifecycle.isAtLeast(Lifecycle.State.RESUMED)) return
    var ownerRevision by remember { mutableIntStateOf(0) }
    WatchLifeBrowseOwner(app) { ownerRevision++ }
    var owner by remember(ownerRevision) { mutableStateOf<ProductSession?>(null) }
    var checked by remember(ownerRevision) { mutableStateOf(false) }
    var failed by remember(ownerRevision) { mutableStateOf(false) }
    LaunchedEffect(ownerRevision) {
        val account = withContext(Dispatchers.IO) { runCatching { app.sessions.active() } }
        owner = account.getOrNull()
        failed = account.isFailure
        checked = true
    }
    val current = owner
    if (current == null) {
        if (failed) Text("暂时无法读取本机生活账号。")
        else if (checked && com.shadow.life.BuildConfig.SHADOW_OIDC_ISSUER.isNotBlank()) Text("连接生活账号后可查看记录。")
        else if (checked) fallback()
        return
    }
    var cachedAt by remember(query, current) { mutableStateOf<Long?>(null) }
    SourceRows(query, current to day, "生活", if (query.isEmpty()) "今天暂无生活记录" else "没有找到生活记录",
        status = { LifeOfflineLabel(cachedAt) }, render = { row: CollectionRow ->
            CollectionRecord(row, preview = null) {
                val target = if (row.library) LifeReferenceActivity.forAccount(context, row.id, current.accountId, current.subjectId)
                    else LifeDayDetailActivity.intent(context, current, requireNotNull(row.target))
                launch.value(target)
            }
        }) {
        val rows = if (query.isEmpty()) {
            val zone = ZoneId.systemDefault()
            val today = day
            val snapshot = readLifeBrowseJson(app, current, dayPath(today, zone, null))
            val day = readDaySlice(snapshot.value, today, zone)
            cachedAt = snapshot.cachedAt
            day.items.map(DayEvent::collectionRow)
        } else {
            val search = LifeCollection.Search
            val snapshot = readLifeBrowseJson(app, current, search.path(query, null))
            cachedAt = snapshot.cachedAt
            search.page(snapshot.value, query).rows
        }
        rows.filter { it.library || it.target?.path != null }.take(3)
    }
}

@Composable internal fun InvestmentOverview(query: String, vm: BotViewModel) {
    val context = LocalContext.current
    val store = remember(context) { SecureStateStore(context) }
    val identityRevision by FoliantClient.identityChanges.collectAsState()
    SourceRows(query, store to identityRevision, "投资", if (query.isEmpty()) "暂无成交记录" else "没有匹配的持仓或成交", render = { row: OverviewRow ->
        if (query.isEmpty()) ShadowRow(Mark.Investment, row.title, row.subtitle + " · " + row.fields.first().second,
            row.fields.last().second, row.open)
        else OverviewReading(row)
    }) {
        val generation = withContext(Dispatchers.IO) { FoliantClient.generation(store) }
            ?: throw OverviewAuthorization("授权后可查看投资账本。")
        val scope = withContext(Dispatchers.IO) { FoliantClient.ledgerScope(store) }
            ?: throw OverviewAuthorization("请重新授权投资读取。")
        val origin = if (query.isEmpty()) Destination.Ecosystem else Destination.OverviewSearch
        val summary = if (query.isEmpty()) emptyList() else {
            val data = FoliantClient.read(context, "portfolio", generation)
            val holdings = data.getJSONArray("holdings")
            (0 until holdings.length()).map { holdings.getJSONObject(it) }.filter {
                it.optString("name").contains(query, true) || it.optString("code").contains(query, true)
            }.take(3).map { row ->
                OverviewRow(row.getString("name"), "持仓 · ${row.getString("code")}",
                    listOf("持仓数量" to row.folioNumber("quantity").investmentText(),
                        "单位成本（元）" to row.folioNumber("cost_price").investmentText())) {
                    vm.navigate(Destination.InvestmentHolding(row.getString("code"), scope, Destination.OverviewSearch))
                }
            }
        }
        val trades = FoliantClient.read(context, "trades", generation, query).getJSONArray("records")
        val limit = if (query.isEmpty()) 1 else 3
        summary + (0 until minOf(limit, trades.length())).map { i ->
            val row = trades.getJSONObject(i)
            val target = Destination.InvestmentTrade(row.getLong("id"), scope, origin)
            val trade = TradeTime.parse(row.folioText("trade_time"))
            OverviewRow(row.getString("name"), listOfNotNull(row.folioText("code"), row.folioText("trade_type")).joinToString(" · "),
                listOf("成交时间" to trade.overviewTime(), "成交金额" to (row.folioNumber("amount")?.let { it.moneyText() + " 元" } ?: "未提供"))) {
                vm.navigate(target)
            }
        }
    }
}

@Composable internal fun AssistantOverview(query: String, vm: BotViewModel, roles: List<String>, state: ScreenState, compact: Boolean = false) {
    SourceRows(query, vm.overviewSessionKey to roles, "助手", if (query.isEmpty()) "暂无助手事项" else "没有找到相关事项", refresh = !compact, render = { row: OverviewRow ->
        if (compact) AssistantActivityRow(row.title, row.subtitle, row.fields.firstOrNull()?.second.orEmpty(), row.open)
        else OverviewReading(row)
    }) {
        val works = vm.overviewWorks(query)
        val featured = works.firstOrNull { it.state == "waiting" } ?: works.firstOrNull { it.result.isNotBlank() } ?: works.firstOrNull()
        val shown = if (compact) listOfNotNull(featured) else works
        shown.map { work ->
            val partner = state.bot.roles.firstOrNull { it.id == work.entryId }?.name.orEmpty()
            val caption = if (compact) listOf(partner, work.result.ifBlank { work.nextStep }).filter(String::isNotBlank).joinToString(" · ") else partner
            OverviewRow(work.goal, caption,
                listOf("进展" to if (work.paused) "已暂停" else workState(work.state))) { vm.openOverviewWork(work) }
        }
    }
}

@Composable internal fun OverviewSearchScreen(state: ScreenState, vm: BotViewModel) {
    var input by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    val query = input.trim()
    val stateOfList = androidx.compose.foundation.lazy.rememberLazyListState()
    androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth(), state = stateOfList,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            androidx.compose.material3.OutlinedTextField(input, { input = it.take(120) }, Modifier.fillMaxWidth(),
                label = { Text("搜索记录或事项") }, singleLine = true, shape = MaterialTheme.shapes.large,
                trailingIcon = if (input.isEmpty()) null else ({
                    IconButton(onClick = { input = "" }) { Icon(Icons.Outlined.Close, "清除搜索") }
                }))
        }
        if (query.isNotEmpty()) {
            item { ShadowCard { Text("生活记录", style = MaterialTheme.typography.titleLarge)
                LocalLifeOverview(query, vm, state) { DataCaption("连接生活账号后可搜索") } } }
            if (FoliantClient.configured) item { ShadowCard { Text("持仓与成交", style = MaterialTheme.typography.titleLarge)
                InvestmentOverview(query, vm) } }
            val bot = state.bot
            val directory = bot.projectDirectory
            val gateway = directory?.projects?.firstOrNull { it.id == "foliant" && (it.preview != null || directory.projectActivity) }
            if (!FoliantClient.configured && gateway != null && bot.connected && !state.connecting && !bot.needsLogin &&
                !bot.offline && bot.syncIssue == null) item {
                ShadowCard {
                    ShadowRow(Mark.Investment, gateway.preview ?: "投资项目", "当前助手连接支持浏览项目记录",
                        open = { vm.navigate(Destination.Project(gateway.id, origin = Destination.OverviewSearch)) })
                }
            }
            if (bot.connected && !bot.needsLogin && !bot.offline && bot.syncIssue == null && !state.connecting && "workBrowse" in bot.capabilities)
                item { ShadowCard { Text("助手事项", style = MaterialTheme.typography.titleLarge)
                    AssistantOverview(query, vm, bot.roles.filterNot { it.archived }.map { it.id }, state) } }
        }
    }
}
