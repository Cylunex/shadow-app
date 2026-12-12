package com.shadow.app.life

import com.shadow.app.recordAmountText
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

private val travelIdPattern = Regex("[a-z][a-z0-9_]{7,127}")
internal fun travelId(value: String) = value.also { require(travelIdPattern.matches(it)) { "旅行记录编号无效。" } }
internal fun JSONObject.travelText(key: String) = if (isNull(key)) null else getString(key).takeIf(String::isNotBlank)
private val domesticHighSpeedService = Regex("""[GDC]\d{1,5}""", RegexOption.IGNORE_CASE)
private const val railFareUnit = """(?:人民[币幣]|港[元圆圓币幣]|美元|[欧歐]元|英[镑鎊]|日[元圆圓]|[韩韓]元|澳[门門][元币幣]|新?[台臺][币幣]|[A-Z]{2}\p{Sc}|[A-Z]{3}(?![A-Za-z])|\p{Sc}|元)"""
private const val railFareSuffix = """(?:（[ \t]*$railFareUnit[ \t]*）|\([ \t]*$railFareUnit[ \t]*\)|$railFareUnit)"""
private val quotedRailFare = Regex("""(?:票[价價]|票面金[额額])[：:\s]*($railFareUnit)?[ \t]*(\d+(?:\.\d+)?)[ \t]*($railFareSuffix)?""")

internal fun railTicketFareText(row: JSONObject): String? {
    val raw = row.travelText("printed_fare") ?: return null
    val amount = raw.toBigDecimalOrNull() ?: return raw
    val evidence = quotedRailFare.findAll(row.travelText("quote").orEmpty()).firstOrNull {
        it.groupValues[2].toBigDecimalOrNull()?.compareTo(amount) == 0
    }
    val prefix = evidence?.groups?.get(1)?.value
    val suffix = evidence?.groups?.get(3)?.value?.trim(' ', '\t', '(', ')', '（', '）')
    val unit = suffix ?: prefix
    if (unit != null) {
        if (unit in setOf("¥", "￥", "元", "人民币", "人民幣", "CNY", "RMB")) return recordAmountText(raw, "CNY")
        val value = recordAmountText(raw, null)
        return if (suffix != null) "$value $suffix" else "$prefix$value"
    }
    val service = row.travelText("service_number").orEmpty()
    return if (domesticHighSpeedService.matches(service)) recordAmountText(raw, "CNY") else raw.decimalText()
}
internal fun JSONObject.travelRows(key: String) = getJSONArray(key).let { list -> List(list.length(),list::getJSONObject) }

internal data class TravelTarget(val tripId: String?, val kind: String? = null, val id: String? = null) {
    init {
        tripId?.let(::travelId); id?.let(::travelId)
        require((kind == null) == (id == null))
        if (kind != null) require(kind in sections && (tripId != null || kind in setOf("place","travel_map")))
    }
    companion object {
        val sections = mapOf("place" to "places","travel_map" to "maps","track" to "tracks","day_plan" to "day_plans",
            "trip_segment" to "segments","reservation" to "reservations","visit" to "visits","diary" to "diary",
            "connection" to "connections","checklist" to "checklist","version" to "plan_versions","run" to "my_runs")
    }
}
internal data class TravelData(val target: TravelTarget, val workspace: JSONObject, val detail: JSONObject?, val caps: Set<String>,
    val extras: Map<String,List<JSONObject>> = emptyMap(), val errors: Map<String,String> = emptyMap(), val precise: JSONObject? = null) {
    val trip get() = detail?.getJSONObject("trip")
    fun rows(section: String): List<JSONObject> {
        if (section == "checklist") return listOfNotNull(workspace.optJSONObject(section))
        extras[section]?.let { return it }
        val source = if (detail?.has(section) == true && section != "visits") detail else workspace
        return if (source.has(section)) source.travelRows(section) else emptyList()
    }
    fun exact(kind: String,id: String): JSONObject = precise?.takeIf { kind == target.kind && it.getString("id") == id } ?: rows(TravelTarget.sections.getValue(kind)).singleOrNull { it.getString("id") == id }
        ?: error("当前可见记录中找不到这个条目。")
    fun day(date: String) = rows("day_plans").singleOrNull { it.getString("plan_date") == date }
    fun role(subject: String) = rows("members").singleOrNull { it.getString("member_id") == subject }?.getString("role")
        ?: rows("trips").singleOrNull { it.getString("id") == target.tripId }?.let { if (it.getBoolean("is_owner")) "owner" else it.travelText("role") }
    val zone: ZoneId get() = trip?.getString("time_zone")?.let(ZoneId::of) ?: ZoneId.systemDefault()
    fun tripDate(value: String): String = LocalDate.parse(value).toString().also { date ->
        trip?.let { require(date >= it.getString("starts_on") && date <= it.getString("ends_on")) { "日期超出旅程范围。" } }
    }
}

