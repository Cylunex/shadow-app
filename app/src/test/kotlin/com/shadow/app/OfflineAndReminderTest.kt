package com.shadow.app

import android.app.Application
import com.shadow.app.life.DayRecordTarget
import com.shadow.app.life.measurementCorrection
import com.shadow.app.life.visitCorrection
import com.shadow.app.life.voidCommand
import com.shadow.bot.ApiFailure
import com.shadow.life.ProductSession
import com.shadow.life.ReminderPreview
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.net.SocketTimeoutException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OfflineAndReminderTest {
    @Test fun onlyVerifiedHoldingsSurviveTemporaryConnectivityLoss() {
        val cache = FoliantMemory()
        val scope = InvestmentScope(FoliantGrant("owner", "ledger"), 1)
        cache.select(scope)
        val data = JSONObject().put("holdings_count", 2)
        fun load(path: String = "portfolio", verify: Boolean = true, error: Exception? = null) = runBlocking {
            cache.read(scope, path, "", { verify }) { _, _ -> if (error != null) throw error else data }
        }
        load()
        assertThrows(SocketTimeoutException::class.java) { load(verify = false, error = SocketTimeoutException()) }
        assertThrows(SocketTimeoutException::class.java) { load("funds", error = SocketTimeoutException()) }
        assertThrows(javax.net.ssl.SSLException::class.java) { load(error = javax.net.ssl.SSLException("cert")) }
        val cached = assertThrows(OfflineHoldings::class.java) { load(error = ApiFailure(503, "retry")) }
        assertEquals(2, cached.snapshot.data.getInt("holdings_count"))
        assertThrows(ApiFailure::class.java) { load(error = ApiFailure(403, "denied")) }
        assertThrows(SocketTimeoutException::class.java) { load(error = SocketTimeoutException()) }
        load()
        cache.select(scope.copy(revision = 2))
        cache.select(scope)
        assertThrows(SocketTimeoutException::class.java) { load(error = SocketTimeoutException()) }
        load()
        cache.select(scope.copy(grant = FoliantGrant("other", "ledger")))
        assertThrows(SocketTimeoutException::class.java) { load(error = SocketTimeoutException()) }
    }

    @Test fun reminderPreviewsArePrivateByDefaultAndScopedToSubject() {
        val app = RuntimeEnvironment.getApplication()
        val owner = ProductSession("preview-test", "self", "https://life.example.com", "{}")
        val item = JSONObject("""{"kind":"due","title":"测试到期","body":"私密正文"}""")
        assertEquals(ReminderPreview.Hidden, ReminderPreview.read(app, owner))
        assertEquals("有一项生活安排待处理", ReminderPreview.Hidden.text(item))
        assertEquals("到期提醒", ReminderPreview.Category.text(item))
        ReminderPreview.Title.save(app, owner)
        assertEquals("测试到期", ReminderPreview.read(app, owner).text(item))
        assertEquals(ReminderPreview.Hidden, ReminderPreview.read(app, owner.copy(subjectId = "other")))
    }

    @Test fun visitsRequireEditPermissionAndKeepOriginalVersion() {
        val target = DayRecordTarget("travel","visit","visit_test01", null)
        val visit = JSONObject("""{"id":"visit_test01","trip_id":null,"revision":4,"place_name":"公园"}""")
        assertNull(visitCorrection(target, visit))
        val form = requireNotNull(visitCorrection(target, visit.put("can_edit", true)))
        val change = form.command(form.defaults + mapOf("primary" to "湿地公园", "reason" to "名称更正"))
        assertEquals("travel.correct_visit", change.capability)
        assertEquals("湿地公园", change.input.getString("place_name"))
        assertEquals(4, change.input.getInt("expected_revision"))
        assertEquals("travel.void_visit", form.voidCommand("重复").capability)
        assertNull(visitCorrection(target, visit.put("trip_id", "trip_other")))
    }

    @Test fun manualCorrectionsKeepOriginalIdentityTimeAndVersion() {
        val record = JSONObject("""{"kind":"measurement","fact":{"id":"measurement_001","revision":3,
            "metric":"weight","value":"65","unit":"kg","occurred_on":"2026-12-12","time_zone":"Asia/Shanghai",
            "occurred_at":"2026-12-12T01:00:00Z","note":"晨起","effective":true}}""")
        val target = DayRecordTarget("health", "measurement", "measurement_001", null)
        val form = measurementCorrection(target, record)
        val unchanged = runCatching { form.command(form.defaults) }
        org.junit.Assert.assertTrue(unchanged.exceptionOrNull() is IllegalArgumentException)
        val command = form.command(form.defaults + mapOf("primary" to "６５．２", "reason" to "录入错误"))
        assertEquals("health.correct_measurement", command.capability)
        assertEquals(3, command.input.getInt("expected_revision"))
        assertEquals("65.2", command.input.getString("value"))
        assertEquals("晨起", command.input.getString("note"))
        assertEquals("2026-12-12T01:00:00Z", command.input.getString("occurred_at"))
        assertThrows(IllegalArgumentException::class.java) { form.voidCommand("重复") }
        record.getJSONObject("fact").put("can_void", true)
        val void = measurementCorrection(target, record).voidCommand("重复")
        assertEquals("health.void_measurement", void.capability)
        assertEquals(3, void.input.getInt("expected_revision"))
        record.getJSONObject("fact").put("raw_id", "device_raw")
        assertThrows(IllegalStateException::class.java) { measurementCorrection(target, record) }
    }
}
