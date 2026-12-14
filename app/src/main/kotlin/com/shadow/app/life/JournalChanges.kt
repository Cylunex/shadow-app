package com.shadow.app.life

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay

internal data class JournalCounts(val committed: Int, val queued: Int, val failed: Int)

internal data class JournalChanges(val revision: Int = 0, val queued: Int = 0, val failed: Int = 0)

@Composable internal fun rememberJournalChanges(app: ShadowApp?, owner: ProductSession?): JournalChanges {
    var changes by remember(app, owner) { mutableStateOf(JournalChanges()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(app, owner, lifecycle) {
        if (app == null || owner == null) return@LaunchedEffect
        val countsFlow = AndroidLifeJournalStore(app).counts(owner)
        // Each consumer reloads on resume. Start a new baseline instead of refreshing hidden screens.
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var previous: Int? = null
            countsFlow.catch { return@catch }.collectLatest { counts ->
                changes = changes.copy(queued = counts.queued, failed = counts.failed)
                if (previous != null && counts.committed != previous) {
                    delay(250)
                    changes = changes.copy(revision = changes.revision + 1)
                }
                previous = counts.committed
            }
        }
    }
    return changes
}
