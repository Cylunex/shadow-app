package com.shadow.app.life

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
@Config(sdk=[34])
class LifeHealthSourcesTest {
    @Test fun sleepUsesReportedIntervalsAcrossMidnightAndDoesNotInventMissingStages() {
        val fact=JSONObject().put("time_zone","Asia/Tokyo").put("stage_intervals",JSONArray()
            .put(JSONObject().put("start","2026-11-29T14:50:00Z").put("end","2026-11-29T15:10:00Z").put("stage","deep"))
            .put(JSONObject().put("start","2026-11-29T15:10:00Z").put("end","2026-11-29T15:25:00Z").put("stage","unknown")))
        assertEquals(listOf("深睡" to "11-29 23:50 至 11-30 00:10"),sleepStageLabels(fact))
        assertTrue(sleepStageLabels(JSONObject()).isEmpty())
        val row=JSONObject().put("date","2026-11-28").put("rest_revision",4).put("is_rest",false)
        val input=reviewCommand(ReviewEdit.Rest,reviewDraft(ReviewEdit.Rest,row,LocalDate.parse("2026-12-01"),ZoneId.of("Asia/Tokyo")).put("is_rest",true)).input
        assertTrue(input.getBoolean("is_rest"));assertEquals("2026-11-28",input.getString("occurred_on"));assertEquals(4,input.getInt("expected_revision"))
    }
    @Test fun reviewEvidenceAndOriginalDocumentRevisionsResolveExactSources() {
        assertEquals(DayRecordTarget("health","workout_session","workout_original",null),
            reviewEvidenceTarget(JSONObject().put("type","health_workout_session").put("id","workout_original")))
        assertNull(reviewEvidenceTarget(JSONObject().put("type","unknown").put("id","unverified_id")))
        val old=JSONObject().put("library_item_id","library_original").put("role","warranty").put("library_revision",2).put("title","原保修凭证")
        val docs=JSONArray().put(old)
        val row=JSONObject().put("id","owned_item_existing").put("revision",9).put("ownership_state","owned").put("name","自行车").put("documents",docs)
        val before=managedFields(ManagedEdit.Item,row,null,LocalDate.now());val zone=ZoneId.of("UTC")
        assertFalse(managedCommand(ManagedEdit.Item,row,null,before+("name" to "通勤车"),zone).input.has("documents"))
        val added=JSONObject().put("library_item_id","library_repair").put("role","repair").put("library_revision",1).put("title","维修订单")
        val after=before+("documents" to JSONArray().put(old).put(added).toString())
        val command=managedCommand(ManagedEdit.Item,row,null,after,zone)
        val written=command.input.getJSONArray("documents")
        assertEquals(2,written.length());assertEquals(2,written.getJSONObject(0).getInt("library_revision"))
        assertFalse(written.getJSONObject(1).has("title"));assertEquals(9,command.input.getInt("expected_revision"))
        assertThrows(IllegalArgumentException::class.java){itemDocumentPayload(JSONArray().put(old).put(old).toString())}
    }
}
