package com.shadow.app.life

import android.app.Application
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LifeJournalTest {
    private val day = LocalDate.parse("2026-11-21")
    private val zone = ZoneId.of("Asia/Shanghai")
    private val id = journalCommandId("04c39ef5-6e9b-4f62-bbba-2e8d498c1812")

    @Test fun optionalWeightNoteIsTrimmedAndBlankIsOmitted() {
        assertEquals("晨起", JournalCommand.weight(day, zone, "62", " 晨起 ").input.getString("note"))
        assertFalse(JournalCommand.weight(day, zone, "62", " ").input.has("note"))
    }

    @Test fun writesUseThePublicCommandContractAndKeepUnknownQuantitiesAndTimesUnspecified() {
        val meal = JournalCommand.meal(day, zone, "lunch", listOf(" 米饭 ", "豆腐"), " 少盐 ")
        val envelope = meal.envelope(id)
        assertEquals("shadow.command", envelope.getString("protocol"))
        assertEquals("life.record_meal", envelope.getString("capability"))
        assertEquals(id, envelope.getString("command_id"))
        val input = envelope.getJSONObject("input")
        assertEquals("2026-11-21", input.getString("occurred_on"))
        assertEquals(zone.id, input.getString("time_zone"))
        assertEquals("少盐", input.getString("note"))
        assertEquals(setOf("name"), input.getJSONArray("items").getJSONObject(0).keys().asSequence().toSet())
        assertFalse(input.has("occurred_at"))
        val weight = JournalCommand.weight(day, zone, "069.250").envelope(id)
        assertEquals("health.record_measurement", weight.getString("capability"))
        assertEquals("69.25", weight.getJSONObject("input").getString("value"))
        assertEquals("weight", weight.getJSONObject("input").getString("metric"))
        assertEquals("kg", weight.getJSONObject("input").getString("unit"))
        for (bad in listOf("0", "-1", "1e99999", "70.1234567", "NaN")) {
            assertThrows(IllegalArgumentException::class.java) { JournalCommand.weight(day, zone, bad) }
        }
        assertThrows(IllegalArgumentException::class.java) { JournalCommand.meal(day, zone, "lunch", listOf(" "), "") }
    }

    @Test fun readsOnlyTheRequestedDayAcrossCursorsAndRejectsRepeatedCursors() = runBlocking {
        fun row(id: String, on: LocalDate) = JSONObject().put("id", id).put("occurred_on", on.toString())
            .put("meal_type", "lunch").put("items", JSONArray().put(JSONObject().put("name", "米饭")
                .put("quantity", "1").put("unit", "碗"))).put("note", JSONObject.NULL)
        val first = JSONObject().put("items", JSONArray().put(row("meal_1", day)).put(row("meal_old", day.minusDays(1))))
            .put("next_cursor", "x+y=/")
        val second = JSONObject().put("items", JSONArray().put(row("meal_1", day)).put(row("meal_2", day))).put("next_cursor", JSONObject.NULL)
        val urls = mutableListOf<String>()
        val meals = readJournalMeals(day) { path ->
            urls.add(path)
            if (urls.size == 1) first else second
        }
        assertEquals(listOf("meal_1", "meal_2"), meals.map { it.id })
        assertEquals(JournalFood("米饭", "1", "碗"), meals.first().foods.single())
        assertNull(meals.first().note)
        assertEquals("/api/meals?occurred_on=2026-11-21&limit=100&cursor=x%2By%3D%2F", urls.last())
        val failure = runCatching { readJournalMeals(day) { first } }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
    }

    @Test fun chartUsesLastDailyMeasurementButHistoryKeepsEverySupportedSample() = runBlocking {
        val rows = JSONArray()
        fun point(id: String, date: String, value: String, unit: String) {
            rows.put(JSONObject().put("id", id).put("occurred_on", date).put("value", value).put("unit", unit))
        }
        point("out-of-range", "2026-10-22", "50", "kg")
        point("g", "2026-10-23", "65000", "g")
        point("manual", "2026-11-21", "70", "kg")
        point("scale", "2026-11-21", "150", "lb")
        point("unknown", "2026-11-21", "5", "unknown")
        val result = readJournalWeights(day) { url ->
            assertEquals("/api/health/trend?metric_key=weight&from=2026-10-23&to=2026-11-21&limit=1000", url)
            JSONObject().put("metric_key", "weight").put("points", rows).put("coverage", JSONObject().put("truncated", true))
        }
        assertEquals(listOf("g", "manual", "scale"), result.measurements.map { it.id })
        assertEquals(listOf("g", "scale"), result.days.map { it.id })
        assertEquals(65.0, result.days.first().kilograms, 0.0)
        assertEquals(68.0388555, result.days.last().kilograms, 0.000001)
        assertEquals(1, result.otherUnits)
        assertTrue(result.truncated)
        val late = JournalWeight("late", day, 70.0, "2026-11-21T20:30:00Z")
        assertEquals("2026-11-21 · 本机时间 2026-11-22 04:30:00", late.timeLabel(zone))
        assertEquals("2026-11-21 20:30:00", late.timeLabel(ZoneId.of("UTC")))
    }

    @Test fun mealListKeepsOnlyReadableImageReferencesFromThatMeal() = runBlocking {
        val page = JSONObject("""{
            "items": [
                {"id":"meal_breakfast","occurred_on":"$day","meal_type":"breakfast","items":[],"sources":[
                    {"kind":"image","role":"order_screenshot","asset_version_id":"assetv_order"},
                    {"kind":"image","role":"evidence","asset_version_id":"assetv_breakfast"},
                    {"kind":"image","role":"meal_photo","asset_version_id":"assetv_breakfast"},
                    {"kind":"text","role":"evidence","asset_version_id":"assetv_text"},
                    {"kind":"image","role":"evidence","asset_version_id":"../../other"},
                    {"kind":"image","role":"meal_photo","asset_version_id":null}
                ]},
                {"id":"meal_lunch","occurred_on":"$day","meal_type":"lunch","items":[]}
            ]
        }""")
        val meals = readJournalMeals(day) { page }
        assertEquals(listOf(MealSource("餐照", "assetv_breakfast", isMealPhoto = true), MealSource("订单截图", "assetv_order")), meals.first().photos)
        assertTrue(meals.last().photos.isEmpty())
    }

    @Test fun moneyUsesTheOriginalCurrencySourceScaleAndOptionalDescriptions() {
        val cny = LifeMoneyInput(day, "expense", "008.5", "cny", " 商户 ", "餐饮", "午餐").command(zone)
        assertEquals("money.record_entry", cny.capability)
        assertEquals("8.50", cny.input.getString("amount"))
        assertEquals("商户", cny.input.getString("counterparty"))
        assertEquals("餐饮", cny.input.getString("category"))
        assertEquals("午餐", cny.input.getString("note"))
        assertFalse(cny.input.has("source_scale"))
        val foreign = LifeMoneyInput(day, "income", "12.3250", "usd").command(zone)
        assertEquals("money.record_foreign_entry", foreign.capability)
        assertEquals("income", foreign.input.getString("entry_type"))
        assertEquals("12.3250", foreign.input.getString("amount"))
        assertEquals(4, foreign.input.getInt("source_scale"))
        assertFalse(foreign.input.has("conversion"))
        assertFalse(foreign.input.has("counterparty"))
        assertEquals("12.325 USD", lifeMoneyText("12.325000", "USD"))
        assertEquals("8.5 CNY", lifeMoneyText("8.500000", "CNY"))
        assertEquals("500 JPY", lifeMoneyText("500.000000", "JPY"))
        for ((amount, currency) in listOf("0" to "JPY", "1.345" to "CNY", "1" to "XYZZ", "-3" to "EUR")) {
            assertThrows(IllegalArgumentException::class.java) { LifeMoneyInput(day, "expense", amount, currency).command(zone) }
        }
    }
}
