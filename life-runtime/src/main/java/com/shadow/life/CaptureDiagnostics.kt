package com.shadow.life

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import org.json.JSONObject

data class CaptureReading(
    val attempted: Long = 0, val read: Long = 0, val received: Long = 0,
    val count: Int? = null, val issue: String? = null, val backfillDays: Int? = null,
    val backfillAt: Long = 0,
)

internal fun JSONObject.containsWeight(): Boolean {
    val items = optJSONArray("observations") ?: return false
    return (0 until items.length()).any { items.optJSONObject(it)?.optString("metric_key") == "weight" }
}

// Never credit a cursor advance, tombstone or another vital as a weight/sleep receipt.
internal fun healthSampleType(input: JSONObject): String? {
    val type = input.optString("record_type")
    if (type !in setOf("body", "sleep", "workout")) return null
    val records = input.optJSONArray("records")
    val sample = (0 until (records?.length() ?: 1)).any { i ->
        val row = if (records == null) input else records.optJSONObject(i) ?: return@any false
        val payload = row.optJSONObject("payload") ?: return@any false
        row.optString("change_kind") == "upsert" && (type != "body" || payload.containsWeight())
    }
    return type.takeIf { sample }
}

// Small encrypted metadata only. The durable upload queue remains the source of truth.
class CaptureDiagnostics(context: Context) {
    private val prefs = EncryptedStorage.preferences(context, "shadow-life-capture-status")
    private fun key(owner: ProductSession, source: String) = usageOwnerKey(owner) + ":" + source

    internal fun report(owner: ProductSession, source: String, count: Int? = null,
                        issue: String? = null, days: Int? = null, attempted: Long = System.currentTimeMillis()) {
        runCatching {
            val key = key(owner, source)
            val now = System.currentTimeMillis()
            prefs.edit {
                putLong("$key:attempted", attempted)
                putString("$key:issue", issue.orEmpty())
                putInt("$key:count", count ?: -1)
                if (count != null && count > 0) putLong("$key:read", now)
                if (days != null) putInt("$key:days", days).putLong("$key:backfill", now)
            }
        }
    }

    internal fun receipt(owner: ProductSession, body: String) {
        val input = JSONObject(body).getJSONObject("input")
        val type = healthSampleType(input) ?: return
        val key = key(owner, input.getString("source_type") + ":" + type)
        prefs.edit { putLong("$key:received", System.currentTimeMillis()) }
    }

    fun observe(owner: ProductSession, source: String): Flow<CaptureReading> {
        val key = key(owner, source)
        return callbackFlow {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, k ->
                if (k?.startsWith("$key:") == true) trySend(Unit)
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            trySend(Unit)
            awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }.conflate().map {
            CaptureReading(prefs.getLong("$key:attempted", 0), prefs.getLong("$key:read", 0),
                prefs.getLong("$key:received", 0), prefs.getInt("$key:count", -1).takeIf { it >= 0 },
                prefs.getString("$key:issue", "")?.takeIf { it.isNotBlank() },
                prefs.getInt("$key:days", -1).takeIf { it >= 0 }, prefs.getLong("$key:backfill", 0))
        }.distinctUntilChanged().flowOn(Dispatchers.IO)
    }
}
