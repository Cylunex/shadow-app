package com.shadow.app.life

import com.shadow.app.ShadowTopAppBar
import com.shadow.app.ShadowRefresh

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class LifeDayDetailActivity : ComponentActivity() {
    companion object {
        internal fun intent(context: Context, owner: ProductSession, target: DayRecordTarget): Intent {
            require(target.path != null)
            if (target.domain=="assistant") return when(target.kind) {
                "assistant_thread" -> LifeAssistantActivity.intent(context,owner,threadId=target.id)
                "assistant_message" -> LifeAssistantActivity.intent(context,owner,threadId=target.parentId).putExtra("focusMessage",target.id)
                else -> LifeAssistantActivity.intent(context,owner,when(target.kind){
                    "assistant_task" -> "tasks"; "assistant_learning" -> "learning"; else -> "intentions"
                }).putExtra("entryId",target.id)
            }
            if (target.kind == "amount_evidence") return LifeAmountEvidenceActivity.intent(context,owner,requireNotNull(target.parentId),target.id)
            if (target.domain == "finance") return LifeFinanceActivity.intent(context,owner,LifeFinanceSection.entries.single { it.kind == target.kind },target.id)
            if (target.kind == "activity_capture") return LifeCaptureActivity.intent(context,owner,target.kind,target.id)
            if (target.domain == "captures") return LifeCaptureActivity.intent(context,owner,target.kind,target.id)
            if (target.kind == "dish_preference") return LifeDiningActivity.intent(context,owner,prefId = target.id)
            if (target.kind == "merchant_dish") return LifeDiningActivity.intent(context,owner,foodId = target.id)
            if (target.domain == "personal") return LifePersonalActivity.record(context,owner,target.kind,target.id)
            when (target.kind) {
                "import_batch" -> return LifeImportActivity.intent(context, owner, batchId = target.id)
                "import_candidate" -> return LifeImportActivity.intent(context, owner, batchId = target.parentId, candidateId = target.id)
                "import_file" -> return LifeImportActivity.intent(context, owner, fileId = target.id)
                "money_import_rule" -> return LifeImportRulesActivity.intent(context, owner, target.merchant.orEmpty())
                "meal_template" -> return LifeMealTemplatesActivity.intent(context, owner, java.time.LocalDate.now())
                "review" -> return LifeReviewActivity.intent(context, owner, LifeReviewSection.Reviews, target.id)
                "interval_event" -> return LifeReviewActivity.intent(context, owner, LifeReviewSection.Intervals, target.id)
                "health_episode" -> return LifeReviewActivity.intent(context, owner, LifeReviewSection.Episodes, target.id)
                "lab_result" -> return LifeReviewActivity.intent(context, owner, LifeReviewSection.Labs, target.id)
                "trip" -> return LifeTravelActivity.intent(context, owner, tripId = target.id)
                "place", "travel_map", "day_plan", "track", "connection", "diary", "checklist", "version", "run" ->
                    return LifeTravelActivity.intent(context, owner, target.parentId, target.kind, target.id)
            }
            if (target.domain == "kitchen") return LifeKitchenActivity.intent(context, owner, target.kind, target.id, target.parentId)
            if (target.kind == "workout_session") return LifeTrainingActivity.intent(context, owner, sessionId = target.id)
            if (target.kind == "workout_plan") return LifeTrainingActivity.intent(context, owner, planId = target.id)
            if (target.kind == "return_case") return LifeAfterSaleActivity.intent(context, owner, caseId = target.id)
            if (target.kind == "library_item")
                return LifeReferenceActivity.forAccount(context, target.id, owner.accountId, owner.subjectId)
            return Intent(context, LifeDayDetailActivity::class.java)
                .putExtra("owner", owner.accountId).putExtra("subject", owner.subjectId).putExtra("generation", owner.generation)
                .putExtra("domain", target.domain).putExtra("kind", target.kind).putExtra("id", target.id)
                .putExtra("parent", target.parentId)
        }
    }

    private var visibility by mutableIntStateOf(0)
    override fun onResume() { super.onResume(); visibility++ }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        val app = application as ShadowApp
        val target = DayRecordTarget(intent.getStringExtra("domain").orEmpty(), intent.getStringExtra("kind").orEmpty(),
            intent.getStringExtra("id").orEmpty(), intent.getStringExtra("parent"))
        setContent { BotTheme {
            val launchChild = rememberLifeChildLauncher(this@LifeDayDetailActivity)
            var attempt by remember { mutableIntStateOf(0) }
            var detail by remember { mutableStateOf<DayRecordDetail?>(null) }
            var cachedAt by remember { mutableStateOf<Long?>(null) }
            var canVoid by remember{mutableStateOf(false)}
            var correction by remember { mutableStateOf<RecoveredForm?>(null) }
            var sleepFact by remember { mutableStateOf<org.json.JSONObject?>(null) }
            var purchaseRecordId by remember { mutableStateOf<String?>(null) }
            var importMerchant by remember { mutableStateOf<String?>(null) }
            var selectedTarget by remember { mutableStateOf(target) }
            var owner by remember { mutableStateOf<ProductSession?>(null) }
            var error by remember { mutableStateOf<String?>(null) }
            var loading by remember { mutableStateOf(true) }
            fun refresh() {
                if (!loading) {
                    loading = true
                    attempt++
                }
            }
            WatchLifeBrowseOwner(app) {
                owner = null
                detail = null
                correction = null
                visibility++
            }
            LaunchedEffect(visibility, attempt) {
                loading = true
                var verified: ProductSession? = null
                try {
                    error = null
                    val path = checkNotNull(target.path) { "记录链接无效。" }
                    val session = withContext(Dispatchers.IO) { app.sessions.active() }
                    check(session != null && session.accountId == intent.getStringExtra("owner") &&
                        session.subjectId == intent.getStringExtra("subject") && session.generation == intent.getLongExtra("generation", -1)) {
                        "生活账号已切换，请从当前账号重新打开记录。"
                    }
                    verified = session
                    val selectingExpense = intent.getBooleanExtra("selectExpense", false)
                    val snapshot = if (selectingExpense) {
                        LifeBrowseSnapshot(readLifeApi(app, session, path) { it.readLifeJson() })
                    } else readLifeBrowseJson(app, session, path)
                    val record = snapshot.value
                    cachedAt = snapshot.cachedAt
                    val canonical = if (target.kind == "weight_sample") {
                        val kind = record.getString("kind")
                        check(kind == "measurement" || kind == "observation") { "这次测量的来源已变化。" }
                        target.copy(kind = kind)
                    } else target
                    canVoid = target.kind in setOf("purchase","money_entry") && record.optString("state")=="confirmed"
                    if (target.kind == "visit" && target.parentId != null &&
                        record.optJSONObject("trip")?.optString("id") == target.parentId &&
                        record.optJSONArray("visits")?.mealRows()?.none { it.optString("id") == target.id } == true) {
                        throw LifeHttpFailure(404, "这条到访已不在当前行程中。")
                    }
                    var value = canonical.readDetail(record)
                    selectedTarget = canonical
                    correction = if (snapshot.cachedAt != null) null else when (canonical.kind) {
                        "measurement" -> runCatching { measurementCorrection(canonical, record) }.getOrNull()
                        "visit" -> visitCorrection(canonical, record)
                        else -> null
                    }
                    if (target.kind == "money_entry") {
                        purchaseRecordId = record.getString("record_id")
                        importMerchant = record.optJSONObject("money_entry")?.mealText("counterparty")
                            ?.takeIf { record.optString("state") == "confirmed" }
                    }
                    if (target.kind == "purchase" && snapshot.cachedAt == null) {
                        val recordId = record.getString("record_id")
                        purchaseRecordId = recordId
                        val payment = try {
                            val money = DayRecordTarget("money", "money_entry", recordId, null)
                            readLifeApi(app, session, requireNotNull(money.path)) { money.readDetail(it.readLifeJson()) }
                        } catch (cancel: CancellationException) { throw cancel }
                        catch (_: Exception) { null }
                        if (payment != null) {
                            val money = DayRecordTarget("money", "money_entry", recordId, null)
                            value = value.copy(links = listOf("查看关联收支" to money) + value.links,
                                fields = value.fields + payment.fields.filter { it.first == "金额" }.map { "实际支付" to it.second })
                        }
                        withContext(Dispatchers.IO) { app.checkLifeAccount(session) }
                    }
                    owner = session
                    val mealDate = value.mealDate
                    if (mealDate != null && snapshot.cachedAt != null) value = cachedMealDetail(record, mealDate)
                    val refund = value.refundable.takeIf { intent.getBooleanExtra("selectExpense", false) }
                    val route = when {
                        mealDate != null && snapshot.cachedAt == null -> LifeWorkspaceActivity.mealIntent(this@LifeDayDetailActivity, mealDate, target.id, session)
                        refund != null -> LifeDailyEntryActivity.intent(this@LifeDayDetailActivity, session, DailyEntry.Refund, refund.id, refund.currency,
                            date = intent.getStringExtra("refundDate")?.let(java.time.LocalDate::parse))
                        else -> null
                    }
                    if (canonical.kind=="sleep_session") sleepFact=record.getJSONObject("fact")
                    if (route == null) detail = value
                    else {
                        if (callingActivity?.packageName == packageName) {
                            route.addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT)
                            route.putExtra(LifeWorkspaceActivity.GATEWAY_SESSION, intent.getStringExtra(LifeWorkspaceActivity.GATEWAY_SESSION))
                            route.putStringArrayListExtra(LIFE_HOST_PROJECTS, intent.getStringArrayListExtra(LIFE_HOST_PROJECTS))
                            route.putStringArrayListExtra(LifeWorkspaceActivity.CARD_FEATURES, intent.getStringArrayListExtra(LifeWorkspaceActivity.CARD_FEATURES))
                            route.putExtra(LifeWorkspaceActivity.RECORD_CARDS, intent.getBooleanExtra(LifeWorkspaceActivity.RECORD_CARDS, false))
                        }
                        startActivity(route)
                        finish()
                    }
                } catch (failed: Exception) {
                    if (failed is CancellationException) throw failed
                    if (!failed.isTemporaryLifeReadFailure()) {
                        // Only a missing record may retain the user's own unsent edits. Never reuse the old detail.
                        owner = verified?.takeIf { failed is LifeHttpFailure && failed.status == 404 &&
                            withContext(Dispatchers.IO) { runCatching { app.checkLifeAccount(it) }.isSuccess } }
                        detail = null; cachedAt = null; canVoid = false
                        correction = null; sleepFact = null; purchaseRecordId = null
                    }
                    error = (failed as? IllegalStateException)?.message ?: "暂时无法读取这条记录。"
                } finally {
                    loading = false
                }
            }
            // Keep drafts, writes and receipt collection alive when the lazy item scrolls off screen.
            val panel = if (target.kind in setOf("measurement", "weight_sample", "visit")) {
                rememberCorrectionPanel(app, owner, correction, loading, ::refresh) {
                    setResult(RESULT_OK)
                    finish()
                }
            } else null
            val back = com.shadow.app.rememberDraftBack(panel?.dirty == true, panel?.busy == true, ::finish)
            androidx.activity.compose.BackHandler(onBack = back)
            Scaffold(containerColor = MaterialTheme.colorScheme.background, topBar = {
                ShadowTopAppBar(title = { Text("记录详情") }, navigationIcon = {
                    IconButton(onClick = back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回") }
                }, actions = { LifeShellNavigation(this@LifeDayDetailActivity) })
            }, bottomBar = {
                val session = owner
                if (session != null && detail != null && error == null && cachedAt == null)
                    selectedTarget.cardRef()?.let { ref ->
                        Column(Modifier.navigationBarsPadding().padding(horizontal = 20.dp)) {
                            LifeRecordDiscussion(this@LifeDayDetailActivity, session, ref, fullWidth = true)
                        }
                    }
            }) { padding ->
                val settings = owner?.takeIf { selectedTarget.domain == "health" }?.let {
                    rememberHealthSettings(DeviceOwner(it.accountId, it.generation, it.subjectId), visibility to attempt)
                }
                ShadowRefresh(loading && detail != null, ::refresh, "刷新记录详情",
                    Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding), enabled = !loading) {
                    LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(20.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        error?.let { message -> item { JournalError(message, ::refresh) } }
                        if (panel != null && correction == null && cachedAt == null && !loading && owner != null) {
                            item("unavailable-correction") { panel.content() }
                        }
                        if (error != null && panel?.dirty == true && correction != null) {
                            item { Text("已保留未提交的修改，重新读取后可继续编辑。") }
                        }
                        if (error == null && detail == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                        detail?.let { record ->
                            if (cachedAt != null) item {
                                LifeOfflineLabel(cachedAt)
                                if (panel?.dirty == true) Text("已保留未提交的修改，联网读取后可继续编辑。")
                                TextButton(onClick = ::refresh, enabled = !loading) { Text("重新联网读取") }
                            }
                            val price: ((String) -> Unit)? = owner?.takeIf { cachedAt == null && canVoid }?.let { account ->
                                { id -> launchChild(LifeFinanceActivity.intent(this@LifeDayDetailActivity, account, LifeFinanceSection.Prices, id)) }
                            }
                            dayDetailFacts(selectedTarget, record, settings, price) { related ->
                                owner?.let { launchChild(intent(this@LifeDayDetailActivity, it, related)) }
                            }
                            sleepFact?.let { fact -> item { LifeHealthSleepFacts(fact) } }
                            val session = owner
                            if (session != null && cachedAt == null) {
                                if (error == null && panel != null && correction != null) {
                                    item("correction") { panel.content() }
                                }
                                if (target.kind in setOf("money_entry","purchase")) purchaseRecordId?.let { source -> item {
                                    if(canVoid)ReceiptOrders(app,session,source){kind,id->
                                        launchChild(LifeCaptureActivity.intent(this@LifeDayDetailActivity,session,kind,id))
                                    }
                                    TextButton(onClick={launchChild(LifeAmountEvidenceActivity.intent(this@LifeDayDetailActivity,session,source))}) { Text("核对金额依据") }
                                } }
                                if(target.kind=="library_annotation") item {
                                    OutlinedButton(onClick={ launchChild(LifeReferenceActivity.forAccount(this@LifeDayDetailActivity,
                                        requireNotNull(target.parentId),session.accountId,session.subjectId).putExtra("focusAnnotation",target.id)) }) { Text("在原资料中定位批注") }
                                }
                                if (target.kind in setOf("owned_item", "project", "action_completion")) item {
                                    val section = if (target.domain == "items") LifeCollection.Items else LifeCollection.Plans
                                    val action = target.kind == "action_completion"
                                    val id = if (action) requireNotNull(target.parentId) else target.id
                                    OutlinedButton(onClick = {
                                        launchChild(LifeManagedActivity.intent(this@LifeDayDetailActivity, session, section, id))
                                    }) { Text(when { action -> "管理所属项目"; section == LifeCollection.Items -> "管理物品"; else -> "管理项目" }) }
                                }
                                purchaseRecordId?.takeIf { target.kind=="purchase" }?.let { recordId -> item {
                                    OutlinedButton(onClick = { launchChild(LifeAfterSaleActivity.intent(this@LifeDayDetailActivity, session, recordId = recordId)) }) {
                                        Text("查看商品与售后")
                                    }
                                } }
                                if (canVoid && target.kind == "money_entry") item {
                                    OutlinedButton(onClick = { launchChild(LifeMoneyCorrectionActivity.intent(this@LifeDayDetailActivity, session, target.id)) }) {
                                        Text("更正收支")
                                    }
                                    importMerchant?.let { merchant ->
                                        TextButton(onClick = { launchChild(LifeImportRulesActivity.intent(this@LifeDayDetailActivity, session, merchant)) }) {
                                            Text("管理该商户的导入规则")
                                        }
                                    }
                                }
                                if (canVoid) item {
                                    val type=if(target.kind=="purchase")VoidKind.Purchase else VoidKind.Money
                                    TextButton(onClick={launchChild(LifeRecordVoidActivity.intent(this@LifeDayDetailActivity,type,target.id,session.accountId,session.subjectId,session.generation))}){Text("作废这条${type.title}记录")}
                                }
                                if (record.refundable != null) item {
                                    DailyEntryButton(DailyEntry.Refund, session, record.refundable.id, record.refundable.currency, open = launchChild)
                                }
                                if (target.kind == "trip") item {
                                    Column {
                                        DailyEntryButton(DailyEntry.Visit, session, target.id, zone = record.timeZone, open = launchChild)
                                        TextButton(onClick = { launchChild(LifeReservationActivity.intent(this@LifeDayDetailActivity, session, target.id)) }) { Text("添加预订") }
                                        TextButton(onClick = { startActivity(LifeTripExportActivity.intent(this@LifeDayDetailActivity, session, target.id)) }) { Text("导出行程") }
                                    }
                                }
                                if (target.kind == "reservation" && target.parentId != null) item {
                                    OutlinedButton(onClick = { launchChild(LifeReservationActivity.intent(this@LifeDayDetailActivity, session, target.parentId, target.id)) }) {
                                        Text("管理这笔预订")
                                    }
                                }
                            }
                            if (session != null && record.links.isNotEmpty()) {
                                item {
                                    LifeShortcutGroup("关联记录", record.links.map { (label, next) ->
                                        LifeShortcut(lifeDomainMark(next.domain), label) {
                                            launchChild(LifeDayDetailActivity.intent(this@LifeDayDetailActivity, session, next))
                                        }
                                    })
                                }
                            }

                        }
                    }
                }
            }
        } }
    }
}
