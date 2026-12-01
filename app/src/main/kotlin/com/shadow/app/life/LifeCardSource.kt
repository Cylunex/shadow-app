package com.shadow.app.life

import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.produceState
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import com.shadow.bot.ResourceRef
import com.shadow.app.SecureStateStore
import com.shadow.app.authenticatedApi
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import android.content.Intent
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import android.os.SystemClock
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.shadow.app.BotViewModel
import com.shadow.app.ScreenState
import com.shadow.life.ProductSession
import org.json.JSONArray
import java.security.MessageDigest

/** Same UTF-8 JSON tuple as the Life source API. Android's optional slash escaping is normalized. */
internal fun ProductSession.cardScope(): String? {
    if (issuer.isBlank() || environmentId.isBlank() || subjectId.isBlank()) return null
    val json = JSONArray(listOf("shadow-life-source-v1", issuer, environmentId, subjectId)).toString().replace("\\/","/")
    return MessageDigest.getInstance("SHA-256").digest(json.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}

@Composable
internal fun rememberLifeLauncher(vm: BotViewModel, state: ScreenState): (LifeWorkspacePage) -> Unit {
    val context = LocalContext.current
    val launch = rememberLifeIntentLauncher(vm, state)
    return { page -> launch(LifeWorkspaceActivity.intent(context, page)) }
}

internal val LocalLifeLaunch = staticCompositionLocalOf<((Intent, Boolean) -> Unit)?> { null }

@Composable
internal fun rememberLifeIntentLauncher(vm: BotViewModel, state: ScreenState, direct: Boolean = false): (Intent) -> Unit {
    val launch = LocalLifeLaunch.current
    val context = LocalContext.current
    return { intent ->
        val bot = state.bot
        if (bot.connected && !bot.needsLogin && !bot.offline && bot.syncIssue == null && !state.connecting &&
            "lifeSource" in bot.capabilities && bot.projectDirectory?.nativeResources == true &&
            (!state.directGateway || "chat" in bot.capabilities)) {
            intent.putExtra(LifeWorkspaceActivity.GATEWAY_SESSION, vm.activeGatewayId)
            intent.putStringArrayListExtra(LIFE_HOST_PROJECTS, ArrayList(bot.projectDirectory?.projects.orEmpty().filter { it.id in com.shadow.app.activeMobileProjects && (it.preview != null || it.weightTrend) }.map { it.id }))
            intent.putStringArrayListExtra(LifeWorkspaceActivity.CARD_FEATURES, ArrayList(bot.capabilities))
            intent.putExtra(LifeWorkspaceActivity.RECORD_CARDS, "lifeRecordCards" in bot.capabilities)
        }
        if (launch != null) launch(intent, direct) else context.startActivity(intent)
    }
}

/** A child may return a reference only along the in-app navigation that selected it. */
@Composable
internal fun rememberLifeChildLauncher(host: ComponentActivity): (Intent) -> Unit {
    val gateway = host.intent.getStringExtra(LifeWorkspaceActivity.GATEWAY_SESSION)
        ?.takeIf { host.callingActivity?.packageName == host.packageName }
    val child = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && gateway != null &&
            data?.getStringExtra(LifeWorkspaceActivity.GATEWAY_SESSION) == gateway) {
            host.setResult(Activity.RESULT_OK, data)
            host.finish()
        }
    }
    return { intent ->
        if (gateway == null) host.startActivity(intent)
        else child.launch(intent.putExtra(LifeWorkspaceActivity.GATEWAY_SESSION, gateway)
            .putStringArrayListExtra(LIFE_HOST_PROJECTS, host.intent.getStringArrayListExtra(LIFE_HOST_PROJECTS))
            .putStringArrayListExtra(LifeWorkspaceActivity.CARD_FEATURES, host.intent.getStringArrayListExtra(LifeWorkspaceActivity.CARD_FEATURES))
            .putExtra(LifeWorkspaceActivity.RECORD_CARDS, host.intent.getBooleanExtra(LifeWorkspaceActivity.RECORD_CARDS, false)))
    }
}

