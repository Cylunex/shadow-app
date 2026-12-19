package com.shadow.bot

import org.json.JSONObject

enum class ActivityKind(val field: String) { Jobs("jobs"), Research("research"), Compaction("compaction") }
data class WorkActivity(val kind: ActivityKind, val running: Int, val completed: Int, val failed: Int, val interrupted: Int)
data class WorkEvent(
    val at: Long, val kind: String, val label: String, val revision: Int? = null,
    val durationMs: Long? = null, val steps: Int? = null, val files: Int? = null,
    val activity: List<WorkActivity> = emptyList(),
)
data class WorkTimeline(val events: List<WorkEvent> = emptyList(), val truncated: Boolean = false)

private fun JSONObject.nonNegative(key: String): Long? = when (val value = opt(key)) {
    is Int -> value.toLong()
    is Long -> value
    else -> null
}?.takeIf { it >= 0 }

private fun JSONObject.count(key: String) = nonNegative(key)?.takeIf { it <= Int.MAX_VALUE }?.toInt()

// Keep only the public counters. A job or research call is not a separate work result.
internal fun JSONObject?.activityCounts(): List<WorkActivity> = ActivityKind.entries.mapNotNull { kind ->
    val row = this?.optJSONObject(kind.field) ?: return@mapNotNull null
    WorkActivity(kind, row.count("running") ?: 0, row.count("completed") ?: 0,
        row.count("failed") ?: 0, row.count("interrupted") ?: 0).takeUnless {
        it.running == 0 && it.completed == 0 && it.failed == 0 && it.interrupted == 0
    }
}

internal fun JSONObject?.workTimeline(): WorkTimeline {
    val rows = this?.optJSONArray("events") ?: return WorkTimeline()
    val start = maxOf(0, rows.length() - 60)
    val events = (start until rows.length()).mapNotNull { index ->
        val row = rows.optJSONObject(index) ?: return@mapNotNull null
        val at = row.nonNegative("at")?.takeIf { it < 8_640_000_000_000_000L } ?: return@mapNotNull null
        val label = (row.opt("label") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        WorkEvent(at, row.string("kind").take(32), label.take(160), row.count("revision")?.takeIf { it > 0 },
            row.nonNegative("durationMs"), row.count("steps"), row.count("files")?.takeIf { it > 0 },
            row.optJSONObject("activity").activityCounts())
    }
    return WorkTimeline(events, optBoolean("truncated") || start > 0)
}
