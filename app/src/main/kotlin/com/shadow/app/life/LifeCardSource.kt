package com.shadow.app.life

import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxWidth
import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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

internal suspend fun returnVerifiedLifeCard(host: ComponentActivity, owner: ProductSession, gateway: String, ref: ResourceRef) {
    val scope = verifiedLifeCardScope(host, owner, gateway)
        ?: error("助手和生活记录的数据来源不同，请核对登录账号。")
    host.setResult(Activity.RESULT_OK, lifeCardResult(ref, scope, gateway))
    host.finish()
}

@Composable
internal fun LifeRecordDiscussion(
    host: ComponentActivity, owner: ProductSession, ref: ResourceRef, label: String = "问助手", fullWidth: Boolean = false,
) {
    val gateway = host.intent.getStringExtra(LifeWorkspaceActivity.GATEWAY_SESSION) ?: return
    if (!host.intent.getBooleanExtra(LifeWorkspaceActivity.RECORD_CARDS, false) || host.callingActivity?.packageName != host.packageName) return
    if (ref.workflowCapability?.let { it !in host.intent.getStringArrayListExtra(LifeWorkspaceActivity.CARD_FEATURES).orEmpty() } == true) return
    val jobs = rememberCoroutineScope()
    var selecting by remember(ref, owner, gateway) { mutableStateOf(false) }
    var message by remember(ref, owner, gateway) { mutableStateOf<String?>(null) }
    androidx.compose.foundation.layout.Column {
        com.shadow.app.AskAssistantButton(if (fullWidth) Modifier.fillMaxWidth() else Modifier,
            label = if (selecting) "正在核对来源…" else label, enabled = !selecting) {
            if (!selecting) {
                selecting = true
                message = null
                jobs.launch {
                    try {
                        returnVerifiedLifeCard(host, owner, gateway, ref)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (e: Exception) {
                        message = (e as? IllegalStateException)?.message ?: "暂时无法连接助手，请重试。"
                    } finally {
                        selecting = false
                    }
                }
            }
        }
        message?.let { Text(it, color = androidx.compose.material3.MaterialTheme.colorScheme.error) }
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
