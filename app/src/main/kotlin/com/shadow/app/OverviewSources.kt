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

private data class OverviewRow(val title: String, val subtitle: String, val open: () -> Unit)

@Composable private fun SourceRows(query: String, source: Any?, label: String, noResults: String, status: @Composable () -> Unit = {}, read: suspend () -> List<OverviewRow>) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    if (!lifecycle.isAtLeast(Lifecycle.State.RESUMED)) return
    var retry by remember { mutableIntStateOf(0) }
    var result by remember(query, source, retry) { mutableStateOf<List<OverviewRow>?>(null) }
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
            result == null -> Text("正在读取…", style = MaterialTheme.typography.bodySmall)
            result!!.isEmpty() -> Text(noResults)
            else -> result.orEmpty().forEachIndexed { index, row ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(Modifier.fillMaxWidth().clickable(onClick = row.open).padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(row.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (row.subtitle.isNotBlank()) Text(row.subtitle, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (result != null) IconButton(onClick = { retry++ }, modifier = Modifier.align(Alignment.End)) { Icon(Icons.Outlined.Refresh, "刷新${label}摘要") }
    }
}

@Composable internal fun LocalLifeOverview(query: String, vm: BotViewModel, state: ScreenState, fallback: @Composable () -> Unit) {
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
    SourceRows(query, current, "生活", if (query.isEmpty()) "今天暂无生活记录" else "没有找到生活记录",
        status = { LifeOfflineLabel(cachedAt) }) {
        val rows = if (query.isEmpty()) {
            val zone = ZoneId.systemDefault()
            val today = LocalDate.now(zone)
            val snapshot = readLifeBrowseJson(app, current, dayPath(today, zone, null))
            val day = readDaySlice(snapshot.value, today, zone)
            cachedAt = snapshot.cachedAt
            day.items.map { CollectionRow(it.libraryId ?: it.key, it.title,
                listOfNotNull(it.time, it.amount).joinToString(" · "), it.detail, it.libraryId != null) }
        } else {
            val search = LifeCollection.Search
            val snapshot = readLifeBrowseJson(app, current, search.path(query, null))
            cachedAt = snapshot.cachedAt
            search.page(snapshot.value, query).rows
        }
        rows.filter { it.library || it.target?.path != null }.take(3).map { row ->
            OverviewRow(row.title, row.subtitle) {
                val target = if (row.library) LifeReferenceActivity.forAccount(context, row.id, current.accountId, current.subjectId)
                    else LifeDayDetailActivity.intent(context, current, requireNotNull(row.target))
                launch.value(target)
            }
        }
    }
}

@Composable internal fun InvestmentOverview(query: String, vm: BotViewModel) {
    val context = LocalContext.current
    val store = remember(context) { SecureStateStore(context) }
    val identityRevision by FoliantClient.identityChanges.collectAsState()
    SourceRows(query, store to identityRevision, "投资", "没有匹配的持仓或成交") {
        val generation = withContext(Dispatchers.IO) { FoliantClient.generation(store) }
            ?: throw OverviewAuthorization("授权后可查看投资账本。")
        val scope = withContext(Dispatchers.IO) { FoliantClient.ledgerScope(store) }
            ?: throw OverviewAuthorization("请重新授权投资读取。")
        val data = FoliantClient.read(context, "portfolio", generation)
        val summary = if (query.isEmpty()) {
            val valuation = data.optJSONObject("valuation")
            listOf(OverviewRow(valuation?.let { "组合市值  ${it.get("total_mv")} 元" } ?: "暂无组合估值",
                listOfNotNull(valuation?.optString("snap_date"), "持仓 ${data.getInt("holdings_count")} 项").joinToString(" · ")) {
                vm.navigate(Destination.Investments)
            })
        } else {
            val holdings = data.getJSONArray("holdings")
            (0 until holdings.length()).map { holdings.getJSONObject(it) }.filter {
                it.optString("name").contains(query, true) || it.optString("code").contains(query, true)
            }.take(3).map { row ->
                OverviewRow("持仓 · ${row.getString("name")} · ${row.getString("code")}", "数量 ${row.get("quantity")}") {
                    vm.navigate(Destination.InvestmentHolding(row.getString("code"), scope))
                }
            }
        }
        val trades = FoliantClient.read(context, "trades", generation, query).getJSONArray("records")
        val limit = if (query.isEmpty()) 1 else 3
        summary + (0 until minOf(limit, trades.length())).map { i ->
            val row = trades.getJSONObject(i)
            val target = Destination.InvestmentTrade(row.getLong("id"), scope)
            OverviewRow("${row.getString("name")} · ${row.getString("code")}", "${row.getString("trade_type")} · ${row.getString("trade_time")}") {
                vm.navigate(target)
            }
        }
    }
}

@Composable internal fun AssistantOverview(query: String, vm: BotViewModel, roles: List<String>, state: ScreenState) {
    SourceRows(query, vm.overviewSessionKey to roles, "助手", if (query.isEmpty()) "暂无进行中的事项" else "没有找到相关事项") {
        vm.overviewWorks(query).map { work ->
            OverviewRow(work.goal, state.bot.roles.firstOrNull { it.id == work.entryId }?.name.orEmpty()) { vm.openOverviewWork(work) }
        }
    }
}