internal fun lifeCardResult(ref: ResourceRef, scope: String, gateway: String): Intent =
    Intent().putExtra(LifeWorkspaceActivity.CARD_KIND, ref.kind).putExtra(LifeWorkspaceActivity.CARD_ID, ref.id)
        .putExtra(LifeWorkspaceActivity.CARD_SCOPE, scope).putExtra(LifeWorkspaceActivity.CARD_PARENT, ref.parentId)
        .putExtra(LifeWorkspaceActivity.GATEWAY_SESSION, gateway)

internal suspend fun verifiedLifeCardScope(host: ComponentActivity, owner: ProductSession, gateway: String): String? =
    withContext(Dispatchers.IO) {
        val app = host.application as ShadowApp
        val store = SecureStateStore(host)
        val session = store.read().session?.takeIf { it.id == gateway } ?: return@withContext null
        val source = authenticatedApi(host, store, session).lifeSource()
        app.checkLifeAccount(owner)
        source.takeIf { it == owner.cardScope() && store.read().session?.id == gateway }
    }

/** Many visible rows share one source check. Selecting a card always checks both sessions again. */
internal class LifeCardAvailability : ViewModel() {
    private var cachedKey: List<Any>? = null
    private var expires = 0L
    private var inFlight: Deferred<String?>? = null

    suspend fun check(host: ComponentActivity, owner: ProductSession, gateway: String): String? {
        val key = listOf(owner.accountId, owner.subjectId, owner.generation, gateway)
        val now = SystemClock.elapsedRealtime()
        val previous = inFlight
        if (cachedKey == key && previous != null && (previous.isActive || now < expires)) return previous.await()
        cachedKey = key
        expires = now + 10_000
        return viewModelScope.async {
            try { verifiedLifeCardScope(host,owner,gateway) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { null }
        }.also { inFlight = it }.await()
    }
}

@Composable
internal fun LifeRecordDiscussion(
    host: ComponentActivity, owner: ProductSession, ref: ResourceRef,
) {
    val gateway = host.intent.getStringExtra(LifeWorkspaceActivity.GATEWAY_SESSION) ?: return
    if (!host.intent.getBooleanExtra(LifeWorkspaceActivity.RECORD_CARDS, false) || host.callingActivity?.packageName != host.packageName) return
    if (ref.workflowCapability?.let { it !in host.intent.getStringArrayListExtra(LifeWorkspaceActivity.CARD_FEATURES).orEmpty() } == true) return
    val availability = remember(host) { ViewModelProvider(host)[LifeCardAvailability::class.java] }
    val jobs = rememberCoroutineScope()
    var selecting by remember(ref,owner,gateway) { mutableStateOf(false) }
    var invalid by remember(ref,owner,gateway) { mutableStateOf(false) }
    val verified by produceState<String?>(null, owner, gateway) {
        value = try { availability.check(host, owner, gateway) }
        catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { null }
    }
    if (invalid) { Text("生活来源已变化，请返回后重新打开。"); return }
    verified?.let { scope ->
        FilledTonalButton(enabled = !selecting,onClick = {
            selecting = true
            jobs.launch {
                try {
                    if (verifiedLifeCardScope(host,owner,gateway)==scope) {
                        host.setResult(Activity.RESULT_OK, lifeCardResult(ref,scope,gateway))
                        host.finish()
                    } else invalid = true
                } catch (cancel: CancellationException) { throw cancel }
                catch (_:Exception) { invalid = true }
                finally { selecting = false }
            }
        }) { Text("发送到对话") }
    }
}

internal fun DayRecordTarget.cardRef(): ResourceRef? {
    if (path == null) return null
    val parent = when (kind) {
        "library_annotation","service_card_use","interval_occurrence","assistant_message", "amount_evidence", "import_candidate", "day_plan", "track", "connection", "diary", "checklist", "version", "run",
        "visit", "reservation", "trip_segment", "owned_item_event", "action_completion", "meal_plan_entry", "shopping_item" -> parentId
        else -> null
    }
    val type = if (kind == "visit" && parent == null) "standalone_visit" else kind
    return runCatching { ResourceRef("life.$type", id, parentId = parent) }.getOrNull()
}
