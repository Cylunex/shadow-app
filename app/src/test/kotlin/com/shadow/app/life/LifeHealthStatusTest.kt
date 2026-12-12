package com.shadow.app.life

import com.shadow.app.ShadowTone
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LifeHealthStatusTest {
    private val defaults = HomeHealthSettings(emptySet(), emptyMap())
    private val preferences = defaults.copy(custom = mapOf(
        "weight" to HomeHealthRange(55.0, 70.0, "kg", "自定参考"),
        "steps" to HomeHealthRange(5000.0, null, "步", "自定目标"),
        "heart_rate" to HomeHealthRange(65.0, 80.0, "bpm", "自定参考"),
        "active_calories" to HomeHealthRange(200.0, null, "kcal", "自定目标"),
        "sleep_minutes" to HomeHealthRange(400.0, 500.0, "分钟", "自定参考"),
    ))

    @Test fun rangeAndOneSidedGoalRespectTheirOwnBoundaries() {
        assertEquals(HealthStatus.Below, defaults.status("bmi", 18.4, "kg/m²"))
        assertEquals(HealthStatus.Normal, defaults.status("bmi", 18.5, "kg/m²"))
        assertEquals(HealthStatus.Above, defaults.status("bmi", 24.0, "kg/m²"))
        assertEquals(HealthStatus.Normal, preferences.status("weight", 70.0, "kg"))
        assertEquals(HealthStatus.Above, preferences.status("weight", 70.1, "kg"))
        assertEquals(HealthStatus.Insufficient, defaults.status("sleep_minutes", 419.0, "分钟"))
        assertEquals(HealthStatus.Within, defaults.status("sleep_minutes", 630.0, "分钟"))
        assertEquals(HealthStatus.Excess, preferences.status("sleep_minutes", 501.0, "分钟"))
        assertEquals(HealthStatus.NotMet, preferences.status("steps", 0.0, "步"))
        assertEquals(HealthStatus.Met, preferences.status("steps", 5000.0, "步"))
        assertEquals(HealthStatus.Met, preferences.status("steps", 15000.0, "步"))
        assertEquals("已达目标 · 自定目标", preferences.annotation("steps", 5000.0, "步"))
        assertEquals(ShadowTone.Blue, HealthStatus.NotMet.tone)
        assertEquals(ShadowTone.Green, HealthStatus.Normal.tone)
        assertEquals(ShadowTone.Orange, HealthStatus.Excess.tone)
    }

    @Test fun showOnlyReferenceLinesInsideTheMeasuredAxisWithMatchingUnits() {
        val weight = preferences.scale("weight")!!
        assertEquals(listOf(55.0, 70.0), weight.chartBoundaries("kg", 54.0, 71.0))
        assertEquals(listOf(70.0), weight.chartBoundaries("KG", 65.0, 71.0))
        assertTrue(weight.chartBoundaries("lb", 40.0, 90.0).isEmpty())
        assertTrue(weight.chartBoundaries("kg", 65.0, 65.0).isEmpty())
        assertTrue(weight.chartBoundaries("kg", 61.0, 67.0).isEmpty())
        assertEquals(listOf(5000.0), preferences.scale("steps")!!.chartBoundaries("步", 10.0, 5500.0))
    }

    @Test fun matchOnlyEnabledBodyMetricsAndAcceptCommonNames() {
        assertEquals(bodyMetrics, matchingBodyMetrics(bodyMetrics, " "))
        assertEquals(listOf("blood_pressure_systolic", "blood_pressure_diastolic"),
            matchingBodyMetrics(bodyMetrics, "血压").keys.toList())
        assertEquals("blood_pressure_systolic", matchingBodyMetrics(bodyMetrics, "高压").keys.single())
        assertEquals("blood_glucose", matchingBodyMetrics(bodyMetrics, "血糖").keys.single())
        assertEquals("bmi", matchingBodyMetrics(bodyMetrics, " Bmi ").keys.single())
        assertTrue(matchingBodyMetrics(bodyMetrics - "spo2", "血氧").isEmpty())
    }

    @Test fun noAssessmentWithoutMatchingReferenceAndFiniteValue() {
        assertNull(defaults.status("weight", 150.0, "kg"))
        assertNull(preferences.status("weight", 123.0, "lb"))
        assertNull(preferences.status("heart_rate", null, "bpm"))
        assertNull(preferences.status("heart_rate", Double.NaN, "bpm"))
        assertNull(preferences.status("heart_rate", Double.POSITIVE_INFINITY, "bpm"))
        assertNull(preferences.status(providerMetricKey("heart_rate", "samsung:daily_min"), 40.0, "bpm"))
        val generic = defaults.copy(custom = mapOf("lab_value" to HomeHealthRange(2.0, 5.0, "U", "自定参考")))
        assertNull(generic.status("lab_value", 20.0, "U"))
        assertNull(energyStatus("unknown"))
        assertEquals(HealthStatus.AboveTarget, energyStatus("above"))
        assertEquals(HealthStatus.BelowTarget, energyStatus("below"))
        assertEquals(HealthStatus.OnTarget, energyStatus("within"))
    }

    @Test fun displayDoesNotRoundAcrossAnAssessmentBoundary() {
        assertEquals("23.999", "23.999".healthNumberText("bmi", defaults, "kg/m²"))
        assertEquals("23.99", "23.994".healthNumberText("bmi", defaults, "kg/m²"))
        assertEquals("70.001", "70.001".healthNumberText("weight", preferences, "kg"))
        assertEquals("70", "70.001".healthNumberText("weight", preferences, "lb"))
    }

    @Test fun homeMatchesEachVisibleValueAndUsesSleepTotalIncludingNaps() {
        val raw = JSONObject("""{"occurred_on":"2026-11-30","result":{
            "facts":[{"kind":"measurement","id":"measure_first","key":"weight","value":"51","unit":"kg"},
                {"kind":"measurement","id":"measure_second","key":"weight","value":"73","unit":"kg"}],
            "activity":{"steps":5300,"active_minutes":12,"calories_kcal":120},"workouts":[],
            "sleep":{"id":"sleep_first","total_minutes":360,"total_day_minutes":410,
                "naps":[{"id":"sleep_nap","total_minutes":50}]}}}""")
        val cards = homeHealthCards(raw, LocalDate.parse("2026-11-30"), preferences.copy(hidden = setOf("active_minutes")))
        assertEquals(listOf(HealthStatus.Below, HealthStatus.Above), cards.getValue(HomeSection.Body).lines.map { it.healthStatus })
        assertEquals(listOf(HealthStatus.Met, HealthStatus.NotMet), cards.getValue(HomeSection.Activity).healthStatuses)
        assertEquals(listOf(HealthStatus.Normal), cards.getValue(HomeSection.Sleep).healthStatuses)
        assertTrue(cards.getValue(HomeSection.Sleep).lines.all { it.healthStatus == null })
    }

    @Test fun labsUseOnlyThisReportsUnambiguousNumericRange() {
        fun result(value: String, range: String, unit: String = "U") =
            labStatus(JSONObject().put("value", value).put("reference", range).put("unit", unit))
        assertEquals(HealthStatus.Below, result("0.999", "1.0 ~ 2.0"))
        assertEquals(HealthStatus.Within, result("2", "1–2 U"))
        assertEquals(HealthStatus.Above, result("2.0000000001", "1-2"))
        assertEquals(HealthStatus.Above, result("2", "<2"))
        assertEquals(HealthStatus.Within, result("2", "≤ 2"))
        assertEquals(HealthStatus.Below, result("2", "> 2"))
        assertNull(result("1", "3-1"))
        assertNull(result("弱阳性", "1-3"))
        assertNull(result("1", "1-3 mg/L"))
        assertNull(result("1", "1-3", ""))
        assertNull(result("1", "男 1-3 女 2-5"))
        assertNull(result("<1", "1-3"))
    }
}
