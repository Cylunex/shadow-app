package com.shadow.app.life

import android.app.Activity
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import org.junit.Rule
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.ShadowApp
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

// Three signed responses from a fresh PostgreSQL database, retrieved through Life's authenticated HTTP routes.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ShadowApp::class, instrumentedPackages = ["androidx.security.crypto"],
    shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class])
class LifeTripExportTest {
    @get:Rule val compose = createEmptyComposeRule()

    private fun waitLabel(label: String) {
        val deadline = System.nanoTime() + 8_000_000_000L
        do {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            if (compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()) return
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)
        fail("未显示 $label")
    }

    private fun bundle() = JSONObject(requireNotNull(javaClass.getResourceAsStream("/LifeTripExport.json")).bufferedReader().use { it.readText() })
    private fun workspace(id:String)=JSONObject().put("selected_trip_id",id).put("checklist",JSONObject().put("trip_id",id).put("items",
        JSONArray().put(JSONObject().put("title","防雨<&伞").put("state","packed"))))
    private fun read(row: JSONObject, format: TripFile): ByteArray = runBlocking {
        tripExportBytes(row.getString("id"),format) { route -> if(route.startsWith("/api/travel/workspace?"))workspace(row.getString("id")) else row.getJSONObject(route.substringAfterLast('=')) }
    }
    private fun overwrite(row: JSONObject, key: String, value: String) {
        row.getJSONObject(key).put("content",value).put("sha256",tripFingerprint(value))
    }
    @Test fun genuineExportsRetainOnlyTripDataAndVerifyIdsTrackCoordinatesAndCanonicalDigest() {
        val row = bundle()
        val body = read(row,TripFile.Text).decodeToString()
        for (expected in listOf("河畔步道","东站车票","东站 → 西站","合成展馆","2026-11-26 10:00")) assertTrue(body,expected in body)
        assertFalse(body.contains("不属于本旅程的收藏地点"))
        assertFalse(body.contains("EXAMPLE-BOOKING-CODE"))
        val html=read(row,TripFile.Html).decodeToString()
        assertTrue("防雨&lt;&amp;伞" in html);assertFalse("EXAMPLE-BOOKING-CODE" in html);assertTrue("合成展馆" in html)
        for (format in listOf(TripFile.Calendar, TripFile.Track))
            assertEquals(row.getJSONObject(format.wire).getString("content"),read(row,format).decodeToString())

        val different = "trip_testwrong"
        val ics = row.getJSONObject("ics").getString("content")
        overwrite(row,"ics",ics.replace(row.getString("id") + "@shadow-life", "$different@shadow-life"))
        assertThrows(IllegalStateException::class.java) { read(row,TripFile.Calendar) }
        val track = row.getJSONObject("gpx").getString("content")
        overwrite(row,"gpx",track.replace("11.25","11.75"))
        assertThrows(IllegalStateException::class.java) { read(row,TripFile.Track) }
        val envelope = bundle()
        val trip = JSONObject(envelope.getJSONObject("bundle").getString("content"))
        trip.getJSONObject("exported_trip").getJSONArray("reservations").getJSONObject(0).put("trip_id",different)
        overwrite(envelope,"bundle",trip.toString())
        assertThrows(IllegalStateException::class.java) { read(envelope,TripFile.Text) }
        assertThrows(IllegalStateException::class.java) { read(bundle().apply { getJSONObject("ics").put("sha256","0".repeat(64)) },TripFile.Calendar) }
    }

    @Test fun readBackThroughTheSelectedProviderVerifiesEveryByteAndRefusesARevokedOrSwitchedAccount() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val fixture = bundle()
        val id = fixture.getString("id")
        val received = File.createTempFile("trip-export",".test",app.cacheDir)
        val altered = File.createTempFile("trip-export-bad",".test",app.cacheDir).apply { writeText("bad") }
        val corruptRead = AtomicBoolean(false)
        val writes = AtomicInteger()
        val destination = Uri.parse("content://synthetic.travel.document/output")
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                require(uri == destination)
                val writing = mode.contains('w')
                if (writing) writes.incrementAndGet()
                val file = if (!writing && corruptRead.get()) altered else received
                return ParcelFileDescriptor.open(file,ParcelFileDescriptor.parseMode(mode))
            }
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor? = null
            override fun getType(uri: Uri) = "application/octet-stream"
            override fun insert(uri: Uri, values: ContentValues?): Uri? = null
            override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
            override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
        }
        provider.attachInfo(app,android.content.pm.ProviderInfo().apply { authority = destination.authority })
        ShadowContentResolver.registerProviderInternal(requireNotNull(destination.authority),provider)
        val revoked = AtomicBoolean(false)
        ServerSocket(0,8,InetAddress.getByName("127.0.0.1")).use { server ->
            val owner = testLifeSession(app,"export-fixture").copy(apiBase = "http://127.0.0.1:${server.localPort}")
            app.sessions.save(owner)
            val listen = thread(isDaemon = true) {
                while (!server.isClosed) try {
                    server.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader()
                        val path = reader.readLine()?.split(" ")?.getOrNull(1) ?: return@use
                        val headers = generateSequence { reader.readLine() }.takeWhile(String::isNotEmpty).toList()
                        val allowed = !revoked.get() && headers.any { it.equals("Authorization: Bearer sample-token",true) } &&
                            (path.startsWith("/api/travel/trips/$id/export?format=") || path=="/api/travel/workspace?trip_id=$id")
                        val bytes = if (allowed) (if(path.startsWith("/api/travel/workspace?"))workspace(id) else fixture.getJSONObject(path.substringAfterLast('='))).toString().toByteArray() else ByteArray(0)
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 ${if (allowed) "200 OK" else "403 Forbidden"}\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(bytes); flush()
                        }
                    }
                } catch (e: SocketException) { if (!server.isClosed) throw e }
            }
            fun save(format: TripFile) = runBlocking { writeTripExport(app,owner,id,format,destination) }
            try {
                for (format in TripFile.entries) {
                    save(format)
                    assertArrayEquals(read(fixture,format),received.readBytes())
                }
                ActivityScenario.launch<LifeTripExportActivity>(LifeTripExportActivity.intent(app, owner, id)).use { page ->
                    waitLabel("日历 ICS")
                    compose.onNodeWithText("日历 ICS").performClick()
                    page.onActivity { activity ->
                        val launched = shadowOf(activity).nextStartedActivityForResult
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, launched.intent.action)
                        assertTrue(launched.intent.hasCategory(Intent.CATEGORY_OPENABLE))
                        assertEquals("text/calendar", launched.intent.type)
                        assertEquals("$id.ics", launched.intent.getStringExtra(Intent.EXTRA_TITLE))
                        shadowOf(activity).receiveResult(launched.intent, Activity.RESULT_OK, Intent().setData(destination))
                    }
                    waitLabel("已保存并回读核对日历 ICS。")
                    assertArrayEquals(read(fixture,TripFile.Calendar),received.readBytes())
                }
                corruptRead.set(true)
                assertThrows(IllegalStateException::class.java) { save(TripFile.Text) }
                val previous = received.readBytes()
                val count = writes.get()
                revoked.set(true)
                assertThrows(IllegalStateException::class.java) { save(TripFile.Calendar) }
                assertArrayEquals(previous,received.readBytes())
                testLifeSession(app,"other-export-fixture")
                assertThrows(IllegalStateException::class.java) { save(TripFile.Calendar) }
                assertEquals(count,writes.get())
            } finally {
                server.close(); listen.join(1000)
            }
        }
    }
}
