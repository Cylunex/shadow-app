package com.shadow.app.life

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkManager
import com.shadow.app.BotTheme
import com.shadow.app.SecureStateStore
import com.shadow.app.authenticatedApi
import com.shadow.life.ProductSession
import com.shadow.life.NotificationSyncScheduler
import com.shadow.life.OidcSessions
import com.shadow.life.ScaleScanService
import com.shadow.life.ShadowApp
import com.shadow.life.SyncScheduler
import com.shadow.life.HealthConnectScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate

class LifeWorkspaceActivity : ComponentActivity() {
    private val journal by viewModels<LifeJournalViewModel>()
    private var loginService: OidcSessions? = null
    private var loginBusy by mutableStateOf(false)
    private var notice by mutableStateOf<String?>(null)
    private var loginRevision by mutableIntStateOf(0)
    private val life get() = application as ShadowApp
    private val authorization = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val response = result.data
        if (result.resultCode != RESULT_OK || response == null) {
            loginBusy = false
            notice = "登录已取消。"
        } else try {
            auth().complete(response) { session -> runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                loginBusy = false
                notice = if (session == null) "未能完成生活账号登录，请重试。" else null
                loginRevision++
                journal.onForeground()
                if (session != null) SyncScheduler.schedule(this, session.accountId)
            } }
        } catch (_: Exception) { loginBusy = false; notice = "暂时无法读取登录信息，请重试。" }
    }

    private fun auth() = loginService ?: OidcSessions(this, life.sessions).also { loginService = it }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (forwardInbox(intent)) { finish(); return }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        val page = LifeWorkspacePage.entries.find { it.name == intent.getStringExtra(PAGE) } ?: LifeWorkspacePage.Today
        val date = intent.getStringExtra(DATE)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val timeline = intent.action == TIMELINE
        setContent { BotTheme {
            val state by journal.state.collectAsStateWithLifecycle()
            val target = intent.getStringExtra(GATEWAY_SESSION)
            var scope by remember(state.accountId, state.subjectId, state.verifyingOwner, target, loginRevision) { mutableStateOf<String?>(null) }
            LaunchedEffect(state.accountId, state.subjectId, state.verifyingOwner, target, loginRevision) {
                if (!timeline && !state.verifyingOwner && state.accountId != null && !target.isNullOrEmpty() && callingActivity != null) {
                    scope = try {
                        withContext(Dispatchers.IO) {
                            val owner = life.sessions.active() ?: return@withContext null
                            val store = SecureStateStore(this@LifeWorkspaceActivity)
                            val gateway = store.read().session?.takeIf { it.id == target } ?: return@withContext null
                            val actual = authenticatedApi(this@LifeWorkspaceActivity, store, gateway).lifeSource()
                            actual.takeIf { it == owner.cardScope() && store.read().session?.id == target &&
                                life.sessions.isCurrent(owner.generation, owner.accountId) }
                        }
                    } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { null }
                }
            }
            Column {
                notice?.let { Text(it, Modifier.statusBarsPadding().padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.primary) }
                if (timeline) key(loginRevision) { LifeTimelineScreen(onExit = ::finish, onLogin = ::login, initialDate = date) }
                else LifeWorkspaceScreen(
                    initialPage = page, onExit = ::finish, onLogin = ::login, onLogout = ::logout, model = journal,
                    onCollections = { state.accountId?.let { startActivity(LifeCollectionsActivity.intent(this@LifeWorkspaceActivity, it, requireNotNull(state.subjectId))) } },
                    onInbox = { startActivity(Intent(this@LifeWorkspaceActivity, LifeInboxActivity::class.java)
                        .putExtra(LifeInboxActivity.OWNER, state.accountId).putExtra("com.shadow.life.NOTIFICATION_SUBJECT", state.subjectId)) },
                    onDevices = { startActivity(Intent(this@LifeWorkspaceActivity, DeviceSettingsActivity::class.java)) },
                    initialDate = date, initialMealId = intent.getStringExtra(MEAL), initialAccountId = intent.getStringExtra(OWNER),
                    initialSubjectId = intent.getStringExtra(SUBJECT),
                    onTimeline = { day -> startActivity(Intent(this@LifeWorkspaceActivity, LifeWorkspaceActivity::class.java)
                        .setAction(TIMELINE).putExtra(DATE, day.toString())) },
                    onDiscuss = scope?.let { verified -> { ref, _ ->
                        setResult(RESULT_OK, Intent().putExtra(CARD_KIND, ref.kind).putExtra(CARD_ID, ref.id)
                            .putExtra(CARD_SCOPE, verified).putExtra(GATEWAY_SESSION, target))
                        finish()
                    } },
                )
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
        loginBusy = true
        notice = null
        try {
            auth().loginIntent { request -> runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                if (request == null) {
                    loginBusy = false
                    notice = "生活账号登录暂不可用，请检查服务配置或连接。"
                } else try { authorization.launch(request) }
                catch (_: Exception) { loginBusy = false; notice = "无法打开系统登录页面。" }
            } }
        } catch (_: Exception) { loginBusy = false; notice = "暂时无法读取生活账号，请重试。" }
    }

    private fun logout() {
        try {
            val active = life.sessions.active() ?: return
            auth().logout(active)
            val work = WorkManager.getInstance(this)
            listOf(SyncScheduler.workName(active.accountId), HealthConnectScheduler.workName(active.accountId),
                "shadow-samsung-${active.accountId}", "shadow-samsung-now-${active.accountId}").forEach(work::cancelUniqueWork)
            NotificationSyncScheduler.cancel(this, active.accountId)
            stopService(Intent(this, ScaleScanService::class.java))
            notice = null
        } catch (_: Exception) { notice = "生活账号退出时遇到问题，请重新检查账号状态。" }
        loginRevision++
        journal.onForeground()
    }

    override fun onDestroy() { loginService?.close(); super.onDestroy() }

    companion object {
        internal const val PAGE = "com.shadow.app.life.PAGE"
        internal const val DATE = "com.shadow.app.life.DATE"
        private const val OWNER = "com.shadow.app.life.OWNER"
        private const val SUBJECT = "com.shadow.app.life.SUBJECT"
        private const val MEAL = "com.shadow.app.life.MEAL"
        private const val TIMELINE = "com.shadow.app.life.TIMELINE"
        internal const val GATEWAY_SESSION = "com.shadow.app.life.GATEWAY_SESSION"
        internal const val CARD_KIND = "com.shadow.app.life.CARD_KIND"
        internal const val CARD_ID = "com.shadow.app.life.CARD_ID"
        internal const val CARD_SCOPE = "com.shadow.app.life.CARD_SCOPE"

        internal fun intent(context: Context, page: LifeWorkspacePage) =
            Intent(context, LifeWorkspaceActivity::class.java).putExtra(PAGE, page.name)

        internal fun weightIntent(context: Context, owner: ProductSession): Intent =
            intent(context, LifeWorkspacePage.Weight).putExtra(OWNER, owner.accountId).putExtra(SUBJECT, owner.subjectId)

        internal fun mealIntent(context: Context, date: LocalDate, mealId: String, owner: ProductSession): Intent =
            intent(context, LifeWorkspacePage.Meals).putExtra(MEAL, mealId)
                .putExtra(DATE, date.toString()).putExtra(OWNER, owner.accountId).putExtra(SUBJECT, owner.subjectId)
    }
}
