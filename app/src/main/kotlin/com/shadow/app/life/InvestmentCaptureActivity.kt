package com.shadow.app.life

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import com.shadow.app.FoliantClient

import com.shadow.app.ShadowTopAppBar
import com.shadow.app.BusyMark
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow

import com.shadow.app.ShadowDateField

import com.shadow.app.Mark
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowRow

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.shadow.app.BotTheme
import com.shadow.bot.ApiFailure
import com.shadow.life.InvestmentEvidence
import com.shadow.life.InvestmentScene
import com.shadow.life.InvestmentShake
import com.shadow.life.LifeScreenCaptureService
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlinx.coroutines.withContext
import java.time.LocalDate

@Composable internal fun InvestmentShakeSettings(app:ShadowApp,owner:ProductSession) {
    var revision by remember { mutableIntStateOf(0) }
    var error by remember(owner) { mutableStateOf<String?>(null) }
    val context=LocalContext.current
    var drafts by remember(owner) { mutableStateOf(emptyMap<InvestmentScene, String>()) }
    var resume by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(owner) { resume++; onPauseOrDispose {} }
    LaunchedEffect(owner, revision, resume) {
        try {
            drafts = withContext(Dispatchers.IO) {
                InvestmentScene.entries.filter { InvestmentShake.enabled(app, owner, it) }.mapNotNull { scene ->
                    InvestmentDraftStore(app, owner, scene).read()?.pages?.let { pages ->
                        scene to "打开草稿 · ${pages.screens.size} 屏 · ${pages.evidence.rows.size} 行"
                    }
                }.toMap()
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "未能读取采集草稿。" }
    }
    ShadowCard(padding = 14.dp) {
        Text("摇一摇收存投资列表",style=MaterialTheme.typography.titleMedium)
        Text("在已开启的列表摇动手机，可收存当前屏，也可继续向下采集。",style=MaterialTheme.typography.bodySmall)
        Column(Modifier.fillMaxWidth()) {
            InvestmentScene.entries.forEachIndexed { index, scene ->
                if (index > 0) HorizontalDivider(thickness = .5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                val on = remember(owner, revision, scene) { InvestmentShake.enabled(app, owner, scene) }
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).toggleable(
                        value = on,
                        role = Role.Switch,
                        onValueChange = { value ->
                            try {
                                InvestmentShake.set(app, owner, scene, value)
                                revision++
                                error = null
                            } catch (e: Exception) {
                                error = e.message ?: "未能修改此设置。"
                            }
                        },
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(scene.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = on, onCheckedChange = null,
                        colors = SwitchDefaults.colors(checkedTrackColor = Mark.Investment.ink, checkedThumbColor = Mark.Investment.wash))
                }
                if (on) drafts[scene]?.let { label ->
                    TextButton(onClick = { context.startActivity(InvestmentCaptureActivity.forDraft(context, owner, scene)) }) {
                        Text(label)
                    }
                }
            }
        }
        if(LifeScreenCaptureService.active==null) {
            ShadowRow(Mark.Accessibility, "打开系统无障碍设置", titleMaxLines = 2, open = {
                try { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                catch (_: Exception) { error = "系统设置未能打开。" }
            })
        }
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
    }
}

class InvestmentCaptureActivity : ComponentActivity() {
    companion object {
        internal fun forDraft(context: Context, owner: ProductSession, scene: InvestmentScene) =
            Intent(context, InvestmentCaptureActivity::class.java)
                .putExtra("account_id", owner.accountId).putExtra("account_subject", owner.subjectId)
                .putExtra("account_generation", owner.generation).putExtra("investment_resume", scene.name)
    }

    private val app get() = application as ShadowApp
    private val journal by lazy { AndroidLifeJournalStore(app) }
    private val page by lazy {
        runCatching { InvestmentEvidence.from(requireNotNull(intent.getStringExtra("investment_snapshot")),
            requireNotNull(intent.getStringExtra("investment_date"))) }.getOrNull()
    }
    private val scene by lazy {
        page?.scene ?: runCatching { InvestmentScene.valueOf(requireNotNull(intent.getStringExtra("investment_resume"))) }.getOrNull()
    }
    private var owner by mutableStateOf<ProductSession?>(null)
    private var pages by mutableStateOf<InvestmentPages?>(null)
    private var draftVersion by mutableStateOf<String?>(null)
    private var savedImportOptions = InvestmentImportOptions()
    private var submissionId by mutableStateOf<String?>(null)
    private var savingId: String? = null
    private var submittedDraftVersion: String? = null
    private var saving by mutableStateOf(false)
    private var error by mutableStateOf<String?>(null)
    private var warning by mutableStateOf<String?>(null)
    private var foliantReceipt by mutableStateOf<String?>(null)
    private var load: Job? = null

    private fun isOwner(session: ProductSession?) = session != null && session.accountId == intent.getStringExtra("account_id") &&
        session.subjectId == intent.getStringExtra("account_subject") && session.generation == intent.getLongExtra("account_generation", -1L) &&
        scene?.let { InvestmentShake.enabled(app, session, it) } == true

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("submission", submissionId ?: savingId)
        outState.putString("submission_draft_version", submittedDraftVersion)
        outState.putString("foliant_receipt", foliantReceipt)
    }

    override fun onPause() {
        load?.cancel()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        load?.cancel()
        val kind = scene ?: run {
            error = "无法读取本次投资采集，请重新打开采集记录。"
            return
        }
        val receipt = submissionId
        val submittedVersion = submittedDraftVersion
        load = lifecycleScope.launch {
            try {
                val active = withContext(Dispatchers.IO) { app.sessions.active()?.takeIf(::isOwner) }
                if (active == null) {
                    owner = null; pages = null
                    error = "本次采集已结束，请在当前生活账号重新摇动手机。"
                    return@launch
                }
                if (saving) return@launch
                val (draft, submitted) = withContext(Dispatchers.IO) {
                    val store = InvestmentDraftStore(app, active, kind)
                    val stored = receipt?.let { storedPages(active, it) }
                    // Room may publish the receipt before the old Activity finishes clearing the draft.
                    if (stored != null && submittedVersion != null) store.clearSubmitted(submittedVersion)
                    val draft = store.read()?.takeIf { stored == null || it.pages.evidence == stored.evidence }
                    draft to stored
                }
                withContext(Dispatchers.IO) { check(isOwner(app.sessions.active())) }
                owner = active
                if (submitted == null) submissionId = null else submittedDraftVersion = null
                draftVersion = draft?.version
                savedImportOptions = draft?.importOptions ?: InvestmentImportOptions()
                warning = null
                val captured = page
                pages = when {
                    submitted != null -> submitted
                    captured == null -> draft?.pages ?: error("这份草稿已结束。")
                    draft == null -> InvestmentPages(captured)
                    else -> try { draft.pages.next(captured) }
                        catch (e: IllegalArgumentException) { warning = e.message; draft.pages }
                }
                error = null
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                owner = null; pages = null
                error = e.message ?: "未能读取这次采集。"
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        submissionId = savedInstanceState?.getString("submission")
        submittedDraftVersion = savedInstanceState?.getString("submission_draft_version")
        foliantReceipt = savedInstanceState?.getString("foliant_receipt")
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        setContent { BotTheme {
            androidx.activity.compose.BackHandler(saving) {}
            val active = owner
            val capture = pages
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                var confirmDiscard by remember(active, capture) { mutableStateOf(false) }
                if (confirmDiscard && active != null && capture != null) AlertDialog(
                    onDismissRequest = { confirmDiscard = false },
                    title = { Text("取消整次采集？") },
                    text = { Text("已采集的页面将从本机草稿中移除。") },
                    confirmButton = {
                        TextButton(onClick = { confirmDiscard = false; discard(active, capture) }, enabled = !saving) {
                            Text("确认取消采集", color = MaterialTheme.colorScheme.error)
                        }
                    },
                    dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("保留采集") } },
                )
                val scroll = TopAppBarDefaults.pinnedScrollBehavior()
                Scaffold(Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection),
                    containerColor = MaterialTheme.colorScheme.background, topBar = {
                        ShadowTopAppBar(title = {
                            Text(scene?.title ?: "投资列表", maxLines = 1, overflow = TextOverflow.Ellipsis,
                                autoSize = TextAutoSize.StepBased(12.sp, 20.sp))
                        },
                            navigationIcon = {
                                IconButton(onClick = ::finish, enabled = !saving) {
                                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, if (page == null) "返回" else "返回来源应用")
                                }
                            },
                            actions = {
                                if (active != null && draftVersion != null && submissionId == null && capture != null) {
                                    IconButton(enabled = !saving, onClick = { confirmDiscard = true }) {
                                        Icon(Icons.Outlined.Delete, "取消整次采集", tint = MaterialTheme.colorScheme.error)
                                    }
                                }
                            },
                            scrollBehavior = scroll)
                }) { padding ->
                    Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
                        .padding(start = 18.dp, end = 18.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (capture == null && error == null) Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            BusyMark(Mark.Investment, 28.dp)
                        }
                        if (active != null && capture != null) {
                            val key = remember(active, capture) { capture.evidence.command(active).first }
                            val state by remember(active, key) { journal.submission(active, key) }.collectAsState(null)
                            val status = state
                            val showDraftActions = submissionId == null && (status == null || draftVersion != null)
                            val evidence = capture.evidence
                            val canImport = evidence.scene == InvestmentScene.Trades && active.captureUsesShadowSession()
                            var chooseRows by rememberSaveable(key) { mutableStateOf(false) }
                            var excludedRows by rememberSaveable(key) { mutableStateOf(savedImportOptions.excludedRows.toList()) }
                            val excluded = remember(excludedRows) { excludedRows.toSet() }
                            val needsDate = remember(evidence, excluded) { canImport && evidence.needsTradeDate(excluded) }
                            var dateText by rememberSaveable(key) { mutableStateOf(savedImportOptions.confirmedDate?.toString().orEmpty()) }
                            val confirmedDate = remember(dateText) { runCatching { LocalDate.parse(dateText) }.getOrNull() }
                            var savedCharges by rememberSaveable(key) { mutableStateOf(savedImportOptions.json().toString()) }
                            val charges = remember(savedCharges) { InvestmentImportOptions.restore(JSONObject(savedCharges)).charges }
                            val importOptions = InvestmentImportOptions(excluded, confirmedDate, charges)
                            val tradeImport = remember(evidence, importOptions) {
                                if (canImport && (!needsDate || confirmedDate != null))
                                    runCatching { evidence.capturedTradeImport(confirmedDate, excluded, charges) } else null
                            }
                            var screen by rememberSaveable(key) { mutableIntStateOf(-1) }
                            val slice = capture.screens.getOrNull(screen)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("${evidence.date} · ${capture.screens.size} 屏 · ${evidence.rows.size} 行",
                                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.align(Alignment.CenterVertically))
                                if (capture.screens.size > 1) {
                                    var selecting by remember { mutableStateOf(false) }
                                    Box {
                                        TextButton(onClick = { selecting = true }) { Text(if (slice == null) "按采集屏查看" else "第 ${screen + 1} 屏") }
                                        DropdownMenu(selecting, { selecting = false }) {
                                            DropdownMenuItem(text = { Text("全部 ${evidence.rows.size} 行") }, onClick = { screen = -1; selecting = false })
                                            capture.screens.forEachIndexed { i, page ->
                                                DropdownMenuItem(text = { Text("第 ${i + 1} 屏 · 第 ${page.start + 1}–${page.endExclusive} 行") },
                                                    onClick = { screen = i; selecting = false })
                                            }
                                        }
                                    }
                                }
                            }
                            warning?.let { Text("本屏未合并。$it", color = MaterialTheme.colorScheme.error) }
                            when {
                                status?.status == JournalStatus.COMMITTED -> TextButton(onClick = { openOriginal(active, key) }) { Text("查看已收存的原资料") }
                                status?.status == JournalStatus.FAILED -> {
                                    Text(status.message, color = MaterialTheme.colorScheme.error)
                                    OutlinedButton(enabled = !saving, onClick = { work { journal.retry(active, key) } }) { Text("重新同步") }
                                }
                                status != null || submissionId != null -> Text("已保存到本机，等待同步到生活资料。")
                            }
                            val visible = if (slice == null) evidence.rows else evidence.rows.subList(slice.start, slice.endExclusive)
                            val visibleList = androidx.compose.runtime.key(screen) { rememberLazyListState() }
                            if (canImport && foliantReceipt == null) {
                                TextButton(enabled = !saving, onClick = { chooseRows = !chooseRows }) {
                                    Text(if (chooseRows) "完成选行 · 跳过 ${excluded.size} 行" else
                                        if (excluded.isEmpty()) "选择录入行或填写费税" else "调整录入行及费税 · 跳过 ${excluded.size} 行")
                                }
                            }
                            LazyColumn(Modifier.weight(1f), state = visibleList, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                itemsIndexed(visible) { index, row ->
                                    val rowIndex = (slice?.start ?: 0) + index
                                    if (canImport && chooseRows && foliantReceipt == null) {
                                        com.shadow.app.ShadowCheckRow("录入第 ${rowIndex + 1} 行", rowIndex !in excluded,
                                            { include -> excludedRows = if (include) excludedRows - rowIndex else excludedRows + rowIndex }, enabled = !saving)
                                    }
                                    if (!chooseRows && rowIndex in excluded) DataCaption("第 ${rowIndex + 1} 行 · 已跳过录入")
                                    InvestmentEvidenceRow(evidence.scene, evidence.columns.zip(row), rowIndex)
                                    if (canImport && foliantReceipt == null && rowIndex !in excluded) {
                                        val current = charges[rowIndex] ?: TradeCharges()
                                        if (chooseRows) {
                                            fun change(value: TradeCharges) {
                                                if (value.commission.length > 24 || value.tax.length > 24) return
                                                val next = if (value == TradeCharges()) charges - rowIndex else charges + (rowIndex to value)
                                                savedCharges = importOptions.copy(charges = next).json().toString()
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                OutlinedTextField(current.commission, { change(current.copy(commission = it.trim())) },
                                                    Modifier.weight(1f), enabled = !saving, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), label = { Text("佣金（元）") })
                                                OutlinedTextField(current.tax, { change(current.copy(tax = it.trim())) },
                                                    Modifier.weight(1f), enabled = !saving, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), label = { Text("印花税（元）") })
                                            }
                                            DataCaption("按交割单填写。A 股买入印花税可留空，其他费税免收请填 0，留空表示未知。已有成交不会被覆盖。")
                                        } else if (current != TradeCharges()) {
                                            DataCaption("佣金 ${current.commission.ifBlank { "未知" }} · 印花税 ${current.tax.ifBlank { "未知" }}")
                                        }
                                    }
                                }
                            }
                            if (submissionId == null) {
                                OutlinedButton(onClick = { continueOnSource(active, capture, importOptions) }, enabled = !saving, modifier = Modifier.fillMaxWidth()) {
                                    Text(if (warning == null) "继续采下一屏" else "返回调整滚动位置")
                                }
                            }
                            foliantReceipt?.let { Text(it) }
                            if (needsDate && foliantReceipt == null) {
                                ShadowDateField(dateText, "填写缺失的成交日期", !saving, initialDate = evidence.date) {
                                    dateText = it
                                }
                                if (dateText.isBlank()) TextButton(onClick = { dateText = evidence.date.toString() },
                                    enabled = !saving) { Text("确认使用采集日 ${evidence.date}") }
                            }
                            tradeImport?.exceptionOrNull()?.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                            val tradePayload = tradeImport?.getOrNull()
                            if (tradePayload != null && foliantReceipt == null) {
                                Button(onClick = { importTrades(active, capture, tradePayload, importOptions) }, enabled = !saving,
                                    modifier = Modifier.fillMaxWidth()) {
                                    Text(if (saving) "正在处理" else "录入 Foliant · ${tradePayload.count} 笔")
                                }
                            }
                            if (showDraftActions) {
                                val save = { work { submit(active, capture) } }
                                if (tradePayload == null) {
                                    Button(onClick = save, enabled = !saving, modifier = Modifier.fillMaxWidth()) {
                                        Text(if (saving) "正在保存" else "收存这 ${evidence.rows.size} 行")
                                    }
                                } else {
                                    OutlinedButton(onClick = save, enabled = !saving, modifier = Modifier.fillMaxWidth()) {
                                        Text("收存到生活资料")
                                    }
                                }
                            }
                        }
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        } }
    }

    private fun work(action: suspend () -> Unit) {
        if (saving) return
        saving = true
        error = null
        lifecycleScope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "暂时无法保存。" }
            finally { saving = false; savingId = null }
        }
    }

    private fun continueOnSource(active: ProductSession, capture: InvestmentPages, options: InvestmentImportOptions) = work {
        if (warning == null) withContext(Dispatchers.IO) {
            check(isOwner(app.sessions.active())) { "账号或采集设置已变化。" }
            InvestmentDraftStore(app, active, capture.evidence.scene).persist(draftVersion, capture, options)
        }
        val opened = if (page == null) runCatching {
            packageManager.getLaunchIntentForPackage(capture.evidence.scene.pkg)?.let { startActivity(it); true } == true
        }.getOrDefault(false) else true
        val hint = if (opened) "草稿已保留。向下浏览时保留上屏末尾两行，再摇一次。"
            else "草稿已保留。请打开来源应用的原列表，保留上屏末尾两行，再摇一次。"
        Toast.makeText(this, hint, Toast.LENGTH_LONG).show()
        finish()
    }

    private fun discard(active: ProductSession, capture: InvestmentPages) = work {
        withContext(Dispatchers.IO) { InvestmentDraftStore(app, active, capture.evidence.scene).finish(draftVersion) {} }
        finish()
    }

    private suspend fun storedPages(active: ProductSession, key: String): InvestmentPages? {
        app.checkLifeAccount(active)
        val row = app.database.commands().command(key) ?: return null
        check(row.accountId == active.accountId && row.subjectId == active.subjectId && row.capability == "library.capture")
        val source = JSONObject(app.queue.commandBody(row)).getJSONObject("input").getJSONObject("source").getString("original_text")
        return InvestmentPages.restore(source).also { check(it.evidence.command(active).first == key && it.evidence.scene == scene) }
    }

    private fun importTrades(active: ProductSession, capture: InvestmentPages, request: CapturedTradeImport,
        options: InvestmentImportOptions) = work {
        val key = capture.evidence.command(active).first
        // The receipt in Life does not record the row selection or date used for Foliant.
        val version = withContext(Dispatchers.IO) {
            check(isOwner(app.sessions.active())) { "生活账号已切换。" }
            InvestmentDraftStore(app, active, capture.evidence.scene).persist(draftVersion, capture, options)
        }
        draftVersion = version
        val receipt = try { request.record(app, active) }
        catch (failure: ApiFailure) {
            if (failure.status != 401) throw failure
            error = "采集内容已保存。请重新登录 Shadow，再从投资采集草稿继续。"
            return@work
        }
        catch (e: java.io.IOException) {
            error = "暂未确认 Foliant 入账，重试会核对已录入的成交。"
            return@work
        }
        FoliantClient.ledgerChanged()
        foliantReceipt = request.summary(receipt)
        if (submissionId != key) submit(active, capture)
        else {
            withContext(Dispatchers.IO) { InvestmentDraftStore(app, active, capture.evidence.scene).clearSubmitted(version) }
            draftVersion = null
        }
    }

    private suspend fun submit(active: ProductSession, capture: InvestmentPages) {
        val (key, input) = capture.command(active)
        val version = draftVersion
        savingId = key
        submittedDraftVersion = version
        withContext(Dispatchers.IO) {
            check(isOwner(app.sessions.active())) { "账号或采集设置已变化。" }
            InvestmentDraftStore(app, active, capture.evidence.scene).finish(version) {
                // Different scroll positions can produce the same complete rows. The first sealed receipt wins.
                val stored = storedPages(active, key)
                if (stored == null) journal.enqueue(active, key, JournalCommand("library.capture", input))
                else check(stored.evidence == capture.evidence) { "资料内容发生变化，请重新打开。" }
            }
        }
        submissionId = key
        submittedDraftVersion = null
        draftVersion = null
        warning = null
    }

    private fun openOriginal(active: ProductSession, key: String) = work {
        val target = journal.committedTarget(active, key)
        check(target?.kind == "library_item" && owner == active && isOwner(app.sessions.active())) { "无法打开这份资料，请在生活资料中按名称搜索。" }
        startActivity(LifeReferenceActivity.forAccount(this, requireNotNull(target).id, active.accountId, active.subjectId))
    }
}
