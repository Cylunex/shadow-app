package com.shadow.app.life

import androidx.compose.runtime.*
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay

internal data class JournalCounts(val committed: Int, val queued: Int, val failed: Int)

internal data class JournalChanges(val revision: Int = 0, val queued: Int = 0, val failed: Int = 0)

@Composable internal fun rememberJournalChanges(app: ShadowApp?, owner: ProductSession?): JournalChanges {
    var changes by remember(app, owner) { mutableStateOf(JournalChanges()) }
    LaunchedEffect(app, owner) {
        if (app == null || owner == null) return@LaunchedEffect
        var previous: Int? = null
        AndroidLifeJournalStore(app).counts(owner).catch { return@catch }.collectLatest { counts ->
            changes = changes.copy(queued = counts.queued, failed = counts.failed)
            if (previous != null && counts.committed != previous) {
                delay(250)
                changes = changes.copy(revision = changes.revision + 1)
            }
            previous = counts.committed
        }
    }
    return changes
}
