package com.shadow.app.life

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.work.WorkManager
import com.shadow.app.BotTheme
import com.shadow.life.ProductSession
import com.shadow.life.NotificationSyncScheduler
import com.shadow.life.OidcSessions
import com.shadow.life.ScaleScanService
import com.shadow.life.ShadowApp
import com.shadow.life.SyncScheduler
import com.shadow.life.HealthConnectScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

class LifeWorkspaceActivity : ComponentActivity() {
    private val journal by viewModels<LifeJournalViewModel>()
    private var browserId = ""
    private var loginService: OidcSessions? = null
    private var loginBusy by mutableStateOf(false)
    private var logoutBusy = false
    private var notice by mutableStateOf<String?>(null)
    private var loginRevision by mutableIntStateOf(0)
    private val life get() = application as ShadowApp
    private val authorization = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (!com.shadow.auth.BrowserLogin.owns(this, "life", browserId)) { loginBusy = false; return@registerForActivityResult }
        val response = result.data
        if (result.resultCode != RESULT_OK || response == null) {
            loginBusy = false
            life.sessions.cancelAttempt()
            endBrowser()
            notice = "登录已取消。"
        } else try {
            auth().complete(response) { session -> runOnUiThread {
                endBrowser()
                if (isDestroyed) return@runOnUiThread
                loginBusy = false
                notice = if (session == null) "未能完成生活账号登录，请重试。" else null
                loginRevision++
                journal.onForeground()
                if (session != null) SyncScheduler.schedule(this, session.accountId)
            } }
        } catch (_: Exception) { endBrowser(); loginBusy = false; notice = "暂时无法读取登录信息，请重试。" }
    }

    private fun auth() = loginService ?: OidcSessions(this, life.sessions).also { loginService = it }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        browserId = savedInstanceState?.getString("loginOwner").orEmpty()
        loginBusy = com.shadow.auth.BrowserLogin.owns(this, "life", browserId)
        if (forwardInbox(intent)) { finish(); return }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        val page = LifeWorkspacePage.entries.find { it.name == intent.getStringExtra(PAGE) } ?: LifeWorkspacePage.Today
        val date = intent.getStringExtra(DATE)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val timeline = intent.action == TIMELINE || intent.action == UPCOMING
        setContent { BotTheme {
            val state by journal.state.collectAsStateWithLifecycle()
            WatchLifeBrowseOwner(life) { journal.onForeground() }
            LaunchedEffect(state.accountId, state.subjectId, state.sessionGeneration, state.verifyingOwner) {
                if (!state.verifyingOwner && state.accountId != null) MealPhotoVault.recoverActive(life)
            }
            val homeOwner=Triple(state.accountId,state.subjectId,state.sessionGeneration)
            val jobs = rememberCoroutineScope()
            val launchChild = rememberLifeChildLauncher(this@LifeWorkspaceActivity)
            val target = intent.getStringExtra(GATEWAY_SESSION)
            var selectingCard by remember(homeOwner, target) { mutableStateOf(false) }
            val history = rememberSaveableStateHolder()
            var timelineDate by rememberSaveable { mutableStateOf<String?>(null) }
            var directoryDate by rememberSaveable { mutableStateOf<String?>(null) }
            var directoryOwner by rememberSaveable { mutableStateOf<Triple<String?, String?, Long?>?>(null) }
            val closeEmbedded = { timelineDate = null; directoryDate = null; directoryOwner = null }
            BackHandler(enabled = timelineDate != null || directoryDate != null, onBack = closeEmbedded)
            val snackbar = remember { SnackbarHostState() }
            LaunchedEffect(notice) {
                val message = notice ?: return@LaunchedEffect
                snackbar.showSnackbar(message, withDismissAction = true, duration = SnackbarDuration.Indefinite)
                if (notice == message) notice = null
            }
            Box(Modifier.fillMaxSize()) {
                val selectedTimeline = timelineDate
                val selectedDirectory = directoryDate
                val expectedDirectoryOwner = directoryOwner
                when {
                    timeline || selectedTimeline != null -> key(loginRevision, selectedTimeline) {
                        LifeTimelineScreen(onExit = if (timeline) ::finish else closeEmbedded, onLogin = ::login,
                            initialDate = selectedTimeline?.let(LocalDate::parse) ?: date, open = launchChild,
                            calendar = timeline && intent.getBooleanExtra(CALENDAR, false), upcoming = intent.action == UPCOMING)
                    }
                    selectedDirectory != null && expectedDirectoryOwner != null ->
                        LifeFeatureDirectoryScreen(life, expectedDirectoryOwner, LocalDate.parse(selectedDirectory),
                            closeEmbedded, launchChild)
                    else -> history.SaveableStateProvider("life-workspace") {
                        LifeWorkspaceScreen(
                            initialPage = page, onExit = ::finish, onLogin = ::login, onLogout = { logout(homeOwner) }, model = journal,
                            editHomeLayout = intent.getBooleanExtra(EDIT_LAYOUT, false),
                            shellNavigation = { LifeShellNavigation(this@LifeWorkspaceActivity) },
                            onFeatures = {
                                directoryOwner = homeOwner
                                directoryDate = state.date.toString()
                            },
                            onOpenHome = { section,record ->
                                jobs.launch {
                                    val owner = withContext(Dispatchers.IO) { runCatching { life.sessions.active() }.getOrNull() }
                                    if(owner!=null && homeOwner==Triple(owner.accountId,owner.subjectId,owner.generation)){
                                        val host=this@LifeWorkspaceActivity
                                        val route=if(record!=null)LifeDayDetailActivity.intent(host,owner,record) else when(section){
                                            HomeSection.Capture -> LifeCaptureActivity.intent(host,owner,date=state.date)
                                            HomeSection.Agenda -> LifeFinanceActivity.intent(host,owner,LifeFinanceSection.Occurrences,date=state.date)
                                            HomeSection.Training -> LifeTrainingActivity.intent(host,owner,date=state.date)
                                            HomeSection.Travel -> LifeTravelActivity.intent(host,owner)
                                            HomeSection.TravelMap -> LifeTravelActivity.intent(host,owner).putExtra("mapTab",true)
                                            HomeSection.Scale -> return@launch
                                            HomeSection.Devices -> Intent(host,DeviceSettingsActivity::class.java)
                                            HomeSection.Activity -> LifeHealthInsightsActivity.intent(host,owner,"activity",state.date)
                                            HomeSection.Sleep -> LifeHealthInsightsActivity.intent(host,owner,"sleep",state.date)
                                            HomeSection.Health,HomeSection.Body -> LifeHealthInsightsActivity.intent(host,owner,"body",state.date)
                                            HomeSection.Money -> LifeFinanceActivity.intent(host, owner, date = state.date)
                                            HomeSection.Items,HomeSection.Plans,HomeSection.Library -> {
                                                val collection=when(section){
                                                    HomeSection.Items->LifeCollection.Items;HomeSection.Plans->LifeCollection.Plans
                                                    HomeSection.Library->LifeCollection.Library
                                                    else->LifeCollection.Health
                                                }
                                                LifeCollectionsActivity.intent(host,owner.accountId,owner.subjectId,collection,date=state.date)
                                            }
                                            else -> {
                                                timelineDate = state.date.toString()
                                                return@launch
                                            }
                                        }
                                        launchChild(route)
                                    }
                                }
                            },
                            onOpenSubmission = { id ->
                                val expected = state
                                jobs.launch {
                                    try {
                                        val owner = withContext(Dispatchers.IO) { life.sessions.active() }
                                        check(owner != null && owner.accountId == expected.accountId && owner.subjectId == expected.subjectId &&
                                            owner.generation == expected.sessionGeneration)
                                        val submission = expected.submissions.singleOrNull { it.commandId == id }
                                        val store = AndroidLifeJournalStore(life)
                                        val targetRecord = if (submission?.measurementChange == true && submission.status == JournalStatus.FAILED)
                                            store.rejectedMeasurement(owner, id) else store.committedTarget(owner, id)
                                        when {
                                            targetRecord != null -> launchChild(LifeDayDetailActivity.intent(this@LifeWorkspaceActivity, owner, targetRecord))
                                            // Older visit receipts don't distinguish independent visits from trip members.
                                            submission?.visitChange == true -> launchChild(LifeCollectionsActivity.intent(
                                                this@LifeWorkspaceActivity, owner.accountId, owner.subjectId, LifeCollection.Travel))
                                            else -> notice = "这次提交的回执没有可打开的记录，可从所属分类查看。"
                                        }
                                    } catch (cancel: CancellationException) { throw cancel }
                                    catch (_: Exception) { notice = "暂时无法读取这次提交的回执，请重新核对生活账号。" }
                                }
                            },
                            onWeightSample = { sample ->
                                val original = state
                                jobs.launch {
                                    try {
                                        val session = withContext(Dispatchers.IO) { life.sessions.active() }
                                        check(session != null && session.accountId == original.accountId && session.subjectId == original.subjectId &&
                                            session.generation == original.sessionGeneration)
                                        launchChild(LifeDayDetailActivity.intent(this@LifeWorkspaceActivity, session,
                                            DayRecordTarget("health", "weight_sample", sample.id, null)))
                                    } catch (cancel: CancellationException) { throw cancel }
                                    catch (_: Exception) { notice = "无法打开这次测量，请重新核对生活账号。" }
                                }
                            },
                            onSearch = { state.accountId?.let { launchChild(LifeCollectionsActivity.intent(this@LifeWorkspaceActivity, it, requireNotNull(state.subjectId), LifeCollection.Search)) } },
                            onQuick = { action ->
                                val selected = state
                                jobs.launch {
                                    try {
                                        val owner = withContext(Dispatchers.IO) { life.sessions.active() }
                                        check(owner != null && owner.accountId == selected.accountId && owner.subjectId == selected.subjectId && owner.generation == selected.sessionGeneration)
                                        val host = this@LifeWorkspaceActivity
                                        val route = when (action) {
                                            LifeQuickAction.Directory -> LifeProjectDirectoryActivity.intent(host,owner)
                                            LifeQuickAction.Finance -> LifeFinanceActivity.intent(host,owner,date = selected.date)
                                            LifeQuickAction.Assistant -> LifeAssistantActivity.intent(host,owner)
                                            LifeQuickAction.Capture -> LifeCaptureActivity.intent(host,owner)
                                            LifeQuickAction.Dining -> LifeDiningActivity.intent(host,owner,date = selected.date)
                                            LifeQuickAction.Personal -> LifePersonalActivity.intent(host, owner, selected.date)
                                            LifeQuickAction.Import -> LifeImportActivity.intent(host, owner)
                                            LifeQuickAction.Travel -> LifeTravelActivity.intent(host, owner)
                                            LifeQuickAction.Review -> LifeReviewActivity.intent(host, owner, date = selected.date)
                                            LifeQuickAction.Training -> LifeTrainingActivity.intent(host, owner, date = selected.date)
                                            LifeQuickAction.AfterSale -> LifeAfterSaleActivity.intent(host, owner)
                                            LifeQuickAction.Kitchen -> LifeKitchenActivity.intent(host, owner, day = selected.date)
                                            LifeQuickAction.Meal -> LifeMealItemsActivity.intent(host, owner.accountId, owner.subjectId, owner.generation, selected.date)
                                            LifeQuickAction.Weight -> LifeDailyEntryActivity.weightIntent(host, owner, selected.date)
                                            LifeQuickAction.MealTemplates -> LifeMealTemplatesActivity.intent(host, owner, selected.date)
                                            LifeQuickAction.Money -> LifeMoneyEntryActivity.intent(host, owner, selected.date)
                                            LifeQuickAction.Purchase -> LifeDailyEntryActivity.intent(host, owner, DailyEntry.Purchase, date = selected.date)
                                            LifeQuickAction.Library -> LifeDailyEntryActivity.intent(host, owner, DailyEntry.Library)
                                            LifeQuickAction.Measurement -> LifeDailyEntryActivity.intent(host, owner, DailyEntry.Measurement, date = selected.date)
                                            LifeQuickAction.Workout -> LifeDailyEntryActivity.intent(host, owner, DailyEntry.Workout, date = selected.date)
                                            LifeQuickAction.Trip -> LifeDailyEntryActivity.intent(host, owner, DailyEntry.Trip, date = selected.date)
                                            LifeQuickAction.Item -> LifeManagedActivity.intent(host, owner, LifeCollection.Items)
                                            LifeQuickAction.Project -> LifeManagedActivity.intent(host, owner, LifeCollection.Plans)
                                            LifeQuickAction.Refund -> LifeCollectionsActivity.intent(host, owner.accountId, owner.subjectId, LifeCollection.Money, selectExpense = true, date = selected.date)
                                            LifeQuickAction.Visit -> LifeDailyEntryActivity.intent(host, owner, DailyEntry.Visit, date = selected.date)
                                        }
                                        launchChild(route)
                                    } catch (cancel: CancellationException) { throw cancel }
                                    catch (_: Exception) { notice = "无法打开该记录入口，请重新核对生活账号。" }
                                }
                            },
                            onCollections = { state.accountId?.let { launchChild(LifeCollectionsActivity.intent(this@LifeWorkspaceActivity, it, requireNotNull(state.subjectId))) } },
                            onInbox = { launchChild(Intent(this@LifeWorkspaceActivity, LifeInboxActivity::class.java)
                                .putExtra(LifeInboxActivity.OWNER, state.accountId).putExtra("com.shadow.life.NOTIFICATION_SUBJECT", state.subjectId)) },
                            onDevices = { startActivity(Intent(this@LifeWorkspaceActivity, DeviceSettingsActivity::class.java)) },
                            initialDate = date, initialMealId = intent.getStringExtra(MEAL), initialAccountId = intent.getStringExtra(OWNER),
                            initialSubjectId = intent.getStringExtra(SUBJECT),
                            onTimeline = { day -> timelineDate = day.toString() },
                            datedWeightTrend = intent.getStringArrayListExtra(CARD_FEATURES)?.contains(com.shadow.bot.DATED_WEIGHT_TREND)==true,
                            onDiscuss = target?.takeIf { callingActivity?.packageName == packageName }?.let { gateway -> { ref, _ ->
                                if (!selectingCard) {
                                    selectingCard = true
                                    notice = "正在核对生活记录来源…"
                                    jobs.launch {
                                        try {
                                            val owner = withContext(Dispatchers.IO) { life.sessions.active() }
                                            check(owner != null && homeOwner == Triple(owner.accountId, owner.subjectId, owner.generation)) {
                                                "生活账号已切换，请从当前账号重新打开记录。"
                                            }
                                            returnVerifiedLifeCard(this@LifeWorkspaceActivity, owner, gateway, ref)
                                        } catch (cancel: CancellationException) {
                                            throw cancel
                                        } catch (e: Exception) {
                                            notice = (e as? IllegalStateException)?.message ?: "暂时无法连接助手，请重试。"
                                        } finally {
                                            selectingCard = false
                                        }
                                    }
                                }
                            } },
                        )
                    }
                }
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter)
                    .navigationBarsPadding().imePadding().padding(12.dp))
            }
        } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        forwardInbox(intent)
    }

    private fun forwardInbox(incoming: Intent): Boolean {
        if (!incoming.getBooleanExtra("com.shadow.life.OPEN_INBOX", false)) return false
        startActivity(Intent(this, LifeInboxActivity::class.java)
            .putExtra(LifeInboxActivity.OWNER, incoming.getStringExtra(LifeInboxActivity.OWNER))
            .putExtra("com.shadow.life.NOTIFICATION_SUBJECT", incoming.getStringExtra("com.shadow.life.NOTIFICATION_SUBJECT")))
        return true
    }

    private fun login() {
        if (loginBusy) return
        browserId = java.util.UUID.randomUUID().toString()
        if (!com.shadow.auth.BrowserLogin.begin(this, "life", browserId)) { notice = "请先完成或取消正在进行的统一登录。"; return }
        loginBusy = true
        notice = null
        try {
            auth().loginIntent { request -> runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                if (request == null || !com.shadow.auth.BrowserLogin.owns(this, "life", browserId)) {
                    endBrowser()
                    loginBusy = false
                    notice = "生活账号登录暂不可用，请检查服务配置或连接。"
                } else try { authorization.launch(request) }
                catch (_: Exception) { endBrowser(); loginBusy = false; notice = "无法打开系统登录页面。" }
            } }
        } catch (_: Exception) { endBrowser(); loginBusy = false; notice = "暂时无法读取生活账号，请重试。" }
    }

    private fun logout(expectedOwner: Triple<String?, String?, Long?>) {
        if (logoutBusy) return
        logoutBusy = true
        lifecycleScope.launch {
            try {
                val sessionAuth = auth()
                val active = withContext(Dispatchers.IO) {
                    life.sessions.active()?.takeIf {
                        expectedOwner == Triple(it.accountId, it.subjectId, it.generation)
                    }?.also(sessionAuth::logout)
                }
                if (active == null) {
                    notice = "生活账号已切换，请从当前账号重新操作。"
                    return@launch
                }
                val work = WorkManager.getInstance(this@LifeWorkspaceActivity)
                listOf(SyncScheduler.workName(active.accountId), HealthConnectScheduler.workName(active.accountId),
                    "shadow-samsung-${active.accountId}", "shadow-samsung-now-${active.accountId}").forEach(work::cancelUniqueWork)
                NotificationSyncScheduler.cancel(this@LifeWorkspaceActivity, active.accountId)
                stopService(Intent(this@LifeWorkspaceActivity, ScaleScanService::class.java))
                notice = null
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                notice = "生活账号退出时遇到问题，请重新检查账号状态。"
            } finally {
                logoutBusy = false
                loginRevision++
                journal.onForeground()
            }
        }
    }

    private fun endBrowser() = com.shadow.auth.BrowserLogin.finish(this, "life", browserId)
    override fun onSaveInstanceState(outState: Bundle) { outState.putString("loginOwner", browserId); super.onSaveInstanceState(outState) }
    override fun onDestroy() { if (isFinishing) endBrowser(); loginService?.close(); super.onDestroy() }

    companion object {
        internal const val PAGE = "com.shadow.app.life.PAGE"
        internal const val DATE = "com.shadow.app.life.DATE"
        internal const val OWNER = "com.shadow.app.life.OWNER"
        internal const val SUBJECT = "com.shadow.app.life.SUBJECT"
        private const val MEAL = "com.shadow.app.life.MEAL"
        private const val EDIT_LAYOUT = "com.shadow.app.life.EDIT_LAYOUT"
        internal const val CALENDAR = "com.shadow.app.life.CALENDAR"
        internal const val UPCOMING = "com.shadow.app.life.UPCOMING"
        internal const val TIMELINE = "com.shadow.app.life.TIMELINE"
        internal const val GATEWAY_SESSION = "com.shadow.app.life.GATEWAY_SESSION"
        internal const val CARD_FEATURES = "com.shadow.app.life.CARD_FEATURES"
        internal const val RECORD_CARDS = "com.shadow.app.life.RECORD_CARDS"
        internal const val CARD_PARENT = "com.shadow.app.life.CARD_PARENT"
        internal const val CARD_KIND = "com.shadow.app.life.CARD_KIND"
        internal const val CARD_ID = "com.shadow.app.life.CARD_ID"
        internal const val CARD_SCOPE = "com.shadow.app.life.CARD_SCOPE"

        internal fun intent(context: Context, page: LifeWorkspacePage) =
            Intent(context, LifeWorkspaceActivity::class.java).putExtra(PAGE, page.name)

        internal fun homeLayoutIntent(context: Context, owner: ProductSession) =
            intent(context, LifeWorkspacePage.Today).putExtra(OWNER, owner.accountId).putExtra(SUBJECT, owner.subjectId)
                .putExtra(EDIT_LAYOUT, true)

        internal fun weightIntent(context: Context, owner: ProductSession, through: LocalDate? = null): Intent =
            intent(context, LifeWorkspacePage.Weight).putExtra(OWNER, owner.accountId).putExtra(SUBJECT, owner.subjectId).apply { through?.let { putExtra(DATE,it.toString()) } }

        internal fun mealsOn(context: Context, date: LocalDate, owner: ProductSession): Intent =
            intent(context, LifeWorkspacePage.Meals).putExtra(DATE, date.toString())
                .putExtra(OWNER, owner.accountId).putExtra(SUBJECT, owner.subjectId)

        internal fun mealIntent(context: Context, date: LocalDate, mealId: String, owner: ProductSession): Intent =
            mealsOn(context, date, owner).putExtra(MEAL, mealId)
    }
}
