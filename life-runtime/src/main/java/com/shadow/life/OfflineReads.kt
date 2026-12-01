package com.shadow.life

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.MessageDigest
import org.json.JSONObject

class OfflineReadCache internal constructor(context: Context) {
    private val preferences = EncryptedSharedPreferences.create(context, "shadow-life-read-cache",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)

    private val timestamps by lazy {
        preferences.all.mapValuesTo(mutableMapOf()) { (_, value) ->
            runCatching { JSONObject(value as String).getLong("at") }.getOrDefault(0L)
        }
    }
    class Read internal constructor(internal val owner: String, internal val name: String, internal val cacheable: Boolean) {
        @Volatile var current = true
            internal set
    }
    // Only in-flight requests need invalidation markers.
    private val inFlight = mutableSetOf<Read>()

    private fun hash(value: String) = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun prefix(session: ProductSession) =
        hash(listOf(session.accountId, session.subjectId, session.apiBase, session.issuer, session.environmentId).joinToString("\u0000")) + "/"

    private fun key(session: ProductSession, path: String) = prefix(session) + hash("${session.generation}\u0000$path")

    private fun allowed(path: String) = path.startsWith("/api/") && listOf("/api/operations", "/api/threads",
        "/api/runs", "/api/agent", "/api/assets", "/api/session", "/api/auth", "/api/commands",
        "/api/capabilities", "/api/life/assistant-records").none(path::startsWith)

    @Synchronized fun begin(session: ProductSession, path: String): Read =
        Read(prefix(session), key(session, path), allowed(path)).also(inFlight::add)

    @Synchronized fun finish(read: Read) { inFlight.remove(read) }

    @Synchronized fun writeCurrent(read: Read, body: String) {
        if (!read.current || read !in inFlight || !read.cacheable) return
        val name = read.name
        if (body.toByteArray().size > 512 * 1024) {
            erase(name)
            return
        }
        val now = System.currentTimeMillis()
        val prefix = read.owner
        val others = timestamps.entries.filter { it.key != name && it.key.startsWith(prefix) }
        val evicted = others.sortedBy { it.value }.take((others.size - 127).coerceAtLeast(0)).map { it.key }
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
