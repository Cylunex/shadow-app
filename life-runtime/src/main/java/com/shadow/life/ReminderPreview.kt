package com.shadow.life

import android.content.Context
import org.json.JSONObject
import java.security.MessageDigest

enum class ReminderPreview(val label: String) {
    Hidden("仅提示"), Category("类别"), Title("标题");

    fun text(item: JSONObject): String {
        val generic = "有一项生活安排待处理"
        return when (this) {
            Hidden -> generic
            Category -> when (item.optString("kind")) {
                "due" -> "到期提醒"
                "processing_failed" -> "处理失败提醒"
                "replenishment" -> "补货提醒"
                "reminder" -> "日常提醒"
                else -> generic
            }
            Title -> if (item.isNull("title")) generic else item.optString("title")
                .lineSequence().first().trim().take(100).ifEmpty { generic }
        }
    }

    fun save(context: Context, owner: ProductSession) {
        preferences(context).edit().putString(key(owner), name).apply()
    }

    companion object {
        private fun preferences(context: Context) = context.getSharedPreferences("life-reminder-preview", Context.MODE_PRIVATE)
        private fun key(owner: ProductSession): String {
            val scope = org.json.JSONArray(listOf(owner.apiBase, owner.accountId, owner.subjectId)).toString()
            return MessageDigest.getInstance("SHA-256").digest(scope.toByteArray()).joinToString("") { "%02x".format(it) }
        }
        fun read(context: Context, owner: ProductSession): ReminderPreview {
            val value = preferences(context).getString(key(owner), null)
            return entries.firstOrNull { it.name == value } ?: Hidden
        }
    }
}
