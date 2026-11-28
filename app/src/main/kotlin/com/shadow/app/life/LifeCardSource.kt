package com.shadow.app.life

import android.content.Intent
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
        }
        if (launch != null) launch(intent, direct) else context.startActivity(intent)
    }
}
