package com.shadow.app.life

import androidx.compose.runtime.*
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.flow.catch

internal data class JournalChanges(val revision: Int = 0, val queued: Int = 0, val failed: Int = 0)

@Composable internal fun rememberJournalChanges(app: ShadowApp?, owner: ProductSession?): JournalChanges {
    var changes by remember(app, owner) { mutableStateOf(JournalChanges()) }
    LaunchedEffect(app, owner) {
        if (app == null || owner == null) return@LaunchedEffect
        var previous: Set<String>? = null
        AndroidLifeJournalStore(app).submissions(owner).catch { return@catch }.collect { items ->
            val committed = items.filter { it.status == JournalStatus.COMMITTED }.mapTo(mutableSetOf()) { it.commandId }
            val revision = if (previous != null && committed != previous) changes.revision + 1 else changes.revision
            previous = committed
            changes = JournalChanges(revision, items.count { it.status == JournalStatus.QUEUED },
                items.count { it.status == JournalStatus.FAILED })
        }
    }
    return changes
}