internal fun travelBase(target: TravelTarget,work: JSONObject,detail: JSONObject?,caps: Set<String>): TravelData {
    check(work.travelText("selected_trip_id") == target.tripId) { "旅程工作台与请求不一致。" }
    if (target.tripId != null) {
        check(requireNotNull(detail).getJSONObject("trip").getString("id") == target.tripId)
        for (key in listOf("visits","tracks","day_plans","segments")) check(work.travelRows(key).all { it.getString("trip_id") == target.tripId })
        for (key in listOf("visits","reservations","segments","day_plans","plan_versions","my_runs"))
            check(detail.travelRows(key).all { it.getString("trip_id") == target.tripId })
        for (key in listOf("checklist","active_run")) work.optJSONObject(key)?.let { check(it.getString("trip_id") == target.tripId) }
    } else require(detail == null)
    return TravelData(target,work,detail,caps)
}
internal typealias TravelRead = suspend (String) -> JSONObject

internal suspend fun travelLoad(target: TravelTarget,subject: String,fetch: TravelRead): TravelData {
    val catalog = fetch("/api/capabilities")
    check(catalog.getString("subject_id") == subject) { "生活账号已变化。" }
    val caps = catalog.travelRows("capabilities").map { it.getString("name") }.toSet()
    check("travel.workspace" in caps) { "当前账号无权查看旅行工作台。" }
    val trip = target.tripId
    val work = fetch("/api/travel/workspace" + (trip?.let { "?trip_id=$it" } ?: ""))
    var data = travelBase(target,work,trip?.let { fetch("/api/travel/trips/$it") },caps)
    if (trip != null) {
        val result = mutableMapOf<String,List<JSONObject>>()
        val errors = mutableMapOf<String,String>()
        suspend fun section(name: String,cap: String,path: String,validate: (JSONObject)->Boolean = { true }) {
            if (cap !in caps) return
            try { result[name] = fetch(path).travelRows("items").onEach { check(validate(it)) { "返回了其他旅程的记录。" } } }
            catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) { errors[name] = travelError(failure) }
        }
        section("connections","travel.connections","/api/travel/connections?trip_id=$trip") { row -> data.rows("day_plans").any { it.getString("id") == row.getString("day_plan_id") } }
        section("destinations","travel.destinations","/api/travel/destinations?trip_id=$trip")
        section("foreign","money.foreign_entries","/api/money/foreign?trip_id=$trip&limit=100") { it.getString("trip_id") == trip }
        if ("travel.diary" in caps) {
            try {
                val diary = mutableListOf<JSONObject>()
                var offset = 0
                // For a reference, follow real pages until that exact entry is found. The overview uses explicit paging.
                do {
                    val page = fetch("/api/travel/diary?trip_id=$trip&offset=$offset&limit=50")
                    val rows = page.travelRows("items")
                    check(rows.size <= 50)
                    diary.addAll(rows)
                    val next = if (page.isNull("next_offset")) null else page.getInt("next_offset").also { check(it == offset + rows.size && rows.isNotEmpty()) }
                    if (next == null) break
                    if (target.kind != "diary" || "travel.get_record" in caps) { result["diary_next"] = listOf(JSONObject().put("offset",next)); break }
                    if (rows.any { it.getString("id") == target.id }) break
                    offset = next
                } while (true)
                result["diary"] = diary
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) { errors["diary"] = travelError(failure) }
        }
        data = data.copy(extras = result,errors = errors)
    }
    target.kind?.let { kind ->
        if ("travel.get_record" in caps && kind !in setOf("reservation","trip_segment","visit")) {
            val parent = trip?.takeUnless { kind in setOf("place","travel_map") }
            val result = fetch("/api/travel/records/$kind/${target.id}" + (parent?.let { "?trip_id=$it" } ?: ""))
            val row = result.getJSONObject("record")
            check(result.getString("kind") == kind && result.travelText("trip_id") == parent && row.getString("id") == target.id &&
                (!row.has("trip_id") || row.travelText("trip_id") == parent)) { "旅行条目来源不一致。" }
            data = data.copy(precise = row)
        } else data.exact(kind,requireNotNull(target.id))
    }
    return data
}
internal fun travelError(error: Exception) = error.message?.takeIf { it.any { ch -> ch.code > 127 } } ?: "旅行记录暂时不可用，请重新读取。"
internal suspend fun travelFetch(app: ShadowApp,owner: ProductSession,path: String) =
    readLifeApi(app,owner,path) { it.readLifeJson(12*1024*1024) }

