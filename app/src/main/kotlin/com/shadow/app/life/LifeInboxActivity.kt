package com.shadow.app.life

import com.shadow.app.ShadowDateField
import com.shadow.app.ShadowTimeField
import androidx.compose.ui.platform.LocalContext
import com.shadow.life.ReminderPreview
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import com.shadow.app.ShadowSwitchRow

import com.shadow.app.ShadowTopAppBar

import com.shadow.app.ShadowEmptyState

import com.shadow.app.ShadowFilterChip
import com.shadow.app.ShadowCard
import com.shadow.app.Mark
import com.shadow.app.ShadowTextField
import com.shadow.app.ShadowRefresh

import android.content.Intent
import android.Manifest
import android.os.Build
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import org.json.JSONObject
import com.shadow.life.NOTICE_TARGET
import com.shadow.life.NotificationSyncScheduler
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.shadow.app.BotTheme
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

internal data class LifeInboxState(
    val session: ProductSession? = null, val items: List<LifeNotice> = emptyList(), val next: String? = null,
    val preferences: InboxPreferences? = null, val preferencePending: InboxPending? = null,
    val savingRows: Set<String> = emptySet(), val filter: NoticeFilter = NoticeFilter(),
    val busy: Boolean = true, val error: String? = null, val signedOut: Boolean = false, val wrongOwner: Boolean = false,
)

internal class LifeInboxController(private val store: LifeNoticeStore, private val scope: CoroutineScope) {
    var state by mutableStateOf(LifeInboxState())
        private set
    private var expected: String? = null
    private var expectedSubject: String? = null
    private var job: Job? = null
    private var retryAction: (() -> Unit)? = null
    private val usedCursors = mutableSetOf<String>()

    fun open(accountId: String?, subjectId: String? = null) {
        expected = accountId
        expectedSubject = subjectId
        val owner = try { store.active() } catch (_: Exception) {
            clear()
            state = LifeInboxState(busy = false, error = "无法读取本机的生活账号。")
            retryAction = { open(accountId, subjectId) }
            return
        }
        if (owner == null) {
            clear()
            state = LifeInboxState(busy = false, signedOut = true)
            return
        }
        if ((accountId != null && owner.accountId != accountId) || (subjectId != null && owner.subjectId != subjectId)) {
            changed()
            return
        }
        if (state.session.matchesInboxOwner(owner)) {
            if (usedCursors.isEmpty()) refresh()
        } else {
            clear()
            state = LifeInboxState(session = owner)
            fetch(owner, null)
        }
    }

    fun clear() {
        job?.cancel()
        retryAction = null
        usedCursors.clear()
        state = LifeInboxState()
    }

    private fun changed() {
        clear()
        state = LifeInboxState(busy = false, wrongOwner = true, error = "这条提醒来自不同的生活账号，请返回后切换账号。")
    }

    fun current(owner: ProductSession): Boolean {
        if (!state.session.matchesInboxOwner(owner)) return false
        if (runCatching { store.active().matchesInboxOwner(owner) }.getOrDefault(false)) return true
        changed()
        return false
    }

    fun refresh() {
        val owner = state.session ?: return
        if (state.busy || state.savingRows.isNotEmpty() || !current(owner)) return
        usedCursors.clear()
        fetch(owner, null)
    }

    fun filter(value: NoticeFilter) {
        val owner = state.session ?: return
        if (state.busy || state.savingRows.isNotEmpty() || state.filter == value || !current(owner)) return
        usedCursors.clear()
        state = state.copy(filter = value, items = emptyList(), next = null)
        fetch(owner, null)
    }

    fun more() {
        val owner = state.session ?: return
        val cursor = state.next ?: return
        if (!state.busy && state.savingRows.isEmpty() && current(owner)) fetch(owner, cursor)
    }

    private fun fetch(owner: ProductSession, cursor: String?) {
        state = state.copy(busy = true, error = null)
        retryAction = null
        job = scope.launch {
            try {
                val result = store.page(owner, cursor, state.filter)
                if (!current(owner)) return@launch
                if (cursor != null) usedCursors += cursor
                val items = if (cursor == null) result.items else state.items + result.items
                state = state.copy(preferences = result.preferences, preferencePending = result.preferencePending, items = items.distinctBy { it.id }, next = result.next?.takeUnless { it in usedCursors }, busy = false)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (current(owner)) {
                    state = state.copy(busy = false, error = (e as? IllegalStateException)?.message ?: "暂时无法读取提醒。")
                    retryAction = { if (current(owner)) fetch(owner, cursor) }
                }
            }
        }
    }

