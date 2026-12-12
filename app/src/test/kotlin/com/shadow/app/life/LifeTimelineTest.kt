package com.shadow.app.life

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import com.shadow.app.BotTheme
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.ShadowApp
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import org.junit.Rule
import android.app.Application
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.Duration
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LifeTimelineTest {
    private val date = LocalDate.parse("2026-11-21")
    private val zone = ZoneId.of("Asia/Shanghai")
    private fun page(ids: List<String>, cursor: String?): JSONObject {
        val rows = ids.map { id ->
            JSONObject().put("domain", "money").put("kind", "money_entry").put("id", id)
                .put("happened_at", "2026-11-20T16:00:00Z").put("title", "餐费")
                .put("currency", "EUR").put("amount", "8.50")
                .put("related", JSONArray().put(JSONObject().put("domain", "meals").put("title", "午餐")))
        }
        return JSONObject().put("date", date.toString()).put("time_zone", zone.id)
            .put("authorized_domains", JSONArray(listOf("money"))).put("items", JSONArray(rows))
            .put("next_cursor", cursor ?: JSONObject.NULL).put("total", 3).put("as_of", "snapshot")
    }

    @Test fun filteredTimelineAndSearchKeepBusinessDaysCursorAndParentIdentities() {
        val filter=LifeBrowseFilter(true,"money",BrowsePeriod.Week,date,zone)
        val search=android.net.Uri.parse(filter.path("餐费 & 车费","a+:/"))
        assertEquals("/api/search",search.path)
        assertNull(search.getQueryParameter("time_zone"))
        assertEquals("money",search.getQueryParameter("types"))
        assertEquals("facts",search.getQueryParameter("view"))
        assertEquals("餐费 & 车费",search.getQueryParameter("q"))
        assertEquals("2026-11-15",search.getQueryParameter("from_on"))
        assertEquals("2026-11-22",search.getQueryParameter("to_on_exclusive"))
        val window = android.net.Uri.parse(filter.path("", "a+:/"))
        assertEquals("/api/search", window.path)
        assertEquals("2026-11-15", window.getQueryParameter("from_on"))
        assertNull(window.getQueryParameter("q"))
        val month = filter.copy(period = BrowsePeriod.Month, today = LocalDate.of(2024, 2, 8))
        val monthPath = android.net.Uri.parse(month.path("餐费", null))
        assertEquals("2024-02-01", monthPath.getQueryParameter("from_on"))
        assertEquals("2024-03-01", monthPath.getQueryParameter("to_on_exclusive"))
        val boundary = page(listOf("money_february", "money_march"), null)
        boundary.getJSONArray("items").getJSONObject(0).put("happened_on", "2024-02-29")
        boundary.getJSONArray("items").getJSONObject(1).put("happened_on", "2024-03-01")
        assertEquals("money_february", month.page(boundary, "餐费").rows.single().id)
        val timeline=android.net.Uri.parse(filter.copy(period = BrowsePeriod.All).path("","a+:/"))
        assertEquals("/api/timeline",timeline.path)
        assertEquals(zone.id,timeline.getQueryParameter("time_zone"))
        assertEquals("money",timeline.getQueryParameter("domains"))
        assertEquals("a+:/",timeline.getQueryParameter("cursor"))
        val body=page(listOf("money_record_a","money_record_b"),"next_fixture")
        val rows=body.getJSONArray("items")
        rows.getJSONObject(0).put("happened_at","2026-11-14T16:05:00Z").put("batch_id","source_batch")
        rows.getJSONObject(1).put("happened_on","2026-11-14")
        val result=filter.page(body,"")
        assertEquals("next_fixture",result.next)
        assertEquals("money_record_a",result.rows.single().target?.id)
        assertEquals("source_batch",result.rows.single().batch)
        assertTrue(result.rows.single().subtitle.contains("2026-11-15"))
    }

    @Test fun timelineOnlyFormatsRealMoneyTimestamps() {
        val body = page(listOf("money_record_a", "money_record_b"), null)
        body.getJSONArray("items").getJSONObject(0).put("has_exact_time", true)
            .put("happened_at", "2026-11-21T12:30:00+09:00")
        val day = readDaySlice(body, date, zone)
        assertEquals(listOf("11:30", null), day.items.map { it.time })
    }

    @Test fun recentRecordsAndSearchFormatWeightsFromOlderServers() {
        val body = page(listOf("raw_weight_fixture"), null)
            .put("authorized_domains", JSONArray(listOf("health")))
        body.getJSONArray("items").getJSONObject(0)
            .put("domain", "health").put("kind", "observation")
            .put("title", "身体测量 · 68.399989 kg · 3 项指标")
            .put("supporting", "weight 68.399989 kg · body_fat 22.123456 % · lab_value 0.123400 mg")
            .remove("amount")
        val recent = readDaySlice(body, date, zone).items.single().collectionRow()
        assertEquals("身体测量 · 68.4 kg · 3 项指标", recent.title)
        assertEquals("raw_weight_fixture", recent.target?.id)
        val search = LifeCollection.Search.page(body, "体重").rows.single()
        assertEquals(recent.title, search.title)
        assertEquals("weight 68.4 kg · body_fat 22.12 % · lab_value 0.1234 mg", search.supporting)
    }

    @Test fun utcDaysFromOlderServersUseLocalMidnightForObservedInstantsAndKeepOriginalCalendarFacts() {
        val body=page(listOf("capture_fixture","meal_fixture_1"),null)
        val rows=body.getJSONArray("items")
        rows.getJSONObject(0).put("domain","library").put("kind","activity_capture")
            .put("happened_at","2026-11-20T16:30:00Z").put("happened_on","2026-11-20")
        rows.getJSONObject(1).put("domain","meals").put("kind","meal")
            .put("happened_at","2026-11-20T16:30:00Z").put("happened_on","2026-11-20")
        val filter=LifeBrowseFilter(true,"",BrowsePeriod.Today,date,zone)
        val result = filter.page(body.put("truncated", true), "")
        val capture = result.rows.single()
        assertTrue(result.limited)
        assertEquals("2026-11-20", rows.getJSONObject(0).getString("happened_on"))
        assertEquals("capture_fixture",capture.id)
        assertTrue(capture.subtitle.contains("2026-11-21"))
        assertEquals("meal_fixture_1",filter.copy(today=date.minusDays(1)).page(body,"").rows.single().id)
    }

    @Test fun anniversaryRowsRetainParentAndHideRevokedDomains() {
        val json=page(listOf("reservation_fixture","meal_hidden"),null)
        json.put("authorized_domains",JSONArray(listOf("travel")))
        json.getJSONArray("items").getJSONObject(0).put("domain","travel").put("kind","reservation")
            .put("record_id","trip_fixture").put("years_ago",2)
        json.getJSONArray("items").getJSONObject(1).put("domain","meals").put("years_ago",1)
        val (age,row)=readLifeMemories(json,date,zone).single()
        assertEquals(2,age)
        assertEquals(DayRecordTarget("travel","reservation","reservation_fixture","trip_fixture"),row.detail)
        assertTrue(dayPath(date,zone,null,true).contains("view=facts"))
    }

    @Test fun paginationPreservesOriginalCurrencyAndOnlyShowsAuthorizedFieldsAndRealTimes() {
        val first = readDaySlice(page(listOf("a", "b"), "a+:/"), date, zone)
        val next = readDaySlice(page(listOf("b", "c"), null), date, zone)
        val result = first.append(next)
        assertEquals(3, result.items.size)
        assertEquals("8.5 EUR", result.items.first().amount)
        assertNull(result.items.first().time)
        assertTrue(result.items.all { it.related.isEmpty() })
        assertEquals("/api/life/day?view=events&date=2026-11-21&time_zone=Asia%2FShanghai&limit=30&cursor=a%2B%3A%2F",
            dayPath(date, zone, first.next))
        val updated = page(listOf("a"), null)
        updated.getJSONArray("items").getJSONObject(0).put("kind", "action_completion").put("domain", "plans")
        assertTrue(readDaySlice(updated, date, zone).items.isEmpty())
        updated.put("authorized_domains", JSONArray(listOf("plans")))
        assertEquals("00:00", readDaySlice(updated, date, zone).items.single().time)
    }

    @Test fun continuationCannotMergeDataAcrossSnapshotsPermissionsOrDates() {
        val first = readDaySlice(page(listOf("a"), "next"), date, zone)
        val changed = readDaySlice(page(listOf("b"), null), date, zone)
        for (other in listOf(changed.copy(domains = emptySet()), changed.copy(asOf = "other"), changed.copy(date = date.plusDays(1)))) {
            assertThrows(IllegalStateException::class.java) { first.append(other) }
        }
        assertThrows(IllegalStateException::class.java) { readDaySlice(page(listOf("b"), null), date.plusDays(1), zone) }
    }

    @Test fun mealOpensItsOwnRecordedDateAndDetailRejectsADifferentObject() {
        val body = page(listOf("meal_abcdefgh"), null)
        body.put("authorized_domains", JSONArray(listOf("meals")))
        body.getJSONArray("items").getJSONObject(0).put("kind", "meal").put("domain", "meals").put("title", "lunch")
        val meal = readDaySlice(body, date, zone).items.single()
        val target = requireNotNull(meal.detail)
        assertEquals("午餐", meal.title)
        assertEquals("/api/life/records/meal_abcdefgh?sections=meal", target.path)
        val response = JSONObject().put("meal_id", target.id).put("state", "active").put("occurred_on", "2026-11-20")
        assertEquals(date.minusDays(1), target.readDetail(response).mealDate)
        assertThrows(IllegalStateException::class.java) { target.readDetail(response.put("meal_id", "meal_other_id")) }
        val standalone = DayRecordTarget("travel", "visit", "visit_abcdefgh", null)
        assertEquals("/api/travel/visits/visit_abcdefgh", standalone.path)
        val visit = JSONObject().put("id", "visit_abcdefgh").put("trip_id", JSONObject.NULL).put("place_name", "图书馆")
        assertEquals("图书馆", standalone.readDetail(visit).title)
        assertThrows(IllegalStateException::class.java) { standalone.readDetail(visit.put("trip_id", "trip_abcdefgh")) }
        assertNull(DayRecordTarget("health", "measurement", "../record", null).path)
    }

    @Test fun eventDetailShowsOnlyTheSelectedNestedRecord() {
        val target = DayRecordTarget("travel", "reservation", "reservation_two", "trip_example")
        val trip = JSONObject().put("id", "trip_example").put("title", "北方行程").put("time_zone", "Asia/Shanghai")
        val reservations = JSONArray().put(JSONObject().put("id", "reservation_one").put("title", "第一程"))
            .put(JSONObject().put("id", "reservation_two").put("title", "第二程").put("starts_at", "2026-11-20T22:30:00Z"))
        val json = JSONObject().put("trip", trip).put("reservations", reservations)
        val detail = target.readDetail(json)
        assertEquals("第二程", detail.title)
        assertTrue("开始" to "2026-11-21 06:30" in detail.fields)
        assertThrows(IllegalStateException::class.java) { target.copy(id = "reservation_missing").readDetail(json) }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-mdpi", application = ShadowApp::class,
    instrumentedPackages = ["androidx.security.crypto", "com.shadow.life"],
    shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class, JournalTestKeys::class])
class LifeTimelineReturnTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun openingARecordOnPageTwoReturnsToTheSamePlaceAndRetriesInterruptedPages() {
        val app = ui.activity.application as ShadowApp
        val date = LocalDate.parse("2026-11-21")
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val paths = CopyOnWriteArrayList<String>()
        val failNext = AtomicBoolean(true)
        val memoriesRequested = AtomicBoolean(false)
        val worker = thread(isDaemon = true) {
            try {
                while (!server.isClosed) server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    val path = android.net.Uri.parse(reader.readLine().split(" ")[1])
                    while (!reader.readLine().isNullOrEmpty()) { /* drain request headers */ }
                    val body = JSONObject().put("date", date.toString()).put("time_zone", ZoneId.systemDefault().id)
                        .put("authorized_domains", JSONArray(listOf("money"))).put("as_of", "fixture").put("total", 60)
                    var status = 200
                    val rows = JSONArray()
                    if (path.path == "/api/life/day") {
                        val after = path.getQueryParameter("cursor")
                        paths += after ?: "first"
                        if (after != null && failNext.getAndSet(false)) status = 503
                        val start = if (after == null) 0 else 30
                        repeat(30) {
                            rows.put(JSONObject().put("domain", "money").put("kind", "money_entry")
                                .put("id", "money_item_${start + it}").put("title", "Record ${start + it}").put("related", JSONArray()))
                        }
                        body.put("next_cursor", if (after == null) "page2" else JSONObject.NULL)
                    } else if (path.path == "/api/life/memories") {
                        memoriesRequested.set(true)
                        rows.put(JSONObject().put("domain", "money").put("kind", "money_entry")
                            .put("id", "money_memory").put("title", "去年买的书").put("years_ago", 1))
                    }
                    val bytes = body.put("items", rows).toString().toByteArray()
                    val output = socket.getOutputStream()
                    output.write("HTTP/1.1 $status Response\r\nConnection: close\r\nContent-Length: ${bytes.size}\r\n\r\n".toByteArray())
                    output.write(bytes)
                }
            } catch (closed: SocketException) {
                if (!server.isClosed) throw closed
            }
        }
        try {
            val owner = testLifeSession(app, "day-reader").copy(apiBase = "http://127.0.0.1:${server.localPort}")
            app.sessions.save(owner)
            var opened: android.content.Intent? = null
            ui.setContent { BotTheme { LifeTimelineScreen({}, {}, date) { opened = it } } }
            fun awaitText(text: String) {
                try {
                    ui.waitUntil(15_000) {
                        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                        ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
                    }
                } catch (failure: ComposeTimeoutException) {
                    throw AssertionError("找不到 $text，已收到请求 ${paths.toList()}\n${ui.onRoot().printToString()}", failure)
                }
            }
            awaitText("当日记录 · 60")
            assertTrue(!memoriesRequested.get())
            ui.onNodeWithContentDescription("搜索生活记录").performClick()
            assertEquals(LifeCollectionsActivity::class.java.name, opened?.component?.className)
            assertEquals(LifeCollection.Search.name, opened?.getStringExtra("section"))
            assertEquals(date.toString(), opened?.getStringExtra("refundDate"))
            ui.onNodeWithText("往年今日").performClick()
            awaitText("去年买的书")
            ui.onNodeWithText("去年买的书").performClick()
            assertEquals("money_memory", opened?.getStringExtra("id"))
            ui.onNodeWithText("收起往年今日").performClick()
            ui.onNodeWithText("去年买的书").assertDoesNotExist()
            val list = ui.onNode(hasScrollToIndexAction())
            list.performScrollToNode(hasText("Record 0"))
            ui.onNodeWithText("Record 0").assertIsDisplayed()
            list.performScrollToNode(hasText("加载更多"))
            ui.onNodeWithText("加载更多").performClick()
            ui.waitUntil(10_000) { ui.onAllNodesWithText("重新读取").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Record 29").assertIsDisplayed()
            ui.onNodeWithText("重新读取").performScrollTo().assertIsDisplayed().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            ui.waitUntil(10_000) {
                ui.waitForIdle()
                paths.count { it == "page2" } == 2
            }
            ui.waitForIdle()
            list.performScrollToNode(hasText("Record 41"))
            ui.onAllNodesWithText("查看详情")[1].performClick()
            val number = requireNotNull(opened?.getStringExtra("id")).removePrefix("money_item_").toInt()
            assertTrue(number >= 30)
            ui.onNodeWithText("Record $number").assertIsDisplayed()

            ui.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
            ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            ui.waitUntil(10_000) {
                ui.waitForIdle()
                paths.count { it == "page2" } == 3
            }
            ui.waitUntil(10_000) { ui.onAllNodesWithText("Record $number").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Record $number").assertIsDisplayed()
            assertEquals(listOf("first", "page2", "page2", "first", "page2"), paths.toList())
        } finally {
            server.close()
            worker.join(3000)
        }
    }

    @Test fun aRejectedContinuationWithdrawsAllEarlierRowsAndRestartsFromTheFirstPage() {
        val date = LocalDate.of(2026, 11, 21)
        val requests = mutableListOf<String?>()
        var allowed = true
        ui.setContent { BotTheme { DayEventList(date, {}, {}) { cursor ->
            requests += cursor
            if (cursor != null) {
                allowed = false
                throw LifeHttpFailure(403, "读取权限已变化")
            }
            val row = DayEvent("private", "饮食", "旧记录", null, null, emptyList())
            DaySlice(date, "now", if (allowed) setOf("meals") else emptySet(), if (allowed) 1 else 0,
                if (allowed) listOf(row) else emptyList(), if (allowed) "next" else null)
        } } }
        val list = ui.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("加载更多"))
        ui.onNodeWithText("加载更多").performClick()
        ui.onNodeWithText("读取权限已变化").assertExists()
        ui.onNodeWithText("旧记录").assertDoesNotExist()
        ui.onNodeWithText("重新读取").performScrollTo().assertIsDisplayed().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        ui.onNodeWithText("当前账号没有已授权的领域。").assertExists()
        assertEquals(listOf(null, "next", null), requests)
    }
}