internal fun travelDayOf(row: JSONObject,zone: ZoneId): String = row.travelText("occurred_at")?.let {
    Instant.parse(it).atZone(zone).toLocalDate().toString()
} ?: row.getString("occurred_on")

internal fun travelPlaceTags(row:JSONObject):List<String> = row.optJSONArray("tags")?.let { tags->List(tags.length(),tags::getString) }.orEmpty()
internal fun travelPlaceMatches(row:JSONObject,query:String,favorites:Boolean):Boolean {
    if(favorites && !row.optBoolean("favorite"))return false
    val terms=query.trim().split(Regex("""\s+""")).filter(String::isNotEmpty)
    val searchable=(listOfNotNull(row.travelText("name"),row.travelText("address"))+travelPlaceTags(row)).joinToString(" ")
    return terms.all { searchable.contains(it,ignoreCase=true) }
}

internal val TravelData.bagList: JSONObject?
    get() = if (target.kind == "checklist") exact("checklist", requireNotNull(target.id)) else workspace.optJSONObject("checklist")

internal val bagStates = linkedMapOf("needed" to "待准备", "packed" to "已备好", "skipped" to "无需准备")
internal data class BagAdditions(val titles: List<String>, val duplicates: Int, val error: String?)
private val bagSpaces = Regex("""[\s\p{Z}\uFEFF]+""")

internal fun bagAdditions(items: List<JSONObject>, draft: String): BagAdditions {
    fun key(title: String) = java.text.Normalizer.normalize(title, java.text.Normalizer.Form.NFKC)
        .replace(bagSpaces, " ").trim().lowercase(java.util.Locale.ROOT)
    val seen = items.mapTo(mutableSetOf()) { key(it.getString("title")) }
    val additions = mutableListOf<String>()
    var duplicates = 0
    for (line in draft.lineSequence()) {
        val title = line.trim { it.isWhitespace() || it == '\uFEFF' }
        if (title.isEmpty()) continue
        if (seen.add(key(title))) additions += title else duplicates++
    }
    val error = when {
        items.size + additions.size > 200 -> "每趟旅程最多 200 项，请精简后再加入。"
        additions.any { it.length > 200 } -> "每项最多 200 个字符。"
        else -> null
    }
    return BagAdditions(additions, duplicates, error)
}

internal suspend fun reusableBagTitles(data: TravelData, source: String, fetch: TravelRead): List<String> {
    check("travel.workspace" in data.caps && data.target.tripId != null && source != data.target.tripId &&
        data.rows("trips").any { it.getString("id") == source }) { "请选择可见的另一趟旅程。" }
    val workspace = fetch("/api/travel/workspace?trip_id=${travelId(source)}")
    val original = workspace.optJSONObject("checklist") ?: error("所选旅程没有行李清单。")
    check(workspace.travelText("selected_trip_id") == source && original.travelText("trip_id") == source) {
        "清单与所选旅程不一致，请重新读取。"
    }
    val rows = original.travelRows("items")
    check(rows.size <= 200 && rows.all { it.getString("state") in bagStates }) { "原清单格式有误。" }
    return rows.filterNot { it.getString("state") == "skipped" }.map {
        it.getString("title").replace(Regex("[\\r\\n]+"), " ")
    }.also { check(it.isNotEmpty()) { "原清单没有可复用的准备事项。" } }
}
