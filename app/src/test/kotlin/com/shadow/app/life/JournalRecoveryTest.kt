package com.shadow.app.life

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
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
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ShadowApp::class, qualifiers = "w360dp-h740dp-mdpi",
    instrumentedPackages = ["androidx.security.crypto", "com.shadow.life"],
    shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class, JournalTestKeys::class])
class JournalRecoveryTest {
    @get:Rule val compose = createEmptyComposeRule()

    private fun awaitText(value: String) {
        compose.waitUntil(10000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            compose.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()
        }
    }
    @Test fun committedTargets() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val owner = testLifeSession(app, "review-journal")
        val store = AndroidLifeJournalStore(app)
        suspend fun target(cap: String, type: String, source: String, input: JSONObject = JSONObject(), trip: Any? = null): String? {
            val id = journalCommandId(java.util.UUID.randomUUID().toString())
            store.enqueue(owner,id,JournalCommand(cap, input))
            val row = requireNotNull(app.database.commands().command(id))
            val receipt = JSONObject().put("protocol","shadow.execution-result").put("command_id", id)
                .put("capability",cap).put("status","committed").put("execution_id","execution_review")
                .put("resources",JSONArray().put(JSONObject().put("type",type).put("id",source).put("revision",2)))
                .put("actual_values",JSONObject().put(if (type=="visit") "visit_id" else "measurement_id",source).put("revision",2).put("trip_id",trip))
            app.queue.commit(row,receipt.toString())
            val path = store.committedTarget(owner,id)?.path
            return path
        }
        assertNotNull(target("health.record_measurement","health_measurement","health_review"))
        assertNotNull(target("travel.record_visit","visit","visit_review",JSONObject().put("trip_id","trip_sample")))
        assertEquals("/api/health/records/health_review",target("health.correct_measurement","health_measurement","health_review",JSONObject().put("measurement_id","health_review")))
        assertNull(target("travel.correct_visit","visit","visit_review",JSONObject().put("record_id","visit_review")))
        val visitInput = JSONObject().put("record_id", "visit_review")
        assertEquals("/api/travel/trips/trip_sample", target("travel.correct_visit","visit","visit_review",visitInput,"trip_sample"))
        assertEquals("/api/travel/visits/visit_review", target("travel.correct_visit","visit","visit_review",visitInput,JSONObject.NULL))
        assertNull(target("travel.void_visit","visit","visit_review",JSONObject().put("record_id","visit_review")))
        assertNull(target("health.void_measurement","health_measurement","health_review",JSONObject().put("record_id","health_review")))
    }
    @Test fun olderCommitUpdatesCountsOutsideVisibleHistory() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val owner = testLifeSession(app, "review-queue")
        val store = AndroidLifeJournalStore(app)
        val cap = "health.record_measurement"
        val ids=(0..10).map { n ->
            val id = journalCommandId(java.util.UUID.randomUUID().toString())
            app.queue.enqueueCommand(owner,id,cap,JournalCommand(cap,JSONObject()).envelope(id).toString(),10000L+n)
            id
        }
        suspend fun confirm(id:String) {
            val row = requireNotNull(app.database.commands().command(id))
            val receipt = JSONObject().put("protocol","shadow.execution-result").put("command_id", id)
                .put("capability",cap).put("status","committed").put("execution_id","execution_queue")
            app.queue.commit(row,receipt.toString())
        }
        ids.drop(1).forEach{confirm(it)}
        val before = store.submissions(owner).first()
        assertEquals(JournalCounts(10,1,0), store.counts(owner).first())
        confirm(ids.first())
        assertEquals(JournalCounts(11,0,0), store.counts(owner).first())
        val after = store.submissions(owner).first()
        assertEquals("committed", app.database.commands().command(ids.first())!!.state)
        assertEquals(11,before.size)
        assertEquals(10,after.size)
        assertEquals(before.filter{it.status==JournalStatus.COMMITTED}.map{it.commandId}.toSet(),after.map{it.commandId}.toSet())
    }
    @Test fun changedRevisionDuringResumeKeepsDraft() {
        val app=RuntimeEnvironment.getApplication() as ShadowApp
        val rev = java.util.concurrent.atomic.AtomicInteger(2)
        withLifeTestServer({ path ->
            if(path.startsWith("/api/health/records/")) 200 to """{"kind":"measurement","fact":{"id":"measurement_sample","metric":"weight","value":"${61+rev.get()}","unit":"kg","effective":true,"revision":${rev.get()},"time_zone":"Asia/Shanghai","occurred_on":"2026-12-14","can_void":true}}"""
            else 404 to "{}"
        }) { server ->
            val owner = testLifeSession(app, "review-draft").copy(apiBase = server)
            app.sessions.save(owner)
            val target = DayRecordTarget("health","weight_sample","measurement_sample",null)
            ActivityScenario.launch<LifeDayDetailActivity>(LifeDayDetailActivity.intent(app,owner,target)).use { scene ->
                awaitText("更正手动测量")
                compose.waitUntil(5000) { compose.onAllNodes(hasText("更正手动测量") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("更正手动测量").performScrollTo().performClick()
                compose.onNodeWithText("更正原因（必填）").performTextInput("核对后修正")
                compose.onNodeWithText("核对后修正").assertExists()
                scene.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
                rev.incrementAndGet()
                scene.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                awaitText("继续编辑")
                compose.onNodeWithText("继续编辑").performScrollTo().performClick()
                awaitText("更正原因（必填）")
                compose.onNodeWithText("核对后修正").assertExists()
                compose.onNodeWithText("64").assertExists()
            }
        }
    }
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) fun failedNinetyDaysAllowsReturningToThirty() {
        val app=RuntimeEnvironment.getApplication() as ShadowApp
        val day = LocalDate.parse("2026-12-14")
        withLifeTestServer({ path ->
            if(path.startsWith("/api/health/trends") && path.contains("from=${day.minusDays(29)}")) 200 to """{"items":[{"metric_key":"weight","points":[],"coverage":{"truncated":false}}]}"""
            else 503 to "{}"
        }) { server ->
            val owner = testLifeSession(app, "review-health").copy(apiBase = server)
            app.sessions.save(owner)
            ActivityScenario.launch<LifeHealthInsightsActivity>(LifeHealthInsightsActivity.intent(app,owner,"body",day)).use { scene ->
                fun render(filename: String) {
                    compose.waitForIdle()
                    scene.onActivity { host ->
                        val directory = System.getProperty("botScreenshots") ?: return@onActivity
                        val view=host.window.decorView
                        val image=Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                        view.draw(Canvas(image))
                        val dir=File(directory)
                        dir.mkdirs()
                        File(dir,filename).outputStream().use {image.compress(Bitmap.CompressFormat.PNG,100,it)}
                        image.recycle()
                    }
                }
                awaitText("90 天")
                render("health-30.png")
                compose.onNodeWithText("90 天").performClick()
                awaitText("重新读取")
                compose.onNodeWithText("7 天").assertExists()
                compose.onNodeWithText("30 天").assertExists()
                compose.onNodeWithText("90 天").assertExists()
                render("health-90-retry.png")
                compose.onNodeWithText("30 天").performClick()
                awaitText("本期没有可显示的体重记录。")
            }
        }
    }
    @Test fun reminderUpdatesCancelTheMatchingNotification() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val owner = testLifeSession(app,"review-reminder")
        val store = AndroidLifeNoticeStore(app)
        val mgr = app.getSystemService(android.app.NotificationManager::class.java)
        val channel="shadow_life_reminders"
        mgr.createNotificationChannel(android.app.NotificationChannel(channel,"测试提醒",android.app.NotificationManager.IMPORTANCE_DEFAULT))
        for(action in listOf(NoticeAction.Read, NoticeAction.Dismiss, NoticeAction.Snooze)) {
            val id = "notice_review_${action.name.lowercase()}"
            val tag = com.shadow.life.NotificationSyncScheduler.reminderTag(owner.accountId, id)
            mgr.notify(tag,0,android.app.Notification.Builder(app,channel).setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("测试").build())
            assertTrue(mgr.activeNotifications.any { it.tag == tag && it.id==0 })
            val cmd = store.update(owner,id,action)
            assertNotNull(app.database.commands().command(cmd))
            assertFalse(mgr.activeNotifications.any { it.tag == tag && it.id==0 })
        }
    }
    @Test fun revisionUnchangedAfterConflict() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val reads = java.util.concurrent.atomic.AtomicInteger(0)
        withLifeTestServer({ path ->
            if(path.startsWith("/api/health/records/")) {
                reads.incrementAndGet()
                200 to """{"kind":"measurement","fact":{"id":"measurement_sample","metric":"weight","value":"63","unit":"kg","effective":true,"revision":2,"time_zone":"Asia/Shanghai","occurred_on":"2026-12-14","can_void":true}}"""
            } else 404 to "{}"
        }) { server ->
            val owner = testLifeSession(app, "review-conflict").copy(apiBase = server)
            app.sessions.save(owner)
            val target = DayRecordTarget("health","weight_sample","measurement_sample",null)
            ActivityScenario.launch<LifeDayDetailActivity>(LifeDayDetailActivity.intent(app,owner,target)).use {
                awaitText("更正手动测量")
                compose.waitUntil(5000) { compose.onAllNodes(hasText("更正手动测量") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("更正手动测量").performScrollTo().performClick()
                compose.onNodeWithText("备注").performTextInput("新备注")
                compose.onNodeWithText("更正原因（必填）").performTextInput("核对后修正")
                compose.onNodeWithText("保存更正").performScrollTo().performClick()
                runBlocking {
                    val row=AndroidLifeJournalStore(app).submissions(owner).first { it.isNotEmpty() }.single()
                    app.database.commands().setCommandState(row.commandId,"blocked","conflict")
                }
                awaitText("读取最新版本")
                val previous = reads.get()
                compose.onNodeWithText("读取最新版本").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                compose.waitUntil(5000) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)); reads.get()>previous }
                compose.waitForIdle()
                compose.onNodeWithText("读取最新版本").assertExists()
                compose.onNodeWithText("放弃修改").assertExists()
                compose.onNodeWithText("继续编辑").performScrollTo().performClick()
                awaitText("更正原因（必填）")
                compose.onNodeWithText("核对后修正").assertExists()
            }
        }
    }
    @Test fun measurementBoundaries() {
        val target=DayRecordTarget("health","measurement","measurement_sample",null)
        val form=measurementCorrection(target,JSONObject("""{"kind":"measurement","fact":{"id":"measurement_sample","metric":"weight","value":"63.000000","unit":"kg","effective":true,"revision":2,"time_zone":"Asia/Shanghai","occurred_on":"2026-12-14","can_void":true}}"""))
        assertFalse(correctionChanged(false,"63","",form.defaults))
        assertFalse(correctionChanged(true,"  地点 "," ",mapOf("primary" to "地点")))
        assertEquals("62.5", measurementValue("weight","６２。５"))
        assertEquals("0", measurementValue("steps","0"))
        for (candidate in listOf("0","1000000000000000000","1,20")) {
            assertThrows(IllegalArgumentException::class.java) {
                form.command(form.defaults+mapOf("primary" to candidate,"reason" to "核对"))
            }
        }
    }
}