    fun retry() { if (!state.busy) retryAction?.invoke() }

    fun update(id: String, action: NoticeAction, until: Instant? = null) {
        val owner = state.session ?: return
        val notice = state.items.find { it.id == id } ?: return
        if (state.busy || id in state.savingRows || notice.receipt == ReadReceipt.Waiting || !current(owner)) return
        if (notice.receipt == ReadReceipt.Failed) {
            if (action != notice.action) return
        } else if ((action == NoticeAction.Read && notice.isRead) || (action == NoticeAction.Unread && !notice.isRead)) return
        val requested = if (action == NoticeAction.Snooze) until ?: notice.snoozeUntil?.takeIf {
            notice.receipt == ReadReceipt.Failed && it > Instant.now()
        } ?: Instant.now().plusSeconds(3600) else null
        state = state.copy(savingRows = state.savingRows + id)
        scope.launch {
            try {
                val command = store.update(owner, id, action, requested)
                if (current(owner)) state = state.copy(items = state.items.map {
                    if (it.id == id) it.copy(receipt = ReadReceipt.Waiting, commandId = command, action = action, snoozeUntil = requested ?: it.snoozeUntil) else it
                })
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (current(owner)) state = state.copy(items = state.items.map {
                    if (it.id == id) it.copy(receipt = ReadReceipt.Failed, action = action, snoozeUntil = requested ?: it.snoozeUntil) else it
                })
            } finally {
                if (state.session.matchesInboxOwner(owner)) state = state.copy(savingRows = state.savingRows - id)
            }
        }
    }

    suspend fun observeUpdate(owner: ProductSession, id: String, command: String) {
        store.observe(owner, command).catch { if (current(owner)) {
            state = state.copy(error = "暂时无法读取同步状态。")
            retryAction = { open(expected, expectedSubject) }
        } }.collect { value ->
            if (current(owner)) state = state.copy(items = state.items.mapNotNull { row ->
                if (row.id != id || row.commandId != command) row else when (value) {
                    "committed" -> when(row.action) {
                        NoticeAction.Dismiss -> null
                        NoticeAction.Read, NoticeAction.Unread -> row.copy(isRead = row.action == NoticeAction.Read, receipt = null, commandId = null)
                            .takeIf { state.filter.acceptsRead(it.isRead) }
                        NoticeAction.Snooze -> {
                            val local = row.snoozeUntil?.atZone(ZoneId.systemDefault())
                            row.copy(snoozed = true, receipt = null, commandId = null,
                                scheduled = local?.format(inboxTime) ?: row.scheduled, day = local?.toLocalDate() ?: row.day)
                                .takeUnless { state.filter.timing == NoticeTiming.Due }
                        }
                    }
                    "failed", "blocked" -> row.copy(receipt = ReadReceipt.Failed)
                    null -> row.copy(receipt = null, commandId = null)
                    else -> row
                }
            })
        }
    }

    fun openTarget(notice: LifeNotice, open: (NoticeDestination, ProductSession) -> Unit) {
        val owner = state.session ?: return
        if (current(owner)) state.items.firstOrNull { it.id == notice.id }?.target?.let { open(it, owner) }
    }

    fun savePreferences(value: InboxPreferences) {
        val owner = state.session ?: return
        if (state.busy || state.preferencePending?.receipt == ReadReceipt.Waiting || !current(owner)) return
        state = state.copy(busy = true, error = null)
        job = scope.launch {
            try {
                val input = value.input()
                val id = store.preferences(owner, value)
                if (current(owner)) state = state.copy(busy = false, preferencePending = InboxPending(id, ReadReceipt.Waiting, input))
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (current(owner)) {
                state = state.copy(busy = false, error = e.message ?: "未能保存提醒设置。")
                retryAction = { savePreferences(value) }
            } }
        }
    }

