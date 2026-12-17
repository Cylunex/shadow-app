package com.shadow.app.life

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.InvestmentEvidence
import com.shadow.life.InvestmentScene
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.time.Duration
import java.time.LocalDate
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
@Config(sdk=[34],application=ShadowApp::class,qualifiers="w360dp-h760dp-mdpi",instrumentedPackages=["androidx.security.crypto","com.shadow.life"],
    shadows=[TestLifeMasterKeys::class,TestLifeEncryptedPreferences::class,JournalTestKeys::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LifeHealthTravelDisplayTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as ShadowApp
    private val day = LocalDate.of(2026, 11, 30)

    private fun serve(response: (Uri) -> JSONObject, test: (ProductSession) -> Unit) {
        ServerSocket(0, 20, InetAddress.getByName("127.0.0.1")).use { server ->
            val owner = testLifeSession(app, "fixture-display").copy(apiBase = "http://127.0.0.1:${server.localPort}")
            app.sessions.save(owner)
            val worker = thread(isDaemon = true) {
                try {
                    while (!server.isClosed) server.accept().use { client ->
                        val input = client.getInputStream().bufferedReader()
                        val uri = Uri.parse(input.readLine().substringAfter(' ').substringBefore(' '))
                        while (!input.readLine().isNullOrEmpty()) Unit
                        val data = response(uri).toString().toByteArray()
                        client.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${data.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(data); flush()
                        }
                    }
                } catch (_: SocketException) { }
            }
            try { test(owner) } finally { server.close(); worker.join(2_000) }
        }
    }

    private fun await(text: String) = ui.waitUntil(15_000) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(15))
        ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun shot(scenario: ActivityScenario<out Activity>, name: String) {
        val output = System.getProperty("botScreenshots")?.let(::File) ?: return
        scenario.onActivity {
            val view = it.window.decorView
            val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bmp)); output.mkdirs()
            File(output,name).outputStream().use { stream -> bmp.compress(Bitmap.CompressFormat.PNG,100,stream) }
            bmp.recycle()
        }
    }

    private fun week(uri:Uri,dayResult:(String)->JSONObject):JSONObject {
        val end=LocalDate.parse(uri.getQueryParameter("to"))
        if(uri.path=="/api/health/sleep-insights"){
            val days=requireNotNull(uri.getQueryParameter("days")).toLong()
            return JSONObject().put("to",end.toString()).put("from",end.minusDays(days-1).toString()).put("nights",0)
        }
        require(uri.path=="/api/health/week")
        val rows=JSONArray()
        for(offset in 6L downTo 0L) {
            val date=end.minusDays(offset).toString()
            val result=dayResult(date).put("sleep",JSONObject.NULL)
            if(offset!=0L)result.remove("workouts")
            rows.put(JSONObject().put("occurred_on",date).put("result",result))
        }
        return JSONObject().put("to",end.toString()).put("days",rows)
    }

    @Test fun sleepAndActivityChartsFollowTheChosenWindow() {
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        serve({ uri ->
            val n = uri.getQueryParameter("days")?.toInt() ?: 7
            requests += "${uri.path}:$n"
            val page = week(uri) { JSONObject().put("activity",JSONObject().put("steps",5000)) }
            if (uri.path == "/api/health/week") page.put("period_days", n)
            page
        }) { owner ->
            ActivityScenario.launch<LifeHealthInsightsActivity>(LifeHealthInsightsActivity.intent(app,owner,"activity",day)).use {
                await("${day.minusDays(6)} 至 $day · 步数")
                ui.onNodeWithText("更多").performClick()
                ui.onNodeWithText("3 年").performClick()
                await("${day.minusDays(1095)} 至 $day · 步数")
                ui.onNodeWithText("睡眠").performClick()
                await("睡眠概览")
                ui.onNodeWithText("90 天").performClick()
                await("${day.minusDays(89)} 至 $day · 主睡眠分钟")
                ui.waitUntil(5000) { "/api/health/sleep-insights:90" in requests }
                assertTrue("/api/health/week:1096" in requests)
                assertTrue("/api/health/week:90" in requests)
            }
        }
    }

    @Test fun openHealthInsightsClearsThePreviousAccountAfterADifferentLogin() = serve({ uri ->
        week(uri){JSONObject().put("activity", JSONObject().put("steps", 7843))}
    }) { owner ->
        ActivityScenario.launch<LifeHealthInsightsActivity>(LifeHealthInsightsActivity.intent(app,owner,"activity",day)).use {
            await("${day.minusDays(6)} 至 $day · 步数")
            val body = ui.onNode(hasScrollToIndexAction() and hasScrollAction() and hasAnyDescendant(hasText(" · 步数", substring = true)))
            body.performScrollToNode(hasText("7843 步"))
            ui.onNodeWithText("7843 步").assertIsDisplayed()
            testLifeSession(app, "another-health-account")
            await("生活账号已切换，请从当前账号重新打开。")
            ui.onNodeWithText("7843 步").assertDoesNotExist()
        }
    }

    @Test fun activityWeekSelectsOneDayAndKeepsZeroDistinctFromMissingReadings() = serve({ uri ->
        week(uri){queried ->
            val values = when (queried) {
                day.toString() -> JSONObject().put("steps", 6842).put("active_minutes", 42).put("calories_kcal", 183)
                day.minusDays(1).toString() -> JSONObject().put("steps", 0)
                day.minusDays(2).toString() -> JSONObject().put("steps", JSONObject.NULL)
                else -> JSONObject().put("steps", 5100)
            }
            val result = JSONObject().put("activity", values)
            if (queried == day.toString()) {
                val workout = JSONObject().put("id", "workout_home").put("session_type","strength_training")
                    .put("duration_minutes", 32).put("distance_km","1.20").put("calories_kcal","85")
                result.put("workouts", JSONArray().put(workout))
            }
            result
        }
    }) { owner ->
        ActivityScenario.launch<LifeHealthInsightsActivity>(LifeHealthInsightsActivity.intent(app,owner,"activity",day)).use { scenario ->
            await("${day.minusDays(6)} 至 $day · 步数")
            ui.onNodeWithText("活动分钟").performClick()
            await("${day.minusDays(6)} 至 $day · 活动分钟")
            ui.onNodeWithText("睡眠").performClick()
            ui.onNodeWithText("日常活动").performClick()
            await("${day.minusDays(6)} 至 $day · 活动分钟")
            ui.onAllNodesWithText("步数").filter(hasClickAction()).onFirst().performClick()
            await("${day.minusDays(6)} 至 $day · 步数")
            val body = ui.onNode(hasScrollToIndexAction() and hasScrollAction() and hasAnyDescendant(hasText(" · 步数", substring = true)))
            body.performScrollToNode(hasText("未记录的日期留白"))
            ui.onNodeWithText("6 天有记录").assertIsDisplayed()
            body.performScrollToNode(hasText("6842 步"))
            ui.onNodeWithText("6842 步").assertIsDisplayed()
            shot(scenario, "life-activity-week.png")
            val chart = ui.onNodeWithContentDescription("趋势图，6 个观测值")
            chart.performTouchInput { click(androidx.compose.ui.geometry.Offset(width * 5f / 6f, center.y)) }
            ui.onNodeWithText("11月29日 · 0 步").assertIsDisplayed()
            chart.performTouchInput { click(androidx.compose.ui.geometry.Offset(width * 4f / 6f, center.y)) }
            ui.onNodeWithText("11月29日 · 0 步").assertIsDisplayed()
            shot(scenario, "life-activity-point.png")
            ui.onNodeWithText("查看 ${day.minusDays(1)} 明细").performClick()
            await("0 步")
            ui.onNodeWithText("返回 $day 明细").performClick()
            await("6842 步")
            body.performScrollToNode(hasText("1.2 km"))
            ui.onNodeWithText("力量训练").assertExists()
            ui.onNode(hasText("距离") and hasText("1.2 km")).assertExists()
            ui.onNode(hasText("用时") and hasText("32 分钟")).assertExists()
            shot(scenario, "life-workout-day-metrics.png")
            ui.onNodeWithContentDescription("前一天").performClick()
            await("0 步")
            ui.onAllNodesWithText("183 kcal").assertCountEquals(0)
            val displayDate = java.time.format.DateTimeFormatter.ofPattern(
                if (day.year == LocalDate.now().year) "M月d日 E" else "yyyy年M月d日 E", java.util.Locale.CHINA)
            ui.onNodeWithContentDescription("前一天").performClick()
            await(day.minusDays(2).format(displayDate))
            await("没有活动汇总")
            val refreshed = ui.onNode(hasScrollToIndexAction() and hasScrollAction() and hasAnyDescendant(hasText(" · 步数", substring = true)))
            refreshed.performScrollToNode(hasText("没有活动汇总"))
            ui.onNodeWithText("没有活动汇总").assertIsDisplayed()
            ui.onNodeWithText("0 步").assertDoesNotExist()
            ui.onNodeWithContentDescription("后一天").performClick()
            await(day.minusDays(1).format(displayDate))
            await("0 步")
            refreshed.performScrollToNode(hasText("训练计划与组次"))
            ui.onNodeWithText("训练计划与组次").performClick()
            ui.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                var launched = false
                scenario.onActivity { launched = shadowOf(it).peekNextStartedActivity() != null }
                launched
            }
            scenario.onActivity { assertEquals(day.minusDays(1).toString(), shadowOf(it).nextStartedActivity.getStringExtra("day")) }
        }
    }

    @Test fun workoutFactShowsSetUnitAndEachDumbbellWeightAtRealEntry() = serve({
        val e = JSONObject().put("id","exercise_fixture").put("name","哑铃划船").put("focus","pull").put("unit","reps")
            .put("equipment","dumbbell").put("guidance","背部发力").put("caution","保持平稳")
        val sets = JSONArray().put(JSONObject().put("reps",12).put("load_kg","8.5")).put(JSONObject().put("reps",10).put("load_kg","10.0"))
        val strength = JSONObject().put("version",1).put("focus","pull").put("exercises",JSONArray().put(JSONObject().put("exercise",e).put("sets",sets)))
        JSONObject().put("kind","workout_session").put("fact",JSONObject().put("id","workout_fixture").put("session_type","strength_training")
            .put("occurred_on",day.toString()).put("duration_minutes",38).put("calories_kcal","180").put("heart_rate_avg",125)
            .put("detail",JSONObject().put("strength_session",strength)))
    }) { owner ->
        ActivityScenario.launch<LifeTrainingActivity>(LifeTrainingActivity.intent(app,owner,sessionId="workout_fixture")).use { scenario ->
            await("38 分钟")
            ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("8.5 kg"))
            ui.onNodeWithText("第 1 组").assertIsDisplayed()
            ui.onNodeWithText("12 次").assertIsDisplayed()
            shot(scenario,"life-workout-sets.png")
        }
    }

    @Test fun bagsShortcutFiltersProgressAndReusesOnlySelectedTripTitlesInAnEditableDraft() {
        val trip = "trip_fixture_coast"
        val other = "trip_fixture_prev"
        val detail = JSONObject().put("trip", JSONObject().put("id", trip).put("title", "海岸周末")
            .put("starts_on", day.toString()).put("ends_on", day.plusDays(1).toString()).put("time_zone", "Asia/Shanghai"))
        val workspace = JSONObject().put("selected_trip_id", trip).put("trips", JSONArray().put(detail.getJSONObject("trip"))
            .put(JSONObject().put("id", other).put("title", "山间露营").put("starts_on", "2026-09-15")))
        for (key in listOf("places","maps","visits","tracks","day_plans","segments")) workspace.put(key, JSONArray())
        for (key in listOf("visits","reservations","segments","day_plans","plan_versions","my_runs","members")) detail.put(key, JSONArray())
        detail.getJSONArray("members").put(JSONObject().put("member_id", "fixture-display").put("role", "editor"))
        workspace.put("checklist", JSONObject().put("trip_id", trip).put("id", "checklist_fixture").put("revision", 3)
            .put("items", JSONArray("""[
                {"id":"item_camera","title":"相机","state":"packed","note":"充好电，带上备用电池"},
                {"id":"item_sunscreen","title":"防晒霜","state":"needed"},
                {"id":"item_umbrella","title":"雨伞","state":"skipped"}
            ]""")))
        val source = JSONObject().put("selected_trip_id", other).put("checklist", JSONObject().put("trip_id", other)
            .put("items", JSONArray("""[
                {"id":"item_sleeping","title":"睡袋","state":"skipped"},
                {"id":"item_camera_old","title":"相机","state":"packed","note":"原备注"},
                {"id":"item_bottle","title":"水杯","state":"needed"}
            ]""")))
        serve({ uri -> when (uri.path) {
            "/api/capabilities" -> JSONObject().put("subject_id","fixture-display").put("capabilities",
                JSONArray().put(JSONObject().put("name","travel.workspace")).put(JSONObject().put("name","travel.set_checklist")))
            "/api/travel/workspace" -> if (uri.getQueryParameter("trip_id") == other) source else workspace
            else -> detail
        } }) { owner ->
            val intent = LifeTravelActivity.intent(app, owner, trip).putExtra("bagsTab", true)
            ActivityScenario.launch<LifeTravelActivity>(intent).use { scenario ->
                await("已备好 1 / 2 项")
                ui.onNodeWithText("行李").assertIsSelected()
                ui.onNodeWithText("待准备 1 · 无需准备 1").assertIsDisplayed()
                ui.onNodeWithContentDescription("备好相机").assertIsOn()
                shot(scenario, "life-travel-bags-dark.png")
                ui.onNode(hasText("无需准备") and SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Selected)).performClick()
                ui.onNodeWithText("相机").assertDoesNotExist()
                ui.onNodeWithContentDescription("备好雨伞").assertIsNotEnabled()
                ui.onNodeWithContentDescription("雨伞 的操作").performClick()
                ui.onNodeWithText("恢复待准备").assertHasClickAction()
                ui.onNodeWithText("编辑事项").performClick()
                ui.onNodeWithText("清单备注（选填）").assertExists()
                ui.onNodeWithContentDescription("返回").performClick()
                ui.onNodeWithText("添加行李").performClick()
                ui.onNode(hasSetTextAction()).performTextInput("证件")
                ui.onNodeWithText("复用旅程清单").performClick()
                ui.onNodeWithText("山间露营 · 2026-09-15").performClick()
                await("将加入 2 项，略过 1 项重复名称。")
                ui.onNode(hasSetTextAction()).assertTextContains("证件\n相机\n水杯")
                ui.onNodeWithText("加入清单").assertIsEnabled()
                shot(scenario, "life-travel-reuse-dark.png")
            }
        }
    }

    @Test fun tripCombinesDifferentRecordTypesByTripLocalDateAndNavigatesToOriginalBooking() {
        val trip = "trip_fixture_coast"
        val plan = JSONObject().put("id","trip_day_fixture").put("trip_id",trip).put("plan_date",day.toString())
            .put("items", JSONArray().put(JSONObject().put("stop_id","stop_fixture_port").put("title","港口步道").put("starts_at","2026-11-30T05:00:00Z")))
        val booking = JSONObject().put("id","reservation_fixture").put("trip_id",trip).put("title","海岸列车").put("state","confirmed")
            .put("service_number","G123").put("origin","海湾站").put("destination","山城站").put("starts_at","2026-11-30T00:15:00Z")
        val unknown = JSONObject().put("id","segment_fixture_late").put("trip_id",trip).put("origin","车站").put("destination","酒店")
        val detail = JSONObject().put("trip",JSONObject().put("id",trip).put("title","海岸周末").put("starts_on",day.toString())
            .put("ends_on",day.plusDays(1).toString()).put("time_zone","Asia/Shanghai"))
        val workspace = JSONObject().put("selected_trip_id",trip).put("trips",JSONArray()).put("places",JSONArray()).put("maps",JSONArray())
        for(key in listOf("visits","tracks","day_plans","segments")) workspace.put(key,JSONArray())
        for(key in listOf("visits","reservations","segments","day_plans","plan_versions","my_runs","members")) detail.put(key,JSONArray())
        detail.getJSONArray("members").put(JSONObject().put("member_id", "fixture-display").put("role", "owner"))
        detail.getJSONArray("day_plans").put(plan); detail.getJSONArray("reservations").put(booking); detail.getJSONArray("segments").put(unknown)
        serve({ uri -> when(uri.path) {
            "/api/capabilities" -> JSONObject().put("subject_id","fixture-display").put("capabilities", JSONArray().put(JSONObject().put("name","travel.workspace"))
                .put(JSONObject().put("name", "travel.set_day_plan")))
            "/api/travel/workspace" -> workspace
            else -> detail
        } }) { owner ->
            ActivityScenario.launch<LifeTravelActivity>(LifeTravelActivity.intent(app,owner,trip)).use { scenario ->
                await("08:15")
                ui.onNodeWithText("海岸列车").assertIsDisplayed()
                ui.onNodeWithText("港口步道").assertIsDisplayed()
                listOf("行程", "地图", "行李", "旅记", "账目票据", "离线").forEach { ui.onNodeWithText(it).assertExists() }
                shot(scenario,"life-trip-itinerary.png")
                val itinerary = ui.onNode(hasScrollToIndexAction() and
                    SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange))
                itinerary.performScrollToNode(hasText("日期未记录"))
                ui.onNodeWithText("日期未记录").assertIsDisplayed()
                ui.onNodeWithText("行程").assertIsSelected().assertIsDisplayed()
                ui.onNodeWithText("地图").assertIsDisplayed()
                itinerary.performScrollToNode(hasText("未定日期"))
                ui.onNodeWithText("未定日期").performClick()
                itinerary.performScrollToNode(hasText("日期未记录"))
                ui.onNodeWithText("海岸列车").assertDoesNotExist()
                itinerary.performScrollToNode(hasText("12/1"))
                ui.onNodeWithText("12/1").performClick()
                ui.onNodeWithText("所选日期还没有安排行程或记录到访。").assertIsDisplayed()
                ui.onNodeWithText("安排停留").performClick()
                ui.onNodeWithText("2026年12月1日", substring = true).assertIsDisplayed()
                ui.onNodeWithContentDescription("返回").performClick()
                ui.onNodeWithText("12/1").assertIsSelected()
                itinerary.performScrollToNode(hasText("11/30"))
                ui.onNodeWithText("11/30").performClick()
                itinerary.performScrollToNode(hasText("海岸列车"))
                ui.onNodeWithText("日期未记录").assertDoesNotExist()
                ui.onNodeWithText("海岸列车").performClick()
                scenario.onActivity {
                    val target = shadowOf(it).nextStartedActivity
                    assertEquals(LifeReservationActivity::class.java.name, target.component?.className)
                    assertEquals("reservation_fixture", target.getStringExtra("reservation"))
                }
            }
        }
    }

    @Test fun verifiedSavedInvestmentOpensAsOriginalRowsAndEditedBodyRemainsReadable() {
        val id = "library_display"
        val values = InvestmentEvidence(InvestmentScene.Funds, listOf("基金名称","基金代码","持有金额"),
            listOf(listOf("样本基金甲","000001","830.00"),listOf("样本基金乙","000002","830.00")), day)
        val sample = ProductSession("source","subject","https://life.example.com","{}")
        val input = InvestmentPages(values).command(sample).second
        var revised = false
        serve({ uri -> if (uri.path=="/api/capabilities") JSONObject().put("subject_id","fixture-display").put("capabilities",JSONArray()) else {
            val current = if (revised) 2 else 1
            JSONObject().put("item",JSONObject().put("id",id).put("title","基金留档").put("state","active").put("current_revision",current))
                .put("revisions", JSONArray().put(JSONObject().put("item_id",id).put("revision",current)
                    .put("text",if (revised) "我的复盘笔记" else input.getString("text"))))
                .put("sources",JSONArray().put(JSONObject().put("source",input.getJSONObject("source"))))
        } }) { owner ->
            val intent = LifeReferenceActivity.forAccount(app,id,owner.accountId,owner.subjectId)
            ActivityScenario.launch<LifeReferenceActivity>(intent).use { view ->
                await("样本基金甲")
                ui.onNodeWithContentDescription("返回").assertIsDisplayed()
                ui.onNodeWithText("第 1 行").assertIsDisplayed()
                shot(view,"life-library-investment.png")
                ui.onNodeWithText("查看正文、笔记与原始来源").performClick()
                await("按投资列表查看")
                ui.onNodeWithContentDescription("返回").performClick()
                await("样本基金甲")
                ui.onNodeWithText("查看正文、笔记与原始来源").performClick()
                await("按投资列表查看")
                ui.onNodeWithText("按投资列表查看").performClick()
                await("样本基金甲")
            }
            revised = true
            ActivityScenario.launch<LifeReferenceActivity>(intent).use {
                await("我的复盘笔记")
                ui.onAllNodesWithText("查看正文、笔记与原始来源").assertCountEquals(0)
            }
        }
    }

    @Test fun savedConversationShowsWhoWroteEachMessageAndKeepsTheComposer() {
        val thread = "thread_fixture"
        serve({ uri ->
            val messages = if (uri.path?.endsWith("/messages") == true) listOf(
                JSONObject().put("id","message_first").put("role","user").put("content","上次训练用了多少重量？"),
                JSONObject().put("id","message_reply").put("role","assistant").put("content","两组哑铃划船分别使用每只 8.5 kg 和 10 kg。")
            ) else emptyList()
            JSONObject().put("items",JSONArray(messages))
        }) { owner ->
            ActivityScenario.launch<LifeAssistantActivity>(LifeAssistantActivity.intent(app,owner,"threads",thread)).use { screen ->
                await("两组哑铃划船分别使用每只 8.5 kg 和 10 kg。")
                ui.onNodeWithText("我").assertIsDisplayed()
                ui.onNodeWithText("上次训练用了多少重量？").assertIsDisplayed()
                shot(screen,"life-assistant-conversation.png")
            }
        }
    }

    @Test fun inboxUsesRealLocalCalendarDaysAndKeepsNotificationStates() = serve({
        fun notice(id: String,title: String,at: String,read: Boolean) = JSONObject().put("id",id).put("title",title)
            .put("body","").put("scheduled_at",at).put("read_state",if(read)"read" else "unread")
        JSONObject().put("items",JSONArray(listOf(notice("notice_today","阅读提醒","2026-11-30T12:00:00Z",false),
            notice("notice_prior","记录步数","2026-11-29T12:00:00Z",true))))
    }) {
        ActivityScenario.launch(LifeInboxActivity::class.java).use { screen ->
            val zoned = java.time.Instant.parse("2026-11-30T12:00:00Z").atZone(java.time.ZoneId.systemDefault())
            await(zoned.toLocalDate().toString())
            ui.onNodeWithText("阅读提醒").assertIsDisplayed()
            shot(screen,"life-reminder-days.png")
        }
    }
}
