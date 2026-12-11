package com.shadow.app.life

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class LifeBrowseSnapshot<T>(val value: T, val cachedAt: Long? = null)

// Used only by browsing surfaces. Receipts, capability checks, binary originals and edit seeds require a live read.
internal suspend fun readLifeBrowseJson(app: ShadowApp, session: ProductSession, path: String,
    allowCached: Boolean = true): LifeBrowseSnapshot<JSONObject> =
    withContext(Dispatchers.IO) {
        app.checkLifeAccount(session)
        val cache = try { app.readCache } catch (_: Exception) { null }
        val read = cache?.begin(session, path)
        try {
            val snapshot = try {
                val value = readLifeApi(app, session, path) { it.readLifeJson() }
                if (read != null) {
                    // A full cache must not turn a successful server read into an error.
                    try { cache.writeCurrent(read, value.toString()) } catch (_: Exception) {}
                }
                LifeBrowseSnapshot(value)
            } catch (unavailable: Exception) {
                if (!allowCached || !unavailable.isTemporaryLifeReadFailure()) throw unavailable
                app.checkLifeAccount(session)
                val (body, at) = cache?.read(session, path) ?: throw unavailable
                LifeBrowseSnapshot(JSONObject(body), at)
            }
            app.checkLifeAccount(session)
            check(read?.current != false) { "生活记录或读取权限已变化，请重新读取。" }
            snapshot
        } finally {
            if (read != null) cache.finish(read)
        }
    }

@Composable internal fun LifeOfflineLabel(cachedAt: Long?) {
    if (cachedAt == null) return
    val time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(cachedAt))
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer) {
        Text("离线副本 · 上次读取 $time", Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodySmall)
    }
}


// A second foreground window can change the account while this activity remains resumed.
@Composable internal fun WatchLifeBrowseOwner(app: ShadowApp, changed: () -> Unit) {
    val notify by rememberUpdatedState(changed)
    LaunchedEffect(app) {
        val sessions = withContext(Dispatchers.IO) { runCatching { app.sessions }.getOrNull() } ?: return@LaunchedEffect
        suspend fun identity() = withContext(Dispatchers.IO) {
            runCatching { sessions.active()?.copy(authStateJson = "", tokenRevision = 0L) }.getOrNull()
        }
        val changes = Channel<Unit>(Channel.CONFLATED)
        val unregister = sessions.onSessionChange { changes.trySend(Unit) }
        try {
            var previous = identity()
            // An update during the first read may already be reflected in the initial snapshot.
            if (changes.tryReceive().isSuccess) notify()
            for (change in changes) {
                val current = identity()
                if (current != previous) {
                    previous = current
                    notify()
                }
            }
        } finally {
            unregister()
            changes.close()
        }
    }
}
