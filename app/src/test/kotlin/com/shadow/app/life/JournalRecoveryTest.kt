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
                compose.onNodeWithText("测量值（kg）").performTextReplacement("63.000000")
                compose.onNodeWithText("备注").performTextReplacement("晨起")
                compose.onNodeWithText("更正原因（必填）").performTextInput("核对后修正")
                compose.onNodeWithText("收起").performScrollTo().performClick()
                awaitText("展开更正")
                scene.recreate()
                awaitText("展开更正")
                scene.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
                rev.incrementAndGet()
                scene.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                awaitText("继续编辑")
                compose.onNodeWithText("继续编辑").performScrollTo().performClick()
                awaitText("更正原因（必填）")
                compose.onNodeWithText("核对后修正").assertExists()
                compose.onNodeWithText("64").assertExists()
                compose.onNodeWithText("晨起").assertExists()
                compose.onNodeWithText("保存更正").performScrollTo().performClick()
                val row = runBlocking {
                    val entry = kotlinx.coroutines.withTimeout(5000) {
                        AndroidLifeJournalStore(app).submissions(owner).first { it.isNotEmpty() }.single()
                    }
                    requireNotNull(app.database.commands().command(entry.commandId))
                }
                val body = JSONObject(app.queue.commandBody(row)).getJSONObject("input")
                assertEquals(3, body.getInt("expected_revision"))
                assertEquals("64", body.getString("value"))
                assertEquals("晨起", body.getString("note"))
                assertEquals("核对后修正", body.getString("reason"))
            }
        }
    }
    private fun <T : android.app.Activity> ActivityScenario<T>.captureTrend(filename: String) {
        val directory = System.getProperty("botScreenshots")?.let(::File) ?: return
        directory.mkdirs()
        compose.waitForIdle()
        onActivity { host ->
            val view = host.window.decorView
            val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(image))
            File(directory, filename).outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) fun weightHistoryLoadsEveryWindowFromTheScaleEntry() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val day = LocalDate.parse("2026-12-14")
        val ranges = java.util.concurrent.CopyOnWriteArrayList<Int>()
        withLifeTestServer({ path ->
            when {
                path.startsWith("/api/health/trend?metric_key=weight") -> {
                    val period = listOf(7, 30, 90, 1096).single { path.contains("from=${day.minusDays(it - 1L)}&to=$day&limit=1000") }
                    ranges.add(period)
                    val points = JSONArray()
                    if (period != 7) repeat(period) { i ->
                        points.put(JSONObject().put("id", "weight_$i").put("occurred_on", day.minusDays(period - 1L - i))
                            .put("unit", "kg").put("value", (70 + (i % 11) * .1).toString()))
                    }
                    200 to JSONObject().put("metric_key", "weight").put("points", points)
                        .put("coverage", JSONObject().put("truncated", false)).toString()
                }
                path.startsWith("/api/meals?") -> 200 to """{"items":[],"next_cursor":null}"""
                else -> 404 to "{}"
            }
        }) { server ->
            val owner = testLifeSession(app, "scale-period").copy(apiBase = server)
            app.sessions.save(owner)
            ActivityScenario.launch<LifeWorkspaceActivity>(LifeWorkspaceActivity.weightIntent(app, owner, day)).use { scene ->
                fun select(days: Int) {
                    val label = "$days 天"
                    awaitText(label)
                    compose.onNodeWithText(label).performScrollTo().performClick()
                    compose.onNodeWithText(label).assertIsSelected()
                    awaitText("${day.minusDays(days - 1L)} 至 $day")
                }
                awaitText("每日末次测量 · 最近 $day · 30 天有记录")
                select(90)
                awaitText("每日末次测量 · 最近 $day · 90 天有记录")
                compose.onNodeWithText("逐次查看").performScrollTo().assertIsDisplayed()
                scene.captureTrend("scale-90.png")
                compose.onNodeWithText("逐次查看").performClick()
                awaitText("返回概览")
                select(7)
                awaitText("这 7 天内暂无可显示的体重测量。")
                compose.onNodeWithText("返回概览").assertDoesNotExist()
                compose.onNodeWithText("测量明细").assertDoesNotExist()
                select(30)
                awaitText("每日末次测量 · 最近 $day · 30 天有记录")
                compose.waitUntil(5000) { ranges.lastOrNull() == 30 }
                compose.onNodeWithText("逐次查看").assertExists()
                compose.onNodeWithText("更多").performScrollTo().performClick()
                for (name in listOf("半年", "1 年", "2 年", "3 年", "自定义范围")) compose.onNodeWithText(name).assertExists()
                compose.onNodeWithText("3 年").performClick()
                awaitText("每日末次测量 · 最近 $day · 1096 天有记录")
                awaitText("2023-12-15 至 2026-12-14")
                awaitText("季度均值")
                awaitText("26/12/14")
                scene.captureTrend("scale-three-years.png")
                compose.onNodeWithText("3 年").performScrollTo().performClick()
                compose.onNodeWithText("自定义范围").performClick()
                compose.onNodeWithText("共 1096 天，包含起止日期").assertExists()
                compose.onNodeWithText("取消").performClick()
                compose.onNodeWithText("3 年").assertIsSelected()
                assertTrue(ranges.containsAll(listOf(7, 30, 90, 1096)))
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
                awaitText("90 天")
                scene.captureTrend("health-30.png")
                compose.onNodeWithText("90 天").performClick()
                awaitText("重新读取")
                compose.onNodeWithText("7 天").assertExists()
                compose.onNodeWithText("30 天").assertExists()
                compose.onNodeWithText("90 天").assertExists()
                scene.captureTrend("health-90-retry.png")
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
    @Test fun offlineVisitKeepsDraftButRequiresLiveReadBeforeEditingAgain() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val status = java.util.concurrent.atomic.AtomicInteger(200)
        withLifeTestServer({ path ->
            if (path == "/api/travel/visits/visit_sample") status.get() to """
                {"id":"visit_sample","trip_id":null,"can_edit":true,"revision":1,"place_name":"公园",
                 "time_zone":"Asia/Shanghai","occurred_on":"2026-12-14"}
            """ else 404 to "{}"
        }) { server ->
            val owner = testLifeSession(app, "visit-offline").copy(apiBase = server)
            app.sessions.save(owner)
            val target = DayRecordTarget("travel", "visit", "visit_sample", null)
            ActivityScenario.launch<LifeDayDetailActivity>(LifeDayDetailActivity.intent(app, owner, target)).use { scene ->
                awaitText("更正到访")
                compose.onNodeWithText("更正到访").performScrollTo().performClick()
                compose.onNodeWithText("地点名称").performTextReplacement("滨河公园")
                compose.onNodeWithText("更正原因（必填）").performTextInput("补全名称")
                status.set(503)
                scene.recreate()
                awaitText("已保留未提交的修改，联网读取后可继续编辑。")
                compose.onNodeWithText("保存更正").assertDoesNotExist()
                status.set(200)
                compose.onNodeWithText("重新联网读取").performScrollTo().performClick()
                awaitText("滨河公园")
                compose.onNodeWithText("补全名称").assertExists()
                compose.onNodeWithText("保存更正").assertIsEnabled()
                scene.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                compose.onNodeWithText("放弃未保存的更改？").assertExists()
                compose.onNodeWithText("继续编辑").performClick()
                compose.onNodeWithText("收起").performScrollTo().performClick()
                compose.onNodeWithText("放弃修改").performClick()
                compose.onNodeWithText("更正到访").performScrollTo().performClick()
                compose.onNodeWithText("滨河公园").assertDoesNotExist()
                compose.onNodeWithText("补全名称").assertDoesNotExist()
            }
        }
    }

    @Test fun changedMeasurementUnitRequiresReentryOfEditedValue() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val revision = java.util.concurrent.atomic.AtomicInteger(1)
        withLifeTestServer({ path ->
            val rev = revision.get()
            val unit = if (rev == 1) "kg" else "lb"
            if (path.startsWith("/api/health/records/")) 200 to """
                {"kind":"measurement","fact":{"id":"measurement_sample","metric":"weight","value":"63",
                 "unit":"$unit","effective":true,"revision":$rev,"time_zone":"Asia/Shanghai","occurred_on":"2026-12-14"}}
            """ else 404 to "{}"
        }) { server ->
            val owner = testLifeSession(app, "review-unit").copy(apiBase = server)
            app.sessions.save(owner)
            val target = DayRecordTarget("health", "measurement", "measurement_sample", null)
            ActivityScenario.launch<LifeDayDetailActivity>(LifeDayDetailActivity.intent(app, owner, target)).use { scene ->
                awaitText("更正手动测量")
                compose.onNodeWithText("更正手动测量").performScrollTo().performClick()
                compose.onNodeWithText("测量值（kg）").performTextReplacement("62.5")
                compose.onNodeWithText("更正原因（必填）").performTextInput("重测")
                revision.incrementAndGet()
                scene.recreate()
                awaitText("指标或单位已变更，继续编辑后请重新输入测量值。")
                compose.onNodeWithText("继续编辑").performScrollTo().performClick()
                awaitText("测量值（lb）")
                compose.onNodeWithText("62.5").assertDoesNotExist()
                compose.onNodeWithText("重测").assertExists()
                compose.onNodeWithText("保存更正").assertIsNotEnabled()
                compose.onNodeWithText("测量值（lb）").performTextReplacement("137.8")
                compose.onNodeWithText("保存更正").assertIsEnabled()
            }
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
                compose.onNodeWithText("测量值（kg）").performTextReplacement("0")
                compose.onNodeWithText("体重须大于零。").assertExists()
                compose.onNodeWithText("保存更正").assertIsNotEnabled()
                compose.onNodeWithContentDescription("返回").performClick()
                compose.onNodeWithText("放弃未保存的更改？").assertExists()
                compose.onNodeWithText("继续编辑").performClick()
                compose.onNodeWithText("测量值（kg）").performTextReplacement("63")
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
        for (candidate in listOf("0","1000000000000000000","1,20","1e3","1.2345678")) {
            assertFalse(correctionChanged(false, candidate, "新备注", form.defaults))
            assertThrows(IllegalArgumentException::class.java) {
                form.command(form.defaults+mapOf("primary" to candidate,"reason" to "核对"))
            }
        }
    }

    @Test fun missingMeasurementOffersUnsubmittedNoteWithoutAllowingSubmit() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val code = java.util.concurrent.atomic.AtomicInteger(200)
        withLifeTestServer({ path -> if (path.startsWith("/api/health/records/")) code.get() to """
            {"kind":"measurement","fact":{"id":"measurement_sample","metric":"weight","value":"63","unit":"kg","effective":true,"revision":1,"time_zone":"Asia/Shanghai","occurred_on":"2026-12-14"}}
        """ else 404 to "{}" }) { server ->
            val owner = testLifeSession(app, "review-missing").copy(apiBase = server)
            app.sessions.save(owner)
            val intent = LifeDayDetailActivity.intent(app, owner, DayRecordTarget("health", "measurement", "measurement_sample", null))
            ActivityScenario.launch<LifeDayDetailActivity>(intent).use { scene ->
                awaitText("更正手动测量")
                compose.onNodeWithText("更正手动测量").performScrollTo().performClick()
                compose.onNodeWithText("备注").performTextReplacement("补录")
                scene.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
                code.set(404)
                scene.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                awaitText("这条生活记录已不存在。")
                compose.onNodeWithText("保存更正").assertDoesNotExist()
                compose.onNodeWithText("补录").assertExists()
                compose.onNodeWithText("放弃修改").performClick()
                compose.onNodeWithText("补录").assertDoesNotExist()
            }
        }
    }

    @Test fun visitLosingEditRightMakesDraftVisible() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val canEdit = java.util.concurrent.atomic.AtomicBoolean(true)
        withLifeTestServer({ path -> if (path.startsWith("/api/travel/trips/")) 200 to """
            {"trip":{"id":"trip_sample","title":"本地","time_zone":"Asia/Shanghai"},"visits":[{"id":"visit_sample","trip_id":"trip_sample","can_edit":${canEdit.get()},"revision":1,"place_name":"公园","time_zone":"Asia/Shanghai","occurred_on":"2026-12-14"}]}
        """ else 404 to "{}" }) { server ->
            val owner = testLifeSession(app, "review-readonly").copy(apiBase = server)
            app.sessions.save(owner)
            val intent = LifeDayDetailActivity.intent(app, owner, DayRecordTarget("travel", "visit", "visit_sample", "trip_sample"))
            ActivityScenario.launch<LifeDayDetailActivity>(intent).use { scene ->
                awaitText("更正到访")
                compose.onNodeWithText("更正到访").performScrollTo().performClick()
                compose.onNodeWithText("地点名称").performTextReplacement("城市公园")
                canEdit.set(false)
                scene.recreate()
                awaitText("原记录已无法编辑，不能继续提交修改。")
                compose.onNodeWithText("城市公园").assertExists()
                compose.onNodeWithText("保存更正").assertDoesNotExist()
                scene.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                compose.onNodeWithText("放弃未保存的更改？").assertExists()
            }
        }
    }

    @Test fun replaceAfterLastCompletedSetCannotAddBlank() {
        val origin = trainingExerciseDraft(JSONObject().put("id", "pushups").put("unit", "reps").put("equipment", "bodyweight"))
        origin.getJSONArray("sets").getJSONObject(0).put("done", true).put("value", "8")
        val target = JSONObject().put("id", "floor_press").put("unit", "reps").put("equipment", "dumbbell")
        assertThrows(IllegalArgumentException::class.java) { alternativeExercise(JSONArray().put(origin), 0, target) }
    }

    @Test fun revokedLabClearsReadingAndEdit() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val code = java.util.concurrent.atomic.AtomicInteger(200)
        withLifeTestServer({ path -> if (path.startsWith("/api/health/lab-results")) code.get() to """
            {"items":[{"id":"labobs_new","revision":1,"raw_name":"样例指标","tested_on":"2026-12-14","value":"3.25","unit":"mg","report_title":"样例报告","report_revision":1,"page":1,"report_id":"library_test"}]}
        """ else 404 to "{}" }) { server ->
            val owner = testLifeSession(app, "review-lab-screen").copy(apiBase = server)
            app.sessions.save(owner)
            val intent = LifeReviewActivity.intent(app, owner, LifeReviewSection.Labs, "labobs_new")
            ActivityScenario.launch<LifeReviewActivity>(intent).use {
                awaitText("更正这项指标")
                code.set(503)
                compose.onNodeWithContentDescription("刷新记录").performClick()
                awaitText("刷新失败，显示上次读取的内容。")
                compose.onNodeWithText("样例指标").assertExists()
                code.set(403)
                compose.onNodeWithContentDescription("刷新记录").performClick()
                awaitText("当前生活账号无权查看这条记录。")
                compose.onNodeWithText("样例指标").assertDoesNotExist()
                compose.onNodeWithText("更正这项指标").assertDoesNotExist()
            }
        }
    }
}
