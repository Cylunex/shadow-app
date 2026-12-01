package com.shadow.app.life

import android.util.AtomicFile
import com.shadow.life.ProductSession
import com.shadow.life.QueueCrypto
import com.shadow.life.ShadowApp
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Save only the selected trip itinerary, including the coordinates that its stops actually reference. */
internal fun travelOfflineSnapshot(data: TravelData,subject: String): JSONObject {
    val trip = requireNotNull(data.trip)
    check(data.role(subject) == "owner") { "仅可保存自己的旅程离线行程单。" }
    val places = data.rows("day_plans").flatMap { it.travelRows("items") }.mapNotNull { it.travelText("place_id") }.toSet()
    val work = JSONObject().put("as_of",data.workspace.getString("as_of")).put("selected_trip_id",trip.getString("id"))
        .put("places",JSONArray(data.rows("places").filter { it.getString("id") in places })).put("maps",JSONArray())
        .put("trips",JSONArray()).put("tracks",JSONArray(data.rows("tracks"))).put("active_run",JSONObject.NULL)
        .put("checklist",data.workspace.optJSONObject("checklist") ?: JSONObject.NULL)
    for (key in listOf("visits","day_plans","segments")) work.put(key,data.workspace.getJSONArray(key))
    val detail = JSONObject().put("trip",trip).put("members",JSONArray()).put("plan_versions",JSONArray()).put("my_runs",JSONArray())
    for (key in listOf("visits","day_plans","segments")) detail.put(key,work.getJSONArray(key))
    val bookings = data.rows("reservations").map { JSONObject(it.toString()).apply {
        remove("confirmation_code");remove("seat");remove("source_id");remove("fare_entry_id")
    } }
    detail.put("reservations",JSONArray(bookings))
    return JSONObject().put("version",1).put("trip_id",trip.getString("id")).put("workspace",work).put("detail",detail)
}
internal class TravelOffline(private val app: ShadowApp) {
    private val cipher = QueueCrypto()
    private fun hash(parts: List<String>) = MessageDigest.getInstance("SHA-256").digest(JSONArray(parts).toString().toByteArray())
        .joinToString("") { "%02x".format(it) }
    private fun directory(owner: ProductSession) = File(app.noBackupFilesDir,"travel/" + hash(listOf(owner.accountId,owner.subjectId,
        owner.apiBase,owner.environmentId,owner.issuer,owner.generation.toString())))
    private fun slot(trip: String) = hash(listOf("travel-itinerary",travelId(trip)))
    fun save(owner: ProductSession,data: TravelData) = synchronized(lock) {
        app.checkLifeAccount(owner)
        val snapshot = travelOfflineSnapshot(data,owner.subjectId)
        val body = snapshot.toString()
        require(body.toByteArray().size <= 8*1024*1024) { "行程单过大，请使用行程导出。" }
        val id = slot(snapshot.getString("trip_id"))
        val dir = directory(owner).also { it.mkdirs() }
        val file = AtomicFile(File(dir,id))
        val bytes = cipher.encryptLocal(owner.accountId,owner.subjectId,id,body).toByteArray()
        val out = file.startWrite()
        try { out.write(bytes);app.checkLifeAccount(owner);file.finishWrite(out) } catch (error: Exception) { file.failWrite(out);throw error }
    }
    fun remove(owner: ProductSession,trip: String) = synchronized(lock) {
        app.checkLifeAccount(owner);AtomicFile(File(directory(owner),slot(trip))).delete()
    }
    private fun read(owner: ProductSession,id: String): JSONObject {
        app.checkLifeAccount(owner)
        val file = AtomicFile(File(directory(owner),id))
        val bytes = file.readFully()
        require(bytes.size <= 12*1024*1024)
        val snapshot = JSONObject(cipher.decryptLocal(owner.accountId,owner.subjectId,id,bytes.toString(Charsets.UTF_8)))
        check(snapshot.getInt("version") == 1 && slot(snapshot.getString("trip_id")) == id)
        app.checkLifeAccount(owner)
        return snapshot
    }
    fun list(owner: ProductSession): List<Pair<String,String>> = synchronized(lock) {
        app.checkLifeAccount(owner)
        directory(owner).listFiles().orEmpty().filter { it.name.matches(Regex("[a-f0-9]{64}")) }.mapNotNull { f ->
            runCatching { val snapshot = read(owner,f.name);snapshot.getString("trip_id") to snapshot.getJSONObject("detail").getJSONObject("trip").getString("title") }.getOrNull()
        }
    }
    fun open(owner: ProductSession,target: TravelTarget): TravelData = synchronized(lock) {
        val snapshot = read(owner,slot(requireNotNull(target.tripId)))
        travelBase(target,snapshot.getJSONObject("workspace"),snapshot.getJSONObject("detail"),emptySet()).also { data ->
            target.kind?.let { data.exact(it,requireNotNull(target.id)) }
        }
    }
    private companion object { val lock = Any() }
}
