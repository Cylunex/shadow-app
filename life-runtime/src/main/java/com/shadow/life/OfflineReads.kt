package com.shadow.life

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONObject

private const val MAX_READS_PER_OWNER = 128
private const val MAX_READ_BYTES = 512 * 1024
private val uncachedPrefixes = listOf("/api/operations", "/api/threads", "/api/runs", "/api/agent",
    "/api/assets", "/api/session", "/api/auth", "/api/commands", "/api/capabilities", "/api/life/assistant-records")

class OfflineReadCache internal constructor(private val preferences: SharedPreferences) {
    internal constructor(context: Context) : this(EncryptedSharedPreferences.create(context, "shadow-life-read-cache",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM))

    private val timestamps by lazy {
        preferences.all.mapValuesTo(mutableMapOf()) { (_, value) ->
            runCatching { JSONObject(value as String).getLong("at") }.getOrDefault(0L)
        }
    }
    class Read internal constructor(internal val owner: String, internal val name: String, internal var cacheable: Boolean) {
        @Volatile var current = true
            internal set
    }
    // Insertion order is the request order. No completed request needs to stay in memory.
    private val inFlight = linkedSetOf<Read>()

    private fun prefix(session: ProductSession) =
        sha256Hex(listOf(session.accountId, session.subjectId, session.apiBase, session.issuer, session.environmentId).joinToString("\u0000")) + "/"

    private fun key(session: ProductSession, path: String, owner: String = prefix(session)) =
        owner + sha256Hex("${session.generation}\u0000$path")

    private fun allowed(path: String) = path.startsWith("/api/") && uncachedPrefixes.none(path::startsWith)

    @Synchronized fun begin(session: ProductSession, path: String): Read {
        val owner = prefix(session)
        return Read(owner, key(session, path, owner), allowed(path)).also(inFlight::add)
    }

    @Synchronized fun finish(read: Read) { inFlight.remove(read) }

    @Synchronized fun writeCurrent(read: Read, body: String) {
        if (!read.current || read !in inFlight || !read.cacheable) return
        val name = read.name
        // Suppress older cache writes, including oversized replies that would erase this entry.
        // Their live results remain valid unless forget/clear independently revoked the read.
        for (prior in inFlight) {
            if (prior === read) break
            if (prior.name == name) prior.cacheable = false
        }
        if (body.length > MAX_READ_BYTES || body.toByteArray().size > MAX_READ_BYTES) {
            erase(name)
            return
        }
        val now = System.currentTimeMillis()
        val evicted = if (name !in timestamps && timestamps.size >= MAX_READS_PER_OWNER) {
            val others = timestamps.entries.filter { it.key.startsWith(read.owner) }
            if (others.size < MAX_READS_PER_OWNER) emptyList()
            else others.sortedBy { it.value }.take(others.size - MAX_READS_PER_OWNER + 1).map { it.key }
        } else emptyList()
        preferences.edit().apply {
            evicted.forEach(::remove)
            putString(name, JSONObject().put("at", now).put("body", body).toString())
        }.apply()
        evicted.forEach(timestamps::remove)
        timestamps[name] = now
    }

    @Synchronized fun read(session: ProductSession, path: String): Pair<String, Long>? {
        if (!allowed(path)) return null
        return try {
            val value = JSONObject(preferences.getString(key(session, path), null) ?: return null)
            val at = value.getLong("at")
            if (System.currentTimeMillis() - at in 0..30L * 24 * 60 * 60 * 1000) value.getString("body") to at else null
        } catch (_: Exception) { null }
    }

    @Synchronized fun forget(session: ProductSession, path: String) {
        val name = key(session, path)
        inFlight.filter { it.name == name }.forEach { it.current = false }
        erase(name)
    }

    private fun erase(name: String) {
        if (preferences.contains(name)) {
            preferences.edit().remove(name).apply()
            timestamps.remove(name)
        }
    }

    @Synchronized fun clear(session: ProductSession) {
        val prefix = prefix(session)
        inFlight.filter { it.owner == prefix }.forEach { it.current = false }
        val keys = timestamps.keys.filter { it.startsWith(prefix) }
        preferences.edit().apply { keys.forEach(::remove) }.apply()
        keys.forEach(timestamps::remove)
    }
}
