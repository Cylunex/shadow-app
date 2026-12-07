package com.shadow.app.life

import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.ShadowApp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ShadowApp::class, instrumentedPackages = ["androidx.security.crypto","com.shadow.life"],
    shadows = [TestLifeMasterKeys::class,TestLifeEncryptedPreferences::class,JournalTestKeys::class])
class LifeReservationTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as ShadowApp
    private val trip = "trip_native_travel"
    private val id = "reservation_native_rail"
    private fun response(subject: String, cancelled: Boolean = false): JSONObject {
        val tripRow = JSONObject().put("id",trip).put("time_zone","Europe/Berlin").put("title","合成秋游")
        val rail = JSONObject().put("id",id).put("trip_id",trip).put("reservation_type","rail").put("state",if (cancelled) "cancelled" else "confirmed")
            .put("visibility","private").put("revision",if (cancelled) 3 else 2).put("title","测试铁路")
            .put("confirmation_code","SYNTHETIC-CODE").put("seat","05A").put("fare_entry_id","money_trip_fare").put("source_id","source_ticket")
            .put("starts_at","2026-10-25T00:30:14.123456Z").put("ends_at","2026-10-25T03:40:00Z")
        return JSONObject().put("trip",tripRow).put("members",JSONArray().put(JSONObject().put("member_id",subject).put("role","owner"))).put("reservations",JSONArray().put(rail))
    }
    @Test fun usesPrivateTripLocalTimeAndKeepsUntouchedSubminutePrecisionDuringDstOverlap() {
        val data = response("owner")
        val create = ReservationRecord.read(trip,null,data,"owner")
        val form = create.form().put("title","住宿").put("reservation_type","hotel").put("starts_at","2026-10-25 02:30")
        assertEquals("private",form.getString("visibility"))
        assertThrows(IllegalArgumentException::class.java) { create.command(form) }
        assertThrows(IllegalArgumentException::class.java) { create.command(form.put("starts_at","2026-03-29 02:30")) }
        val added = create.command(form.put("starts_at","2026-10-25T02:30:00+01:00").put("hasFare",true)
            .put("fare","128.50").put("fareDate","2026-10-20"))
        assertEquals("travel.add_reservation",added.capability)
        assertEquals("2026-10-25T01:30:00.000000Z",added.input.getString("starts_at"))
        assertEquals("Europe/Berlin",added.input.getJSONObject("fare").getString("time_zone"))
        val record = ReservationRecord.read(trip,id,data,"owner")
        val corrected = record.command(record.form().put("state","cancelled"))
        assertEquals("travel.correct_reservation",corrected.capability)
        assertEquals(id, corrected.input.getString("reservation_id"))
        assertEquals(2, corrected.input.getInt("expected_revision"))
        assertEquals("2026-10-25T00:30:14.123456Z",corrected.input.getString("starts_at"))
        assertEquals("SYNTHETIC-CODE",corrected.input.getString("confirmation_code"))
        assertEquals("05A",corrected.input.getString("seat"))
        assertFalse(corrected.input.has("fare"))
        assertFalse(corrected.input.has("source"))
    }
    @Test fun onlyEditableTripOwnersWithCompleteRowsCanReplaceReservationFields() {
        val data = response("owner")
        assertFalse(ReservationRecord.read(trip,null,data,"reader").canEdit)
        data.put("members",JSONArray().put(JSONObject().put("member_id","editor").put("role","editor")))
        val row = data.getJSONArray("reservations").getJSONObject(0)
        row.remove("confirmation_code"); row.remove("seat")
        val companion = ReservationRecord.read(trip,id,data,"editor")
        assertFalse(companion.canEdit)
        assertThrows(IllegalArgumentException::class.java) { companion.command(companion.form().put("state","cancelled")) }
        assertThrows(IllegalStateException::class.java) { ReservationRecord.read("trip_wrong_trip",id,data,"owner") }
        assertThrows(IllegalStateException::class.java) { ReservationRecord.read(trip,"reservation_wrong_row",data,"owner") }
    }
    @Test fun foreignFarePreservesScaleAndVoidingTargetsOnlyTheReservationRevision() {
        val data = response("owner")
        val create = ReservationRecord.read(trip, null, data, "owner")
        val form = create.form().put("title", "住宿").put("reservation_type", "hotel").put("hasFare", true)
            .put("fareCurrency", "kwd").put("fare", "18.120").put("fareDate", "2026-10-20")
        val fare = create.command(form).input.getJSONObject("fare")
        assertEquals("KWD", fare.getString("currency"))
        assertEquals("18.120", fare.getString("amount"))
        assertEquals(3, fare.getInt("source_scale"))
        assertFalse(fare.has("entry_type"))
        val capability = JSONObject("""{"input_schema":{"properties":{"fare":{"anyOf":[{"properties":{}},{"properties":{"source_scale":{}}}]}}}}""")
        assertTrue(reservationSupportsForeignFare(capability))
        assertFalse(reservationSupportsForeignFare(JSONObject()))
        val record = ReservationRecord.read(trip, id, data, "owner")
        val voided = record.voidCommand(" 重复录入 ")
        assertEquals(VOID_RESERVATION, voided.capability)
        assertEquals(setOf("reservation_id", "expected_revision", "reason"), voided.input.keys().asSequence().toSet())
        assertEquals(2, voided.input.getInt("expected_revision"))
        assertEquals("重复录入", voided.input.getString("reason"))
        assertThrows(IllegalArgumentException::class.java) { record.voidCommand(" ") }
    }
    private fun awaitText(value: String) {
        val deadline = System.nanoTime() + 9_000_000_000L
        do {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            if (compose.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()) return
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)
        fail("找不到 $value " + compose.onRoot().printToString())
    }
    @Test fun cancelRegistrationQueuesOnceAcrossRecreationAndReadsBackTheOriginalId() {
        val cancelled = AtomicBoolean(false)
        val readbackRequested = java.util.concurrent.CountDownLatch(1)
        val allowReadback = java.util.concurrent.CountDownLatch(1)
        val readbacks = java.util.concurrent.atomic.AtomicInteger()
        ServerSocket(0,8,InetAddress.getByName("127.0.0.1")).use { server ->
            val owner = testLifeSession(app,"reservation_owner").copy(apiBase = "http://127.0.0.1:${server.localPort}")
            app.sessions.save(owner)
            val worker = thread(isDaemon = true) {
                while (!server.isClosed) try {
                    server.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader()
                        val path = reader.readLine()?.split(' ')?.getOrNull(1)
                        while (!reader.readLine().isNullOrEmpty()) Unit
                        if (path == "/api/travel/trips/$trip" && cancelled.get()) {
                            readbacks.incrementAndGet()
                            readbackRequested.countDown()
                            allowReadback.await(8, java.util.concurrent.TimeUnit.SECONDS)
                        }
                        val body = if (path == "/api/travel/trips/$trip") response(owner.subjectId,cancelled.get()).toString().toByteArray() else byteArrayOf()
                        val status = if (body.isEmpty()) "404 Not Found" else "200 OK"
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 $status\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(body); flush()
                        }
                    }
                } catch (closed: SocketException) { if (!server.isClosed) throw closed }
            }
            val store = AndroidLifeJournalStore(app)
            ActivityScenario.launch<LifeReservationActivity>(LifeReservationActivity.intent(app,owner,trip,id)).use { scenario ->
                awaitText("测试铁路")
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("登记取消"))
                compose.onNodeWithText("登记取消").performClick()
                scenario.recreate()
                awaitText("状态 · 已取消")
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("保存更改"))
                compose.onNodeWithText("保存更改").performClick()
                awaitText("按原记录重试")
                scenario.recreate()
                awaitText("按原记录重试")
                val row = runBlocking { app.database.commands().command(store.submissions(owner).first().single().commandId)!! }
                val input = JSONObject(app.queue.commandBody(row)).getJSONObject("input")
                assertEquals("cancelled",input.getString("state"))
                assertEquals(id,input.getString("reservation_id"))
                assertEquals(2,input.getInt("expected_revision"))
                assertEquals("05A",input.getString("seat"))
                assertEquals(owner.subjectId,row.subjectId)
                cancelled.set(true)
                val receipt = JSONObject().put("protocol","shadow.execution-result").put("capability","travel.correct_reservation").put("command_id",row.commandId)
                    .put("status","committed").put("actual_values",JSONObject().put("reservation_id",id).put("revision",3))
                    .put("resources",JSONArray().put(JSONObject().put("type","reservation").put("id",id).put("revision",3)))
                runBlocking { app.queue.commit(row,receipt.toString()) }
                val until = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
                while (readbackRequested.count > 0 && System.nanoTime() < until) {
                    shadowOf(Looper.getMainLooper()).idle()
                    Thread.sleep(10)
                }
                assertEquals(0L, readbackRequested.count)
                try {
                    scenario.moveToState(Lifecycle.State.CREATED)
                    scenario.moveToState(Lifecycle.State.RESUMED)
                } finally {
                    allowReadback.countDown()
                }
                awaitText("铁路 · 已取消 · 仅自己可见")
                assertEquals(1, readbacks.get())
                testLifeSession(app,"someone_else")
                scenario.recreate()
                awaitText("生活账号已切换，请从当前账号重新打开。")
                compose.onNodeWithText("测试铁路").assertDoesNotExist()
            }
            server.close()
            worker.join(1000)
        }
    }
}