    suspend fun observePreferences(owner: ProductSession, pending: InboxPending) {
        store.observe(owner, pending.id).catch { if (current(owner)) {
            state = state.copy(error = "暂时无法读取提醒设置的同步状态。")
            retryAction = { open(expected, expectedSubject) }
        } }.collect { value ->
            if (current(owner) && state.preferencePending?.id == pending.id) when(value) {
                "committed" -> state = state.copy(preferences = InboxPreferences.parse(pending.input), preferencePending = null)
                "failed","blocked" -> state = state.copy(preferencePending = pending.copy(receipt = ReadReceipt.Failed))
                null -> state = state.copy(preferencePending = null)
            }
        }
    }

}

class LifeInboxActivity : ComponentActivity() {
    companion object {
        const val OWNER = "com.shadow.life.NOTIFICATION_ACCOUNT"
        const val SUBJECT = "com.shadow.life.NOTIFICATION_SUBJECT"
    }
    private val inbox by lazy { LifeInboxController(AndroidLifeNoticeStore(application as ShadowApp), lifecycleScope) }

    private var incomingTarget by mutableStateOf<NoticeDestination?>(null)
    private var requestedPermission by mutableStateOf(false)
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { openInbox() }
    private fun openPermission() {
        if (Build.VERSION.SDK_INT >= 33 && !requestedPermission &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestedPermission = true
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        incomingTarget = extractTarget(intent)
        setContent { BotTheme {
            WatchLifeBrowseOwner(application as ShadowApp) { openInbox() }
            val launchChild = rememberLifeChildLauncher(this@LifeInboxActivity)
            val owner = inbox.state.session
            LaunchedEffect(incomingTarget, owner) {
                val target = incomingTarget
                if (target != null && owner != null && inbox.current(owner)) {
                    incomingTarget = null
                    intent.removeExtra(NOTICE_TARGET)
                    launchChild(target.intent(this@LifeInboxActivity, owner))
                }
            }
            InboxContent(inbox, onExit = ::finish, onRefresh = ::refreshInbox,
                onLogin = { startActivity(Intent(this, LifeWorkspaceActivity::class.java)) },
                onTarget = { target, owner -> launchChild(target.intent(this, owner)) }, onPermission = ::openPermission,
                deviceEnabled = NotificationSyncScheduler.authorized(this))
        } }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        incomingTarget = extractTarget(intent)
        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) openInbox()
    }
    private fun extractTarget(intent: Intent): NoticeDestination? {
        if (!intent.hasExtra(OWNER) || !intent.hasExtra(SUBJECT)) return null
        return intent.getStringExtra(NOTICE_TARGET)?.let { runCatching { noticeDestination(JSONObject(it)) }.getOrNull() }
    }

