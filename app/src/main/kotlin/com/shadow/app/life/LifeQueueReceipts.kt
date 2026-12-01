package com.shadow.app.life

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** An open form can still need the original receipt to open a result or correct a failed submission. */
internal object LifeQueueReceipts {
    private val lock = Mutex()
    private val readers = mutableMapOf<String, Int>()

    fun <T> observe(ids: Set<String>, upstream: Flow<T>): Flow<T> = flow {
        lock.withLock { ids.forEach { readers[it] = readers.getOrDefault(it, 0) + 1 } }
        try {
            emitAll(upstream)
        } finally {
            withContext(NonCancellable) {
                lock.withLock {
                    for (id in ids) {
                        val remaining = readers.getValue(id) - 1
                        if (remaining == 0) readers.remove(id) else readers[id] = remaining
                    }
                }
            }
        }
    }

    suspend fun <T> duringCleanup(action: suspend (Set<String>) -> T): T = lock.withLock { action(readers.keys.toSet()) }
}
