package com.shadow.app.life

import android.net.Uri
import com.shadow.app.commitChanges
import com.shadow.life.ProductSession
import com.shadow.life.QueueCrypto
import com.shadow.life.ShadowApp
import org.json.JSONObject
import java.security.MessageDigest

internal class TrainingDraftConflict : IllegalStateException("另一页面更新了训练草稿，请重新读取。")

internal class TrainingDraftStore(private val app: ShadowApp) {
    private val preferences = app.getSharedPreferences("shadow_training_drafts",0)
    private val cipher = QueueCrypto()
    private fun key(session: ProductSession, slot: String): String {
        val parts = listOf("strength-v1",session.accountId,session.subjectId,session.apiBase,slot).joinToString("\u0000")
        return MessageDigest.getInstance("SHA-256").digest(parts.toByteArray()).toHexString()
    }
    fun read(session: ProductSession, slot: String): JSONObject? = synchronized(lock) {
        app.checkLifeAccount(session)
        val id = key(session,slot)
        preferences.getString(id,null)?.let { JSONObject(cipher.decryptLocal(session.accountId,session.subjectId,id,it)) }
    }
    fun replace(session: ProductSession, slot: String, before: JSONObject?, after: JSONObject?) = synchronized(lock) {
        val current = read(session,slot)
        if (current?.optString("command") != before?.optString("command") || current?.optLong("version") != before?.optLong("version"))
            throw TrainingDraftConflict()
        val id = key(session,slot)
        check(preferences.commitChanges {
            if (after == null) remove(id) else {
                after.put("version", (before?.optLong("version") ?: 0) + 1)
                putString(id, cipher.encryptLocal(session.accountId, session.subjectId, id, after.toString()))
            }
            if (slot.startsWith("Session/")) {
                val pointer = key(session, "recent-session")
                if (after != null) putString(pointer, cipher.encryptLocal(session.accountId, session.subjectId, pointer, slot))
                else if (recent(session) == slot) remove(pointer)
            }
        }) { "训练草稿未能保存到本机。" }
    }
    fun recent(session: ProductSession): String? = synchronized(lock) {
        app.checkLifeAccount(session)
        val key = key(session,"recent-session")
        preferences.getString(key,null)?.let { cipher.decryptLocal(session.accountId,session.subjectId,key,it) }
    }
    private companion object { val lock = Any() }
}

internal data class TrainingPage(val records: List<JSONObject>, val next: String?)
internal suspend fun trainingPage(app: ShadowApp, owner: ProductSession, kind: String, cursor: String? = null,
                                 query: String = kind): TrainingPage {
    val after = cursor?.let { "&cursor=${Uri.encode(it)}" }.orEmpty()
    return readLifeApi(app,owner,"/api/health?q=${Uri.encode(query)}&limit=50$after") { stream ->
        val data = stream.readLifeJson()
        TrainingPage(data.getJSONArray("items").mealRows().filter { it.getString("kind") == kind },data.mealText("next_cursor"))
    }
}
internal suspend fun readTrainingPlan(app: ShadowApp, owner: ProductSession, id: String): TrainingPlan {
    val exact = try {
        readLifeApi(app,owner,"/api/health?id=${trainingId(id)}&limit=1") { it.readLifeJson() }
    } catch (problem: IllegalStateException) {
        if (!problem.message.orEmpty().contains("HTTP 400")) throw problem
        null
    }
    exact?.getJSONArray("items")?.mealRows()?.singleOrNull { it.optString("kind") == "workout_plan" && it.optString("id") == id }
        ?.let { return TrainingPlan(it) }
    var cursor: String? = null
    val visited = mutableSetOf<String>()
    do {
        val page = trainingPage(app,owner,"workout_plan",cursor,trainingId(id))
        page.records.singleOrNull { it.getString("id") == id }?.let { return TrainingPlan(it) }
        cursor = page.next
        check(cursor == null || visited.add(cursor)) { "计划分页没有继续。" }
    } while (cursor != null)
    error("当前账号未找到这个训练计划。")
}
internal suspend fun readTrainingFact(app: ShadowApp, owner: ProductSession, id: String): JSONObject =
    readLifeApi(app,owner,"/api/health/records/${trainingId(id)}") { trainingFact(id,it.readLifeJson()) }
internal data class TrainingProgression(val records: List<JSONObject>, val status: String, val nextMinutes: Int?)

internal suspend fun readTrainingHistory(app: ShadowApp, owner: ProductSession, plan: String): TrainingProgression =
    readLifeApi(app,owner,"/api/health/workout-progression?plan_id=${trainingId(plan)}") {
        val row = it.readLifeJson().getJSONArray("plans").mealRows().single { row -> row.getString("id") == plan }
        TrainingProgression(row.getJSONArray("evidence").mealRows(), row.optString("status"), row.optInt("next_duration_minutes", -1).takeIf { it >= 0 })
    }
