package com.shadow.app.life

import android.net.Uri
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

internal data class ReviewPage(val rows: List<JSONObject>, val next: String? = null, val info: JSONObject = JSONObject())
internal class LifeReviewStore(private val app: ShadowApp, private val owner: ProductSession) {
    private suspend fun get(path: String, query: JSONObject? = null) =
        readLifeApi(app,owner,path,query) { it.readLifeJson() }

    suspend fun reports(text: String, cursor: String?): ReviewPage {
        val reply = get(LifeCollection.Library.path(text,cursor))
        return ReviewPage(reply.reviewRows("items").filter { it.optInt("revision") > 0 },reply.reviewText("next_cursor"))
    }

    suspend fun agenda(date: LocalDate, zone: ZoneId): JSONObject {
        val start = reviewMonday(date)
        return get("/api/planning/agenda?from_on=$start&to_on_exclusive=${start.plusWeeks(1)}&time_zone=${Uri.encode(zone.id)}&limit=200")
    }

    suspend fun match(row: JSONObject, period: ReviewPeriod, revision: Int? = null): JSONObject? {
        val result = get(reviewMatchPath(row, period, revision)).reviewRows("items")
        if (result.isEmpty()) return null
        return result.single().also { requireReviewMatch(row, period, revision, it) }
    }

    suspend fun page(section: LifeReviewSection, day: LocalDate, zone: ZoneId, cursor: String? = null,
                     id: String? = null, days: Int = 7, metric: String? = null, unit: String? = null,
                     domain: String? = null, on: String? = null): ReviewPage {
        id?.let(::reviewId)
        val detail = id != null
        val limit = if (detail) 1 else 40
        val offset = cursor?.toIntOrNull()?.also { require(it >= 0) } ?: 0
        val exact = if (detail) "&id=$id" else ""
        val tz = Uri.encode(zone.id)
        val reply = when (section) {
            LifeReviewSection.Reviews -> get(if (detail) "/api/life/reviews?limit=1$exact" else reviewListPath(domain, on, offset))
            LifeReviewSection.Labs -> get("/api/health/lab-results?limit=$limit&offset=$offset$exact" +
                (metric?.takeUnless { detail }?.let { "&raw_name=${Uri.encode(it)}&unit=${Uri.encode(unit.orEmpty())}" } ?: ""))
            LifeReviewSection.Episodes -> get("/api/health/episodes?limit=$limit&offset=$offset$exact")
            LifeReviewSection.Intervals -> {
                val params = if (detail) "&event_id=$id&offset=$offset&history_limit=30" else cursor?.let { "&after_id=${reviewId(it)}" }.orEmpty()
                get("/api/life/interval-events?as_of=$day&limit=$limit$params")
            }
            LifeReviewSection.Weekly -> {
                val monday = reviewMonday(day)
                val key = "wellness.week.$monday"
                val query = JSONObject().put("scenario","health").put("on",day.toString()).put("keys",JSONArray(listOf(key)))
                    .put("include_inactive",true).put("limit",10)
                val reply = get("/api/agent/foundation/intentions",query)
                check(!reply.getBoolean("has_more") && !reply.getJSONObject("truncation").getBoolean("truncated")) { "每周行动读取不完整，请重试。" }
                val matches = reply.reviewRows("items").filter { it.reviewText("key") == key && it.reviewText("scope") == "health" && it.reviewText("kind") == "goal" }
                require(matches.size <= 1)
                return ReviewPage(matches)
            }
            LifeReviewSection.Evening -> get("/api/health/evening-sleep?from=${day.minusDays(13)}&to=$day&time_zone=$tz")
            LifeReviewSection.Recovery -> get("/api/health/morning-window?to=$day&time_zone=$tz")
            LifeReviewSection.Private -> get("/api/health/releases?from=${day.withDayOfMonth(1)}&to=${day.withDayOfMonth(day.lengthOfMonth())}&limit=1000")
            LifeReviewSection.Wellness -> {
                require(days in 1..com.shadow.app.MAX_TREND_DAYS)
                return ReviewPage(emptyList(),info=get("/api/life/wellness-review?to=$day&days=$days"))
            }
        }
        val key = when (section) {
            LifeReviewSection.Intervals -> "events"
            LifeReviewSection.Evening, LifeReviewSection.Recovery -> "days"
            else -> "items"
        }
        val rows = reply.reviewRows(key)
        if (detail) check(rows.size == 1 && rows.first().reviewText("id") == id) { "当前账号已无法查看这条记录。" }
        val next = when {
            section == LifeReviewSection.Intervals && detail -> if (rows.single().optBoolean("more_history")) {
                val count = rows.single().reviewRows("history").size
                check(count > 0) { "当前历史记录未能继续。" }
                (offset + count).toString()
            } else null
            section == LifeReviewSection.Intervals -> reply.reviewText("next")
            else -> reply.reviewText("next_offset")
        }
        if (section == LifeReviewSection.Reviews && next != null) {
            check(next.toInt() > offset) { "复盘列表无法继续翻页，请重新读取。" }
        }
        return ReviewPage(rows,next,reply)
    }
}

internal data class ReviewCommit(val id: String, val revision: Int, val parent: String? = null)
internal fun reviewCommit(edit: ReviewEdit, command: String, input: JSONObject, reply: JSONObject): ReviewCommit {
    require(reply.getString("protocol") == "shadow.execution-result" && reply.getString("capability") == edit.capability &&
        reply.getString("status") == "committed" && reply.getString("command_id") == command)
    val values = reply.getJSONObject("actual_values")
    val ref = reply.reviewRows("resources").single { it.getString("type") == edit.resource }
    if(edit==ReviewEdit.Rest){
        require(values.getString("occurred_on")==input.getString("occurred_on") && values.getBoolean("is_rest")==input.getBoolean("is_rest"))
        val revision=values.getInt("revision")
        require(revision>0 && ref.getInt("revision")==revision)
        return ReviewCommit(reviewId(ref.getString("id")),revision)
    }
    val key = when (edit) { ReviewEdit.Occurrence -> "occurrence_id"; ReviewEdit.Event -> "event_id"; ReviewEdit.Review -> "review_id"; ReviewEdit.Morning -> "record_id"; else -> "id" }
    val id = reviewId(values.getString(key))
    val revision = values.getInt("revision")
    require(revision > 0 && (edit == ReviewEdit.Morning || (ref.getString("id") == id && ref.getInt("revision") == revision)))
    require(input.reviewText(key)?.let { it == id } != false)
    val parent = if (edit == ReviewEdit.Occurrence) reviewId(values.getString("event_id")).also { require(it == input.getString("event_id")) } else null
    return ReviewCommit(id,revision,parent)
}
