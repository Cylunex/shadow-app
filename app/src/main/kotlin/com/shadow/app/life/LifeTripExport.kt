package com.shadow.app.life

import android.net.Uri
import android.util.Xml
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal enum class TripFile(val title: String, val ext: String, val mime: String, val wire: String) {
    Text("文本行程单", "txt", "text/plain", "bundle"),
    Html("离线 HTML 行程单", "html", "text/html", "bundle"),
    Calendar("日历 ICS", "ics", "text/calendar", "ics"),
    Track("轨迹 GPX", "gpx", "application/gpx+xml", "gpx")
}

private fun failExport(): Nothing = error("旅程导出的来源或内容校验失败，请重新打开。")
private val stableTrip = Regex("[a-z][a-z0-9_]{7,127}")

private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

// Life fingerprints the canonical JSON string, including its outer quotes; the selected file gets the raw UTF-8 bytes.
internal fun tripFingerprint(text: String): String {
    val quoted = buildString(text.length + 2) {
        append('"')
        text.forEachIndexed { i, ch ->
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000c' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> {
                    val unmatched = (ch.isHighSurrogate() && text.getOrNull(i + 1)?.isLowSurrogate() != true) ||
                        (ch.isLowSurrogate() && text.getOrNull(i - 1)?.isHighSurrogate() != true)
                    if (ch.code < 32 || unmatched) append("\\u" + ch.code.toString(16).padStart(4,'0')) else append(ch)
                }
            }
        }
        append('"')
    }
    return sha(quoted.toByteArray()).hex()
}

private fun checkedContent(row: JSONObject, id: String, wire: String, mime: String, extension: String): String {
    val value = row.getString("content")
    if (row.getString("format") != wire || row.getString("mime_type") != mime || row.getString("filename") != "$id.$extension" ||
        row.getString("sha256") != tripFingerprint(value)) failExport()
    return value
}

private fun JSONObject.rows(key: String) = getJSONArray(key).let { list -> (0 until list.length()).map(list::getJSONObject) }
private fun JSONObject.value(key: String): String? = if (isNull(key)) null else getString(key).takeIf(String::isNotBlank)

private fun verifiedTrip(id: String, row: JSONObject): JSONObject {
    val wrapper = JSONObject(checkedContent(row,id,"bundle","application/json","json"))
    val bundle = wrapper.getJSONObject("exported_trip")
    if (wrapper.getString("format") != "shadow-life.travel-bundle.v1" || bundle.getJSONObject("trip").getString("id") != id) failExport()
    for (key in listOf("day_plans","reservations","segments","visits","tracks","plan_versions")) {
        if (bundle.rows(key).any { it.getString("trip_id") != id }) failExport()
    }
    return bundle
}

private fun itinerary(bundle: JSONObject): String {
    val trip = bundle.getJSONObject("trip")
    val zone = ZoneId.of(trip.getString("time_zone"))
    fun clock(value: String?) = value?.let { OffsetDateTime.parse(it).atZoneSameInstant(zone).format(DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")) }
    fun interval(row: JSONObject) = listOfNotNull(clock(row.value("starts_at")), clock(row.value("ends_at")))
        .takeIf { it.isNotEmpty() }?.joinToString(" 至 ")
    return buildString {
        appendLine(trip.getString("title"))
        appendLine("${trip.getString("starts_on")} — ${trip.getString("ends_on")}（${zone.id}）")
        trip.value("note")?.let(::appendLine)
        fun section(title: String, rows: List<String>) {
            if (rows.isNotEmpty()) { appendLine(); appendLine(title); rows.forEach(::appendLine) }
        }
        section("每日计划", bundle.rows("day_plans").sortedBy { it.getString("plan_date") }.flatMap { day ->
            listOf(day.getString("plan_date")) + day.rows("items").map { stop ->
                "  " + listOfNotNull(clock(stop.value("starts_at")),stop.getString("title"),stop.value("note")).joinToString(" · ")
            }
        })
        val states = mapOf("pending" to "待确认","waitlisted" to "候补","confirmed" to "已确认","changed" to "已变更","cancelled" to "已取消","refunded" to "已退款")
        section("预订", bundle.rows("reservations").map { row ->
            listOfNotNull(interval(row),row.getString("title"),states[row.getString("state")],
                row.value("service_number"),row.value("origin"),row.value("destination")).joinToString(" · ")
        })
        section("交通路段", bundle.rows("segments").filter { it.isNull("voided_at") }.map { row ->
            listOfNotNull(interval(row),row.getString("origin") + " → " + row.getString("destination"),row.value("note")).joinToString(" · ")
        })
        section("实际到访", bundle.rows("visits").map { row ->
            listOfNotNull(clock(row.value("occurred_at")) ?: row.getString("occurred_on"),row.getString("place_name"),row.value("note")).joinToString(" · ")
        })
    }
}

private fun verifyGpx(xml: String, trip: JSONObject) {
    val tracks = trip.rows("tracks")
    check(tracks.isNotEmpty()) { "当前旅程没有可导出的轨迹。" }
    if (xml.contains("<!DOCTYPE",true) || xml.contains("<!ENTITY",true)) failExport()
    val reader = Xml.newPullParser().apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES,true)
        setInput(StringReader(xml))
    }
    fun tag(type: Int, name: String) {
        if (reader.nextTag() != type || reader.name != name || reader.namespace != "http://www.topografix.com/GPX/1/1") failExport()
    }
    fun start(name: String) = tag(XmlPullParser.START_TAG,name)
    fun end(name: String) = tag(XmlPullParser.END_TAG,name)
    fun text(name: String): String { start(name); return reader.nextText() }
    start("gpx")
    if (reader.getAttributeValue(null,"version") != "1.1") failExport()
    start("metadata")
    if (text("name") != trip.getJSONObject("trip").getString("title")) failExport()
    end("metadata")
    for (track in tracks) {
        start("trk")
        if (text("name") != track.getString("name")) failExport()
        start("trkseg")
        for (point in track.rows("points")) {
            start("trkpt")
            fun coordinate(attribute: String, key: String) {
                val number = reader.getAttributeValue(null,attribute)?.toDoubleOrNull()
                if (number == null || !number.isFinite() || number != point.getDouble(key)) failExport()
            }
            coordinate("lat","latitude")
            coordinate("lon","longitude")
            if (point.has("elevation_m") && text("ele").toDoubleOrNull() != point.getDouble("elevation_m")) failExport()
            if (point.has("recorded_at") && text("time") != point.getString("recorded_at")) failExport()
            end("trkpt")
        }
        end("trkseg"); end("trk")
    }
    end("gpx")
    while (reader.next() != XmlPullParser.END_DOCUMENT) if (!reader.isWhitespace) failExport()
}