    private fun openInbox() {
        inbox.open(intent.getStringExtra(OWNER), intent.getStringExtra(SUBJECT))
        inbox.state.session?.let { (application as ShadowApp).refreshNotificationDevice(it) }
    }
    private fun refreshInbox() {
        inbox.refresh()
        inbox.state.session?.let { (application as ShadowApp).refreshNotificationDevice(it) }
    }
    override fun onResume() { super.onResume(); openInbox() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun InboxContent(inbox: LifeInboxController, onExit: () -> Unit,
    onRefresh: () -> Unit, onLogin: () -> Unit, onTarget: (NoticeDestination, ProductSession) -> Unit,
    onPermission: () -> Unit = {}, deviceEnabled: Boolean = false) {
    val state = inbox.state
    val account = state.session
    var lastAccountId by rememberSaveable { mutableStateOf<String?>(null) }
    var lastSubjectId by rememberSaveable { mutableStateOf<String?>(null) }
    val accountId = account?.accountId ?: lastAccountId
    val subjectId = account?.subjectId ?: lastSubjectId
    var showSettings by rememberSaveable(accountId, subjectId) { mutableStateOf(false) }
    val settingsDraft = key(accountId, subjectId) { rememberSaveableStateHolder() }
    val filter = state.filter
    var syncOnly by rememberSaveable(accountId, subjectId) { mutableStateOf(false) }
    if (account != null) {
        SideEffect { lastAccountId = account.accountId; lastSubjectId = account.subjectId }
        state.preferencePending?.takeIf { it.receipt == ReadReceipt.Waiting }?.let { pending ->
            LaunchedEffect(account, pending.id) { inbox.observePreferences(account, pending) }
        }
        for (notice in state.items) if (notice.receipt == ReadReceipt.Waiting && notice.commandId != null) key(notice.id) {
            LaunchedEffect(account, notice.commandId) { inbox.observeUpdate(account, notice.id, notice.commandId) }
        }
    }
    val settingsVisible = showSettings && account != null
    androidx.activity.compose.BackHandler(settingsVisible) { showSettings = false }
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(Modifier.nestedScroll(scroll.nestedScrollConnection), topBar = { ShadowTopAppBar(title = { Text(if (settingsVisible) "提醒设置" else "提醒收件箱") }, navigationIcon = {
        IconButton(onClick = { if (settingsVisible) showSettings = false else onExit() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回") }
    }, actions = {
        if (!showSettings && account != null) TextButton(onClick = { showSettings = true }) { Text("设置") }
    }, scrollBehavior = scroll) }) { padding ->
        val entries: LazyListScope.() -> Unit = {
            if (state.busy && account == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (state.signedOut) item {
                Text("登录生活账号后即可查看提醒。")
                Button(onClick = onLogin) { Text("打开生活工作区") }
            }
            state.error?.let { message -> item {
                if (state.wrongOwner) Text(message, color = MaterialTheme.colorScheme.error)
                else JournalError(message, inbox::retry)
            } }
            val preferences = state.preferences
            if (settingsVisible) {
                item {
                    val context = LocalContext.current
                    var mode by remember(account) { mutableStateOf(ReminderPreview.read(context, account)) }
                    ShadowCard(padding = 16.dp) {
                        Text("本机新通知显示内容", style = MaterialTheme.typography.titleMedium)
                        com.shadow.app.ShadowChipRow {
                            for (option in ReminderPreview.entries) ShadowFilterChip(mode == option, {
                                option.save(context, account)
                                mode = option
                            }, { Text(option.label) })
                        }
                        val example = mode.text(org.json.JSONObject().put("kind", "due").put("title", "图书归还提醒"))
                        Text("示例 · $example", style = MaterialTheme.typography.bodyMedium)
                        Text("仅影响之后的新通知。锁屏显示还受系统隐私设置控制。", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (preferences != null) item { settingsDraft.SaveableStateProvider("quiet") {
                    InboxSettings(preferences, state.preferencePending, state.busy, deviceEnabled, onPermission, inbox::savePreferences)
                } }
            } else {
                if (account != null) item {
                    val syncing = state.items.count { it.receipt != null }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (option in NoticeRead.entries) ShadowFilterChip(!syncOnly && filter.read == option, {
                            syncOnly = false
                            inbox.filter(filter.copy(read = option))
                        }, { Text(option.label) }, enabled = !state.busy && state.savingRows.isEmpty())
                        BrowseMenu(filter.timing.label, NoticeTiming.entries.map { it.label }, filter.timing != NoticeTiming.All) {
                            syncOnly = false
                            inbox.filter(filter.copy(timing = NoticeTiming.entries[it]))
                        }
                        if (syncing > 0 || syncOnly) ShadowFilterChip(syncOnly, { syncOnly = !syncOnly }, { Text("待同步 · $syncing") })
                    }
                }
                val noticesToShow = if (syncOnly) state.items.filter { it.receipt != null } else state.items
                if (state.session != null && !state.busy && state.error == null && noticesToShow.isEmpty()) item {
                    ShadowEmptyState(Mark.Life, when {
                        syncOnly -> "已载入的提醒没有待同步操作。"
                        filter != NoticeFilter() -> "没有符合筛选条件的提醒。"
                        else -> "还没有生活提醒。"
                    })
                }
                for ((day, notices) in noticesToShow.groupBy { it.day }) {
                    if (day != null) item(key = "day-$day") { LifeSectionTitle(day.toString()) }
                    items(notices, key = { it.id }) { item ->
                        InboxNoticeCard(item, state.busy, item.id in state.savingRows, { inbox.openTarget(item, onTarget) },
                            { inbox.update(item.id, it) }, { inbox.update(item.id, NoticeAction.Snooze, it) })
                    }
                }
                if (state.next != null && state.error == null) item {
                    OutlinedButton(onClick = inbox::more, enabled = !state.busy) { Text("更多提醒") }
                }
            }
        }
        ShadowRefresh(state.busy && account != null && !settingsVisible, onRefresh, "刷新提醒",
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
            enabled = account != null && !settingsVisible) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp), content = entries)
        }
    }
}

@Composable private fun InboxNoticeCard(item: LifeNotice, busy: Boolean, saving: Boolean, open: () -> Unit, update: (NoticeAction) -> Unit, snooze: (Instant) -> Unit) {
    val scope = rememberCoroutineScope()
    val swipe = remember { SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled) { distance -> distance * .45f } }
    val canUpdate = !busy && !saving && item.receipt == null
    val readAction = if (item.isRead) NoticeAction.Unread else NoticeAction.Read
    val commands = listOf(readAction, NoticeAction.Snooze, NoticeAction.Dismiss)
    val actionModifier = Modifier.semantics {
        if (canUpdate) customActions = commands.map { command ->
            CustomAccessibilityAction(command.label) { update(command); true }
        }
    }
    SwipeToDismissBox(swipe, modifier = actionModifier,
        enableDismissFromStartToEnd = canUpdate && !item.isRead,
        enableDismissFromEndToStart = canUpdate && !item.snoozed, gesturesEnabled = canUpdate,
        onDismiss = { direction ->
            if (canUpdate && direction != SwipeToDismissBoxValue.Settled) {
                update(if (direction == SwipeToDismissBoxValue.StartToEnd) NoticeAction.Read else NoticeAction.Snooze)
            }
            scope.launch { swipe.reset() }
        },
        backgroundContent = {
            if (swipe.dismissDirection == SwipeToDismissBoxValue.Settled) return@SwipeToDismissBox
            val reading = swipe.dismissDirection == SwipeToDismissBoxValue.StartToEnd
            Box(Modifier.fillMaxSize().background(
                if (reading) MaterialTheme.colorScheme.primaryContainer else Mark.Money.wash, MaterialTheme.shapes.extraLarge)
                .padding(horizontal = 18.dp), contentAlignment = if (reading) Alignment.CenterStart else Alignment.CenterEnd) {
                Text(if (reading) NoticeAction.Read.label else NoticeAction.Snooze.label,
                    color = if (reading) MaterialTheme.colorScheme.onPrimaryContainer else Mark.Money.ink,
                    style = MaterialTheme.typography.labelLarge)
            }
        }) {
        ShadowCard(onClick = open.takeIf { item.target != null }, onClickLabel = item.target?.label, padding = 14.dp) {
            val readStatus = when {
                saving -> "正在保存更改…"
                item.receipt == ReadReceipt.Waiting -> "已保存在本机，等待同步"
                item.receipt == ReadReceipt.Failed -> "同步失败 · ${item.action.label}"
                item.snoozed -> "已推迟"
                item.isRead -> "已读"
                else -> "未读"
            }
            val hasMenu = item.receipt == null
            Box(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(end = if (hasMenu) 48.dp else 0.dp, top = 3.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("${if (item.day == null) item.scheduled else item.scheduled.substringAfterLast(' ')} · $readStatus",
                        style = MaterialTheme.typography.labelMedium, color = when {
                            item.receipt == ReadReceipt.Failed -> MaterialTheme.colorScheme.error
                            !item.isRead -> Mark.Money.ink
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        })
                    Text(item.title, style = MaterialTheme.typography.titleMedium)
                }
                if (hasMenu) {
                    var menu by remember { mutableStateOf(false) }
                    var choosing by rememberSaveable(item.id) { mutableStateOf(false) }
                    if (choosing && canUpdate) SnoozeTimeDialog({ choosing = false }) { time ->
                        choosing = false
                        snooze(time)
                    }
                    Box(Modifier.align(Alignment.TopEnd)) {
                        IconButton(onClick = { menu = true }, enabled = canUpdate) { Icon(Icons.Outlined.MoreVert, "更多提醒操作") }
                        DropdownMenu(menu, onDismissRequest = { menu = false }) {
                            if (menu) {
                                var now by remember { mutableStateOf(Instant.now()) }
                                LaunchedEffect(Unit) {
                                    while (true) {
                                        kotlinx.coroutines.delay(60_000L - System.currentTimeMillis() % 60_000L)
                                        now = Instant.now()
                                    }
                                }
                                for (label in noticePresets(now, ZoneId.systemDefault()).keys) {
                                    DropdownMenuItem(text = { Text(label) }, onClick = {
                                        menu = false
                                        noticePresets(Instant.now(), ZoneId.systemDefault())[label]?.let(snooze)
                                    })
                                }
                            }
                            DropdownMenuItem(text = { Text("指定提醒时间") }, onClick = { menu = false; choosing = true })
                            for (command in commands) DropdownMenuItem(text = { Text(command.label) }, onClick = {
                                menu = false
                                update(command)
                            })
                        }
                    }
                }
            }
            if (item.body.isNotBlank()) Text(item.body)
            item.target?.let { target ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(target.label, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                }
            }
            if (item.receipt == ReadReceipt.Failed) {
                TextButton(onClick = { update(item.action) }, enabled = !busy && !saving) { Text("重新同步") }
            }
        }
    }
}

@Composable private fun SnoozeTimeDialog(dismiss: () -> Unit, save: (Instant) -> Unit) {
    val zone = ZoneId.systemDefault()
    var day by rememberSaveable { mutableStateOf(LocalDate.now(zone).plusDays(1).toString()) }
    var time by rememberSaveable { mutableStateOf("09:00") }
    val until = noticeTime(day, time, zone, Instant.now())
    AlertDialog(onDismissRequest = dismiss, title = { Text("指定提醒时间") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ShadowDateField(day, "日期", clearable = false) { day = it }
            ShadowTimeField(time, "时间", clearable = false) { time = it }
            if (until == null) Text("请选择未来的有效时间。", color = MaterialTheme.colorScheme.error)
            else DataCaption("本地时间 · ${zone.id}")
        }
    }, confirmButton = {
        TextButton(onClick = { noticeTime(day, time, zone, Instant.now())?.let(save) }, enabled = until != null) { Text("推迟提醒") }
    }, dismissButton = { TextButton(onClick = dismiss) { Text("取消") } })
}

@Composable private fun InboxSettings(value: InboxPreferences, pending: InboxPending?, busy: Boolean,
    deviceEnabled: Boolean, onPermission: () -> Unit, save: (InboxPreferences) -> Unit) {
    val shown = pending?.input?.let(InboxPreferences::parse) ?: value
    ShadowCard(padding = 0.dp) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {

            var enabled by rememberSaveable(shown.enabled) { mutableStateOf(shown.enabled) }
            var start by rememberSaveable(shown.start) { mutableStateOf(shown.start.orEmpty()) }
            var end by rememberSaveable(shown.end) { mutableStateOf(shown.end.orEmpty()) }
            val editable = pending == null && !busy
            ShadowSwitchRow("生活提醒", enabled, { enabled = it }, enabled = editable)
            Text("静默时段 · ${shown.zone}", style = MaterialTheme.typography.labelLarge)
            ShadowTimeField(start, "开始", enabled = editable) { start = it }
            ShadowTimeField(end, "结束", enabled = editable) { end = it }
            val next = shown.copy(enabled = enabled, start = start.trim().ifEmpty { null }, end = end.trim().ifEmpty { null })
            val valid = runCatching { next.input() }.isSuccess
            if (!valid) Text("请选择开始和结束时间，或清除两项以关闭静默时段。", color = MaterialTheme.colorScheme.error)
            when (pending?.receipt) {
                null -> Button(onClick = { save(next) }, enabled = editable && valid && next != value) { Text("保存设置") }
                ReadReceipt.Waiting -> Text("提醒设置已保存在本机，等待同步")
                ReadReceipt.Failed -> TextButton(onClick = { save(shown) }, enabled = !busy) { Text("重新同步提醒设置") }
            }
            TextButton(onClick = onPermission) { Text(if (deviceEnabled) "系统通知设置" else "开启本机系统通知") }
        }
    }
}
