package com.shadow.app.life

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.provider.Settings
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.life.InvestmentScene
import com.shadow.life.InvestmentShake
import com.shadow.life.ShadowApp
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.time.Duration
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-mdpi", application = ShadowApp::class,
    shadows = [TestLifeEncryptedPreferences::class])
class LifeCaptureBrowseTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Volatile private var lastRead = ""

    private fun awaitText(value: String) {
        try {
            ui.waitUntil(15_000) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(24))
                ui.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (timeout: ComposeTimeoutException) {
            val tree = runCatching { ui.onRoot().printToString() }.getOrElse { it.toString() }
            throw AssertionError("未显示 $value；最近一次请求 $lastRead\n$tree", timeout)
        }
    }

    private fun hasItem(key: String) = SemanticsMatcher("列表已加载 $key") {
        (it.config.getOrNull(SemanticsProperties.IndexForKey)?.invoke(key) ?: -1) >= 0
    }

    private fun awaitItem(key: String) {
        ui.waitUntil(15_000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(24))
            ui.onAllNodes(hasItem(key)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun screenshot(scenario: ActivityScenario<LifeCaptureActivity>, name: String) {
        val dir = System.getProperty("botScreenshots")?.let(::File) ?: return
        scenario.onActivity { host ->
            val view = host.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            dir.mkdirs()
            File(dir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun loggedInOwnerCanReachDevicePermissionsOfflineAndRemappingClosesTheSource() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        RuntimeEnvironment.setFontScale(1.6f)
        val owner = testLifeSession(app, "fixture-offline")
        val intent = LifeCaptureActivity.intent(app, owner).putExtra("featureTab", "sources")
        ActivityScenario.launch<LifeCaptureActivity>(intent).use { scenario ->
            awaitText(InvestmentScene.Funds.title)
            screenshot(scenario, "capture-sources-320.png")
            val list = ui.onNode(hasScrollToIndexAction())
            list.performScrollToNode(hasText(InvestmentScene.Funds.title))
            val fundSwitch = ui.onNode(isToggleable() and hasText(InvestmentScene.Funds.title))
            fundSwitch.assertIsOff().performClick()
            assertTrue(InvestmentShake.enabled(app, owner, InvestmentScene.Funds))
            assertFalse(InvestmentShake.enabled(app, owner, InvestmentScene.Watchlist))
            scenario.recreate()
            awaitText(InvestmentScene.Funds.title)
            fundSwitch.assertIsOn().performClick().assertIsOff()
            assertFalse(InvestmentShake.enabled(app, owner, InvestmentScene.Funds))
            list.performScrollToNode(hasText("打开系统无障碍设置"))
            ui.onNodeWithText("打开系统无障碍设置").performClick()
            scenario.onActivity { host ->
                assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, shadowOf(host).nextStartedActivity.action)
            }
            ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("采集权限与设备"))
            ui.onNodeWithText("采集权限与设备").performClick()
            var opened: String? = null
            ui.waitUntil(8_000) {
                scenario.onActivity { host -> opened = shadowOf(host).nextStartedActivity?.component?.className }
                opened != null
            }
            assertEquals(DeviceSettingsActivity::class.java.name, opened)
            testLifeSession(app, "fixture-another-owner")
            awaitText("生活账号已切换，请重新打开采集。")
            ui.onNodeWithText("采集权限与设备").assertDoesNotExist()
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun captureSourcesAndSearchKeepTheSelectedDayAndSecondPageOnReturn() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        RuntimeEnvironment.setFontScale(1.6f)
        val day = LocalDate.of(2026, 11, 30)
        val reads = AtomicInteger()
        val thirdAttempts = AtomicInteger()
        val allowRecordingRead = CountDownLatch(1)
        val recordingPath = "/api/life/capture-records/recording/recording_fixture"
        ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { server ->
            val owner = testLifeSession(app, "fixture-capture").copy(apiBase = "http://127.0.0.1:${server.localPort}")
            app.sessions.save(owner)
            val workspace = JSONObject().put("recordings", JSONArray()).put("image_materials", JSONArray())
                .put("ungrouped_payments", JSONArray().put(JSONObject().put("source_id","screen_123").put("capture_id","source_payment")
                    .put("platform","alipay").put("outcome","unrecorded").put("reason","缺少支付交易号，请打开单笔详情重新采集")))
                .put("rules", JSONArray()).put("orders", JSONArray().put(JSONObject()
                    .put("id","order_fixture").put("platform","jd").put("status","paid").put("external_id","fixture-12")
                    .put("fields", """{"merchant":"街角书店","paid_amount":"32.00"}""")))
            val worker = thread(isDaemon = true) {
                try {
                    while (!server.isClosed) server.accept().use { client ->
                        client.soTimeout = 5_000
                        val input = client.getInputStream().bufferedReader()
                        val request = try { input.readLine() } catch (_: java.io.IOException) { null } ?: return@use
                        val uri = Uri.parse(request.substringAfter(' ').substringBefore(' '))
                        try {
                            input.skipHttpHeaders()
                        } catch (_: java.io.IOException) { return@use }
                        lastRead = uri.toString()
                        var code = 200
                        val response = when (uri.path) {
                            "/api/capabilities" -> JSONObject().put("subject_id", owner.subjectId).put("capabilities", JSONArray(
                                listOf("life.capture_workspace", "life.capture_search", "life.capture_record","life.capture_moments").map { JSONObject().put("name", it) }))
                            "/api/life/capture-workspace" -> workspace
                            "/api/life/activities/activity_second" -> JSONObject()
                                .put("id","activity_second").put("kind","recording").put("device_id", "recording_processor")
                                .put("title","第二段阅读").put("source_id","recording_fixture").put("consumption_record_id","record_fixture")
                                .put("started_at","2026-11-30T01:10:00Z").put("ended_at","2026-11-30T01:11:00Z")
                                .put("text","来自书店的原文")
                            recordingPath -> {
                                check(allowRecordingRead.await(10, TimeUnit.SECONDS))
                                JSONObject().put("kind","recording")
                                    .put("record", JSONObject().put("id","recording_fixture").put("title","书店的录音")
                                        .put("started_at","2026-11-30T01:10:00Z").put("ended_at","2026-11-30T01:11:00Z")
                                        .put("state","completed").put("audio_available",false).put("spans", JSONArray()))
                            }
                            "/api/life/records/record_fixture" -> {
                                check(uri.getQueryParameter("sections") == "money")
                                JSONObject().put("record_id","record_fixture").put("money_entry", JSONObject()
                                    .put("id","money_fixture").put("record_id","record_fixture").put("source_scale",2)
                                    .put("currency","CNY").put("amount","32.00").put("counterparty","街角书店账单"))
                            }
                            "/api/life/capture/moments" -> {
                                check(uri.getQueryParameter("from_on")==day.toString())
                                val expanded=uri.getQueryParameter("expand_id")!=null
                                val entries=JSONArray()
                                for(i in (if(expanded)listOf(1,2,3,4) else listOf(1,2,4)))entries.put(
                                    JSONObject().put("id","source_$i").put("kind","screen_text")
                                        .put("label","阅读片段 $i").put("matched",true).put("at","2026-11-30T02:00:00Z"))
                                JSONObject().put("coverage","captured_intervals_only").put("observed_days",JSONArray().put(day.toString()))
                                    .put("usage_days",JSONArray()).put("total",1).put("items",JSONArray().put(JSONObject()
                                    .put("id","source_1").put("source_count",4).put("match_count",4).put("hidden_payments",1)
                                    .put("first_at","2026-11-30T02:00:00Z").put("last_at","2026-11-30T02:00:10Z").put("sources",entries)))
                            }
                            "/api/life/capture/search" -> {
                                check(uri.getQueryParameter("q") == "书店" && uri.getQueryParameter("from_on") == day.toString())
                                reads.incrementAndGet()
                                val cursor = uri.getQueryParameter("before_id")
                                val page = JSONArray()
                                var next: String? = null
                                when (cursor) {
                                    null, "activity_first" -> if (thirdAttempts.get() < 2) {
                                        val second = cursor != null
                                        for (i in 0 until 20) {
                                            val id = if (i < 19) "activity_" + (if (second) "b" else "a") + i
                                                else if (second) "activity_second" else "activity_first"
                                            val title = if (i < 19) "书店阅读 " + (if (second) i + 20 else i)
                                                else if (second) "第二段阅读" else "第一段阅读"
                                            page.put(JSONObject().put("id", id).put("title", title).put("started_at","2026-11-30T01:10:00Z"))
                                        }
                                        next = if (second) "activity_second" else "activity_first"
                                    }
                                    "activity_second" -> code = if (thirdAttempts.incrementAndGet() == 1) 503 else 403
                                    else -> error("意外的游标 $cursor")
                                }
                                JSONObject().put("coverage","captured_intervals_only").put("items", page)
                                    .put("next_before_id", next ?: JSONObject.NULL)
                            }
                            else -> null
                        }
                        val bytes = (response?.toString() ?: "{}").toByteArray()
                        // The host may cancel a read while opening its child. Keep serving the child's request.
                        try {
                            client.getOutputStream().apply {
                                write("HTTP/1.1 ${if (response == null) 404 else code} Response\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                write(bytes); flush()
                            }
                        } catch (_: SocketException) { /* The requesting activity closed its socket. */ }
                    }
                } catch (e: SocketException) { if (!server.isClosed) throw e }
            }
            val intent = LifeCaptureActivity.intent(app, owner, date = day).putExtra("featureTab", "orders")
            ActivityScenario.launch<LifeCaptureActivity>(intent).use { scenario ->
                awaitItem("order/order_fixture")
                ui.onNodeWithContentDescription("采集来源").performClick()
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("采集权限与设备"))
                ui.onNodeWithText("采集权限与设备").assertIsDisplayed()
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("订单与应用规则"))
                ui.onNodeWithText("订单与应用规则").performClick()
                awaitItem("order/order_fixture")
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("街角书店"))
                ui.onNodeWithText("街角书店").assertIsDisplayed()
                screenshot(scenario, "capture-orders-320.png")
                ui.onNodeWithContentDescription("切换采集分区").performClick()
                ui.onNodeWithText("资料与餐食").assertIsDisplayed()
                ui.onNodeWithText("归档").assertIsDisplayed()
                ui.onAllNodesWithText("订单与规则").filter(hasClickAction()).onLast().performClick()
                ui.onNodeWithText("待核对").performClick()
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("缺少支付交易号，请打开单笔详情重新采集"))
                ui.onNodeWithText("街角书店").assertDoesNotExist()
                ui.onNodeWithContentDescription("采集来源").performClick()
                ui.onNodeWithContentDescription("返回").performClick()
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("缺少支付交易号，请打开单笔详情重新采集"))
                ui.onNodeWithContentDescription("搜索来源").performClick()
                ui.onNodeWithText("搜索来源").assertIsDisplayed()
                ui.onNodeWithText("原音").assertDoesNotExist()
                awaitItem("group/source_1")
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("按时间查看全部 4 条"))
                ui.onNodeWithText("按时间查看全部 4 条").performClick()
                awaitItem("source/source_3")
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("阅读片段 3"))
                ui.onNodeWithText("阅读片段 3").assertIsDisplayed()
                ui.onNodeWithText("逐条搜索").performClick()
                ui.onNodeWithContentDescription("原文或标题").performTextInput("书店")
                ui.onNodeWithText("搜索采集来源").performClick()
                awaitItem("activity_first")
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("更多搜索结果"))
                ui.onNodeWithText("更多搜索结果").performClick()
                awaitItem("activity_second")
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("第二段阅读"))
                ui.onNodeWithText("第二段阅读").performClick()
                lateinit var child: Intent
                scenario.onActivity { host ->
                    child = requireNotNull(shadowOf(host).nextStartedActivity)
                    assertEquals("activity_second", child.getStringExtra("id"))
                    assertEquals(day.toString(), child.getStringExtra("day"))
                    assertEquals(owner.generation, child.getLongExtra("generation", -1))
                }
                scenario.moveToState(Lifecycle.State.CREATED)
                ActivityScenario.launch<LifeCaptureActivity>(child).use { activity ->
                    for ((action, type) in listOf("打开原始录音" to "recording", "查看记账记录" to "money_entry")) {
                        awaitText("第二段阅读")
                        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(action))
                        ui.onNodeWithText(action).performClick()
                        lateinit var linked: Intent
                        activity.onActivity { host ->
                            linked = requireNotNull(shadowOf(host).nextStartedActivity)
                            assertEquals(type, linked.getStringExtra("kind"))
                            assertEquals(owner.subjectId, linked.getStringExtra("subject"))
                        }
                        activity.moveToState(Lifecycle.State.CREATED)
                        if (type == "recording") ActivityScenario.launch<LifeCaptureActivity>(linked).use {
                            val progress = SemanticsMatcher.expectValue(
                                SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate,
                            )
                            try {
                                ui.waitUntil(5_000) {
                                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(24))
                                    lastRead == recordingPath
                                }
                                ui.onNode(progress).assertIsDisplayed()
                                ui.onNodeWithContentDescription("刷新采集").assertIsNotEnabled()
                            } finally {
                                allowRecordingRead.countDown()
                            }
                            awaitText("书店的录音")
                            ui.onNode(progress).assertDoesNotExist()
                            ui.onNodeWithContentDescription("刷新采集").assertIsEnabled()
                            ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("原音已过保留期。"))
                            ui.onNodeWithContentDescription("返回").performClick()
                        } else ActivityScenario.launch<LifeDayDetailActivity>(linked).use {
                            awaitText("街角书店账单")
                            ui.onNodeWithContentDescription("返回").performClick()
                        }
                        activity.moveToState(Lifecycle.State.RESUMED)
                    }
                    awaitText("第二段阅读")
                    ui.onNodeWithContentDescription("返回").performClick()
                }
                scenario.moveToState(Lifecycle.State.RESUMED)
                awaitText("第二段阅读")
                ui.onNodeWithText("第二段阅读").assertIsDisplayed()
                assertEquals(2, reads.get())

                val list = ui.onNode(hasScrollToIndexAction())
                list.performScrollToNode(hasText("更多搜索结果"))
                ui.onNodeWithText("更多搜索结果").performClick()
                awaitText("重新读取")
                ui.onNode(hasItem("activity_first") and hasItem("activity_second")).assertExists()
                ui.onNodeWithText("重新读取").performScrollTo().performClick()
                awaitText("当前生活账号无权查看这条记录。")
                ui.onNode(hasItem("activity_first") or hasItem("activity_second")).assertDoesNotExist()
                ui.onNodeWithText("重新读取").performScrollTo().performClick()
                awaitText("这个范围内没有匹配的来源。")
                assertEquals(2, thirdAttempts.get())
                assertEquals(5, reads.get())
                ui.onNodeWithContentDescription("返回").performClick()
                ui.onNodeWithContentDescription("切换采集分区").performClick()
                ui.onNodeWithText("资料与餐食").performClick()
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("当天没有可见的截图资料。"))
                ui.onNodeWithText("当天没有可见的截图资料。").assertIsDisplayed()
            }
            server.close()
            worker.join(1000)
        }
    }
}
