package com.shadow.app.life

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.shadow.app.BotTheme
import com.shadow.app.Mark
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.app.captureUiPage
import com.shadow.life.ShadowApp
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h852dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LifePlanningBrowseTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val day = LocalDate.of(2026, 12, 12)
    private val zone = ZoneId.of("Asia/Shanghai")

    @Test fun bothAgendaViewsUseTheOriginalBillingMonthAndRejectInvalidIds() {
        val target = JSONObject("""{"kind":"money_occurrence","id":"occurrence_first","original_due_on":"2026-11-30"}""")
        val row = JSONObject().put("target", target).put("due_on", day.toString())
        assertEquals(AgendaBill("occurrence_first", LocalDate.of(2026, 11, 30)), agendaBill(row))
        target.remove("original_due_on")
        assertEquals(AgendaBill("occurrence_first", day), agendaBill(row))
        target.put("id", "!")
        assertNull(agendaBill(row))
    }

    @Test fun conditionsReachEveryPageAndKeepOffsetSeparateFromCursor() {
        val filters = RecordOptions(focus = CollectionFocus.Active, due = ActionDue.Overdue, today = day, zone = zone)
        val project = Uri.parse(LifeCollection.Plans.path("换 & 修", "50", options = filters))
        assertEquals("active", project.getQueryParameter("state"))
        assertEquals("overdue", project.getQueryParameter("action_due"))
        assertEquals("换 & 修", project.getQueryParameter("q"))
        assertEquals(day.toString(), project.getQueryParameter("on"))
        assertEquals("50", project.getQueryParameter("offset"))
        assertNull(project.getQueryParameter("cursor"))
        val items = Uri.parse(LifeCollection.Items.path("书柜", "100", options = filters.copy(focus = CollectionFocus.Warranty)))
        assertEquals("warranty", items.getQueryParameter("deadline"))
        assertEquals("100", items.getQueryParameter("offset"))
        assertEquals(zone.id, items.getQueryParameter("time_zone"))
        val page = LifeCollection.Items.page(JSONObject("""{"items":[{"id":"item_camera","name":"相机"}],"truncated":true}"""), "", "100")
        assertEquals("101", page.next)
        val library = Uri.parse(LifeCollection.Library.path("茶", "a+/=", options = RecordOptions(libraryType = "note", reading = ReadingStatus.Active)))
        assertEquals("active", library.getQueryParameter("reading_status"))
        assertEquals("a+/=", library.getQueryParameter("cursor"))
        assertEquals("note", library.getQueryParameter("item_types"))
        val ledger = LedgerFilter(YearMonth.from(day), "JPY", expensesOnly = true)
        val all = Uri.parse(LifeCollection.Money.path("", null, ledger = ledger))
        assertEquals("expense", all.getQueryParameter("entry_type"))
        assertNull(all.getQueryParameter("category"))
        assertEquals("JPY", all.getQueryParameter("currency"))
        val hits = highlightedMatch("100% + abc / ABC", "AbC", Color.Blue)
        assertEquals(listOf(7, 13), hits.spanStyles.map { it.start })
        assertEquals(1, highlightedMatch("一条100%记录", "%", Color.Blue).spanStyles.size)
    }

    @Test fun recordsMonthUsesTheSameScopeWhenOpeningHistoricalSources() {
        val cursor = Uri.parse(dayPath(day, zone, "next+", facts = true, domain = "money", month = true))
        assertEquals("next+", cursor.getQueryParameter("cursor"))
        assertNull(cursor.getQueryParameter("include_month"))
        assertEquals("money", cursor.getQueryParameter("domain"))
        val reply = JSONObject("""{"date":"$day","time_zone":"Asia/Shanghai","authorized_domains":["money"],"items":[],
            "total":0,"as_of":"now","next_cursor":"next","month_days":[{"date":"2026-12-02","total":17}]}""")
        val first = readDaySlice(reply, day, zone)
        reply.remove("month_days")
        reply.remove("next_cursor")
        val all = first.append(readDaySlice(reply, day, zone))
        assertEquals(17, all.counts?.get(day.withDayOfMonth(2)))
        assertNull(all.next)
    }

    @Test
    @Config(application = ShadowApp::class, instrumentedPackages = ["androidx.security.crypto", "com.shadow.life"],
        shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class, JournalTestKeys::class])
    fun interactiveCalendarFiltersChangesDayAndOpensTheFullAnniversary() {
        val app = ui.activity.application as ShadowApp
        val seen = CopyOnWriteArrayList<Uri>()
        withLifeTestServer({ raw ->
            val path = Uri.parse(raw)
            seen.add(path)
            val date = path.getQueryParameter("date")
            val scope = """"date":"$date","time_zone":"${ZoneId.systemDefault().id}","authorized_domains":["money"],"as_of":"sample""""
            if (path.path == "/api/life/memories") {
                200 to """{$scope,"items":[{"domain":"money","kind":"money_entry","id":"money_record01","years_ago":1,"title":"去年的车票"}],
                    "days":[{"date":"2025-12-10","total":31}]}"""
            } else {
                val counts = (1..12).joinToString(",") { n ->
                    """{"date":"${LocalDate.parse(date).withDayOfMonth(n)}","total":${if (n == 12) 1 else n * 3}}"""
                }
                200 to """{$scope,"total":1,"month_days":[$counts],"items":[{"kind":"money_entry","domain":"money",
                    "title":"周末咖啡","amount":"25.30","currency":"CNY","id":"money_record02","related":[]}]}"""
            }
        }) { server ->
            val owner = testLifeSession(app, "calendar").copy(apiBase = server)
            app.sessions.save(owner)
            ui.setContent { BotTheme { LifeTimelineScreen({}, {}, day, calendar = true) } }
            fun waitFor(text: String) = ui.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            waitFor("12 天有记录")
            ui.captureUiPage("life-record-month-dark")
            ui.onNodeWithText("全部领域").performClick()
            ui.onNode(hasText("收支") and hasAnyAncestor(isPopup())).performClick()
            waitFor("12 天有记录")
            ui.onNodeWithContentDescription("2026-12-10，30 条记录").performClick()
            ui.onNodeWithText("往年今日").performClick()
            waitFor("去年的车票")
            ui.onNodeWithText("2025-12-10 · 查看当天全部 31 条").performScrollTo().performClick()
            waitFor("12 天有记录")
            assertTrue(seen.any { it.path == "/api/life/memories" && it.getQueryParameter("domain") == "money" &&
                it.getQueryParameter("view") == "events" && it.getQueryParameter("date") == "2026-12-10" })
            assertTrue(seen.any { it.path == "/api/life/day" && it.getQueryParameter("date") == "2025-12-10" &&
                it.getQueryParameter("domain") == "money" && it.getQueryParameter("include_month") == "true" })
            val today = LocalDate.now()
            if (today != LocalDate.of(2025, 12, 10)) {
                ui.onNodeWithText("今天").performClick()
                waitFor("12 天有记录")
                assertTrue(seen.any { it.path == "/api/life/day" && it.getQueryParameter("date") == today.toString() &&
                    it.getQueryParameter("domain") == "money" && it.getQueryParameter("include_month") == "true" })
            }
        }
    }

    @Test fun openWeekRespectsOriginalBillDateAndPastAndFutureAreSeparate() {
        val response = JSONObject("""{"from_on":"2026-12-12","to_on_exclusive":"2026-12-19","time_zone":"Asia/Shanghai","truncated":false,"items":[
            {"source_kind":"project_action","source_id":"action_fixture","source_key":"task","title":"整理出行资料","state":"open","due_on":"2026-12-12","due_at":"2026-12-12T11:15:00Z","target":{"kind":"project","id":"project_fixture","project_id":"project_fixture"}},
            {"source_kind":"recurring_occurrence","source_key":"bill","title":"续费云盘","state":"snoozed","due_on":"2026-12-13","target":{"kind":"money_occurrence","id":"occurrence_month","original_due_on":"2026-11-30"}},
            {"source_kind":"health_habit","source_key":"habit","title":"晨间跑步","state":"open","due_on":"2026-12-14","target":{"kind":"health_habit","id":"habit_exercise","project_id":"project_health"},
                "primary_action":{"capability":"life.save_action_item","target_id":"action_running","expected_revision":2}},
            {"source_key":"old","due_on":"2026-12-15","state":"completed"}]}""")
        val path = Uri.parse(upcomingPath(day, zone, 20))
        assertEquals("open", path.getQueryParameter("view"))
        assertEquals("20", path.getQueryParameter("offset"))
        var chosen: UpcomingEntry? = null
        val calls = mutableListOf<LocalDate>()
        ui.setContent { BotTheme { Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.background) { UpcomingList(day, null, { start, offset ->
            calls += start
            if (start == day) upcomingPage(response, start, zone, offset) else UpcomingPage(emptyList(), null)
        }) { chosen = it } } } }
        ui.onNodeWithText("19:15 · 项目行动").assertIsDisplayed()
        ui.onNodeWithText("原定11月30日", substring = true).assertIsDisplayed()
        ui.onNodeWithText("续费云盘").performClick()
        assertEquals("occurrence_month", chosen?.bill?.id)
        assertEquals(LocalDate.parse("2026-11-30"), chosen?.bill?.day)
        ui.captureUiPage("life-seven-days-dark")
        ui.onNodeWithContentDescription("2026-12-14，1 项安排").performClick()
        ui.onNodeWithText("续费云盘").assertDoesNotExist()
        ui.onNodeWithText("晨间跑步").performClick()
        assertEquals(DayRecordTarget("plans", "action_completion", "action_running", "project_health"), chosen?.project)
        ui.onNodeWithText("看整周").performClick()
        ui.onNodeWithText("续费云盘").assertIsDisplayed()
        ui.onNodeWithContentDescription("2026-12-17，0 项安排").performClick()
        ui.onNodeWithText("12月17日没有待处理的安排。").assertIsDisplayed()
        ui.onNodeWithText("过去七天").performClick()
        ui.onNodeWithText("这七天没有待处理的安排。").assertIsDisplayed()
        ui.onNodeWithText("续费云盘").assertDoesNotExist()
        assertEquals(listOf(day, day.minusDays(7)), calls)
    }

    @Test fun returningToAnOlderScheduleRefreshesLoadedPagesWithoutLosingTheSelectedDate() {
        val past = day.minusDays(7)
        val calls = mutableListOf<Pair<LocalDate, Int>>()
        val epoch = mutableIntStateOf(0)
        ui.setContent { BotTheme {
            UpcomingList(day, null, { start, offset ->
                calls += start to offset
                fun task(title: String, days: Long) = UpcomingEntry(title, start.plusDays(days), title, "项目行动",
                    Mark.CheckList, null, null)
                when {
                    start == day -> UpcomingPage(emptyList(), null)
                    offset == 0 -> UpcomingPage(listOf(task("第一天", 0)), 1)
                    else -> UpcomingPage(listOf(task("更新 ${epoch.intValue}", 6)), null)
                }
            }, refreshEpoch = epoch.intValue) {}
        } }
        ui.onNodeWithText("过去七天").performClick()
        ui.onNodeWithContentDescription("2026-12-11，已加载0 项安排").performClick()
        ui.onNodeWithText("12月11日没有待处理的安排。").assertDoesNotExist()
        ui.onNodeWithText("加载更多安排").performClick()
        ui.onNodeWithText("更新 0").assertIsDisplayed()
        ui.runOnIdle { epoch.intValue++ }
        ui.onNodeWithText("更新 1").assertIsDisplayed()
        ui.onNodeWithText("第一天").assertDoesNotExist()
        ui.onNodeWithContentDescription("2026-12-11，1 项安排").assertIsSelected()
        assertEquals(listOf(day to 0, past to 0, past to 1, past to 0, past to 1), calls)
    }

    @Test fun notificationTimeUsesTheSelectedLocalZoneAndRejectsPastTimesAndClockGaps() {
        val now = Instant.parse("2026-12-12T00:00:00Z")
        assertNull(noticeTime("2026-12-12", "08:00", zone, now))
        assertEquals(now.plusSeconds(3600), noticeTime("2026-12-12", "09:00", zone, now))
        assertNull(noticeTime("2027-03-14", "02:30", ZoneId.of("America/New_York"), now))
        val path = Uri.parse(NoticeFilter(NoticeRead.Unread, NoticeTiming.Due).path("page+2"))
        assertEquals("unread", path.getQueryParameter("read_state"))
        assertEquals("due", path.getQueryParameter("timing"))
        assertEquals("page+2", path.getQueryParameter("cursor"))
    }
}