internal suspend fun tripExportBytes(id: String, format: TripFile, fetch: suspend (String) -> JSONObject): ByteArray {
    require(stableTrip.matches(id)) { "旅程编号无效。" }
    val root = "/api/travel/trips/$id/export?format="
    val content = when (format) {
        TripFile.Text -> itinerary(verifiedTrip(id, fetch(root + "bundle")))
        TripFile.Html -> {
            val bundle=verifiedTrip(id,fetch(root+"bundle"))
            val workspace=fetch("/api/travel/workspace?trip_id=$id")
            check(workspace.getString("selected_trip_id")==id)
            val checklist=workspace.optJSONObject("checklist")
            if(checklist!=null)check(checklist.getString("trip_id")==id)
            val title=bundle.getJSONObject("trip").getString("title")
            val escapedTitle=android.text.TextUtils.htmlEncode(title)
            val plan=itinerary(bundle).substringAfter('\n')
            val states=mapOf("needed" to "待准备","packed" to "已备好","skipped" to "跳过")
            buildString {
                append("<!doctype html><html lang=zh-CN><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>")
                append("<title>").append(escapedTitle).append("</title><style>body{max-width:48em;margin:auto;padding:1.5em;font:1.05em/1.6 sans-serif}pre{font:inherit;white-space:pre-wrap}h1,h2{line-height:1.25}</style><main><h1>")
                append(escapedTitle).append("</h1><pre>").append(android.text.TextUtils.htmlEncode(plan)).append("</pre>")
                if(checklist!=null){
                    append("<h2>行李清单</h2><ul>")
                    for(item in checklist.rows("items")){
                        val line=listOfNotNull(states.getValue(item.getString("state")),item.getString("title"),item.value("note")).joinToString(" · ")
                        append("<li>").append(android.text.TextUtils.htmlEncode(line)).append("</li>")
                    }
                    append("</ul>")
                }
                append("</main></html>")
            }
        }
        TripFile.Calendar -> checkedContent(fetch(root + "ics"),id,"ics",format.mime,format.ext).also { calendar ->
            val lines = calendar.split("\r\n")
            if (lines.firstOrNull() != "BEGIN:VCALENDAR" || lines.takeLast(2) != listOf("END:VCALENDAR","") ||
                lines.filter { it.startsWith("UID:") } != listOf("UID:$id@shadow-life") ||
                lines.filter { it.startsWith("BEGIN:") } != listOf("BEGIN:VCALENDAR","BEGIN:VEVENT") ||
                lines.filter { it.startsWith("END:") } != listOf("END:VEVENT","END:VCALENDAR") ||
                lines.any { '\n' in it || '\r' in it }) failExport()
        }
        TripFile.Track -> {
            val bundle = verifiedTrip(id, fetch(root + "bundle"))
            checkedContent(fetch(root + "gpx"),id,"gpx",format.mime,format.ext).also { verifyGpx(it,bundle) }
        }
    }
    return content.toByteArray()
}

internal suspend fun writeTripExport(app: ShadowApp, owner: ProductSession, id: String, format: TripFile, target: Uri) =
    withContext(Dispatchers.IO) {
        require(target.scheme == "content") { "请选择文档提供方中的文件。" }
        val payload = tripExportBytes(id,format) { path -> readLifeApi(app,owner,path) { it.readLifeJson(8 * 1024 * 1024) } }
        app.checkLifeAccount(owner)
        val context = currentCoroutineContext()
        val expected = sha(payload)
        app.contentResolver.openOutputStream(target,"wt")?.use { output ->
            var offset = 0
            while (offset < payload.size) {
                context.ensureActive()
                app.checkLifeAccount(owner)
                val count = minOf(65536,payload.size - offset)
                output.write(payload,offset,count)
                offset += count
            }
        } ?: error("无法写入所选文件。")
        val actual = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65536)
        app.contentResolver.openInputStream(target)?.use { input ->
            var total = 0L
            while (true) {
                context.ensureActive()
                app.checkLifeAccount(owner)
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                check(total <= payload.size) { "所选文件写入不完整。" }
                actual.update(buffer,0,n)
            }
            check(total == payload.size.toLong() && expected.contentEquals(actual.digest())) { "所选文件与导出内容不一致。" }
        } ?: error("无法回读所选文件。")
        app.checkLifeAccount(owner)
    }
