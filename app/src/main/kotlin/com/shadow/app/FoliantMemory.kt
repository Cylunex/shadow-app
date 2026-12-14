package com.shadow.app

import com.shadow.bot.ApiFailure
import org.json.JSONObject
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal fun Exception.isTemporaryInvestmentFailure() = when (this) {
    is ApiFailure -> status == 408 || status == 429 || status in 500..599
    is UnknownHostException, is SocketTimeoutException, is SocketException, is NoRouteToHostException -> true
    else -> false
}

internal data class InvestmentScope(val grant: FoliantGrant, val revision: Int)
internal data class HoldingSnapshot(val data: JSONObject, val time: Long) {
    fun stamp() = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
}

// Accessed from the UI thread. Never use snapshots for references, assistant requests or commands.
internal class FoliantMemory {
    private var active: InvestmentScope? = null
    private val pages = mutableMapOf<String, HoldingSnapshot>()

    fun select(scope: InvestmentScope?) {
        if (scope != active) {
            pages.clear()
            active = scope
        }
    }

    fun forget(scope: InvestmentScope, path: String) {
        if (scope == active) pages.remove(path)
    }

    suspend fun read(scope: InvestmentScope, path: String, query: String, verify: suspend () -> Boolean,
                     fetch: FoliantRead): JSONObject {
        if (path !in setOf("portfolio", "funds") || query.isNotEmpty()) return fetch.readActive(path, query)
        val data = try {
            fetch.readActive(path, query)
        } catch (error: Exception) {
            if (error is ApiFailure && error.status in setOf(401, 403, 404, 410)) forget(scope, path)
            if (!error.isTemporaryInvestmentFailure() || active != scope || !verify() || active != scope) throw error
            val saved = pages[path] ?: throw error
            throw OfflineHoldings(saved)
        }
        if (scope == active) pages[path] = HoldingSnapshot(data, System.currentTimeMillis())
        return data
    }
}

internal class OfflineHoldings(val snapshot: HoldingSnapshot) : Exception()
