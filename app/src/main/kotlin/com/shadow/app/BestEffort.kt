package com.shadow.app

import android.util.Log
import kotlinx.coroutines.CancellationException

/** Optional work only. Keep user data, credentials and exception messages out of system logs. */
internal inline fun bestEffort(operation: String, action: () -> Unit) {
    try {
        action()
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (error: Exception) {
        Log.w("Shadow", "$operation failed (${error.javaClass.simpleName})")
    }
}
