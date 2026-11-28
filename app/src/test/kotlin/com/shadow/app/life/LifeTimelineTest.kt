package com.shadow.app.life

import android.app.Application
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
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

    @Test fun paginationPreservesOriginalCurrencyAndOnlyShowsAuthorizedFieldsAndRealTimes() {
        val first = readDaySlice(page(listOf("a", "b"), "a+:/"), date, zone)
        val next = readDaySlice(page(listOf("b", "c"), null), date, zone)
        val result = first.append(next)
        assertEquals(3, result.items.size)
        assertEquals("8.50 EUR", result.items.first().amount)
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
