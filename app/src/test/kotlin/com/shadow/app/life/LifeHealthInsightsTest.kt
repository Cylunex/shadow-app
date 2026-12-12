package com.shadow.app.life

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class) @Config(sdk=[34])
class LifeHealthInsightsTest {
    private val day=LocalDate.parse("2026-11-30")
    @Test fun weekUsesOneReadAndKeepsMissingDaysDistinctFromZero()=kotlinx.coroutines.runBlocking {
        val row=JSONObject().put("occurred_on",day.toString()).put("result",JSONObject()
            .put("sleep",JSONObject.NULL).put("activity",JSONObject().put("steps",0)))
        val rows=JSONArray().put(row)
        val data=JSONObject().put("to",day.toString()).put("days",rows)
        val paths=mutableListOf<String>()
        val week=readInsightWeek(day,{path->paths.add(path);data})
        assertEquals(listOf("/api/health/week?to=$day"),paths)
        assertEquals(7,week.size)
        assertNull(week.first().data)
        assertEquals(0,week.last().data!!.getJSONObject("activity").getInt("steps"))
        assertTrue(runCatching{parseInsightWeek(day.plusDays(1),data)}.isFailure)
        rows.put(row)
        assertTrue(runCatching{parseInsightWeek(day,data)}.isFailure)
        rows.remove(1)
        row.put("occurred_on",day.minusDays(7).toString())
        assertTrue(runCatching{parseInsightWeek(day,data)}.isFailure)
    }
    @Test fun onlyMissingEndpointFallsBackToIndividualDays()=kotlinx.coroutines.runBlocking {
        var reads=0
        val denied=runCatching{readInsightWeek(day,{reads++;throw LifeHttpFailure(403,"无权限")})}
        assertTrue(denied.isFailure)
        assertEquals(1,reads)
        reads=0
        val week=readInsightWeek(day,{reads++;throw LifeHttpFailure(404,"缺少汇总")},InsightDay(day,null))
        assertEquals(7,reads)
        assertTrue(week.all{it.data==null && it.error==null})
    }
    private fun row(i:Int,v:String,unit:String,field:String?=null)=JSONObject().put("id","sample_test_$i")
        .put("occurred_on",day.toString()).put("value",v).put("unit",unit).put("source_kind","samsung").put("original_field",field)
    private fun trend(key:String,vararg points:JSONObject)=insightTrend(key,JSONObject().put("metric_key",key)
        .put("coverage",JSONObject().put("truncated",true)).put("points",JSONArray(points.toList())))
    @Test fun typeUnitsAndProviderExtremaNeverShareALine(){
        val t=trend("temperature",row(1,"18.5","°C","skin_temperature"),row(2,"36.5","°C"),
            row(3,"39","°C","samsung:max_skin_temperature"),row(4,"98.6","°F"))
        assertEquals(4,t.series.size)
        assertEquals("39",t.series.single{it.key=="skin_temperature_max"}.points.single().text)
        assertTrue(t.truncated)
        assertEquals(2,trend("lab_value",row(1,"13","mg","A"),row(2,"65","mg","B")).series.size)
    }
    @Test fun derivedCompositionShowsBothRealInputsAndSkipsAmbiguousWeighInsOrMismatchedUnits(){
        val weight=trend("weight",row(1,"75","kg"))
        val body=trend("body_fat",row(2,"20","%"))
        val p=deriveTrend("fat_mass",weight,body).series.single().points.single()
        assertEquals("15",p.text);assertEquals("sample_test_1",p.id);assertEquals("sample_test_2",p.otherId)
        assertTrue(deriveTrend("lean_mass",weight,trend("body_fat",row(2,"20","%"),row(3,"21","%"))).series.isEmpty())
        assertTrue(deriveTrend("fat_mass",trend("weight",row(4,"160","lb")),body).series.isEmpty())
    }
    @Test fun measurementLabelsRoundWithoutChangingTrendValuesOrSmallReadings() {
        val weight = trend("weight", row(1, "68.399989", "kg")).series.single().points.single()
        assertEquals("68.4", weight.text)
        assertEquals(68.399989, weight.value, 0.0)
        assertEquals("0", "0.000000".healthNumberText())
        assertEquals("0.00125", "0.001250".healthNumberText())
        assertEquals("0.1234", "0.123400".healthNumberText("lab_value"))
    }
    @Test fun missingNutritionAndSamsungAwakeTimeKeepTheirSemantics(){
        val missing=JSONObject().put("known_total",JSONObject.NULL).put("known_items",0).put("estimated_items",0)
        assertTrue(nutrientSummary("sodium_mg",missing).contains("未记录"))
        assertTrue(nutrientSummary("sodium_mg",missing.put("known_total",0)).contains("0 mg"))
        val s=JSONObject().put("source_type","samsung").put("total_minutes",500).put("light_minutes",220).put("deep_minutes",105)
        assertNull(asleepMinutes(s));s.put("rem_minutes",100);assertEquals(425,asleepMinutes(s))
        assertEquals(500,asleepMinutes(s.put("source_type","health_connect")))
    }
}
