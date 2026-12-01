package com.shadow.app.life

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class LifeReviewTest {
    private val day=LocalDate.parse("2026-11-29")
    private val zone=ZoneId.of("Asia/Tokyo")
    @Test fun sundayBelongsToPreviousMondayAndAnExistingWeeksEvidenceSurvivesAnOutcomeChange() {
        val project=JSONObject().put("kind","life_project").put("id","project_original")
        val base=JSONObject().put("id","intention_original").put("revision",5).put("statement","晚饭后走十分钟")
            .put("project_ref",project).put("minutes",10)
        val d=reviewDraft(ReviewEdit.Week,base,day,zone).put("goal_outcome","not_done")
        val input=reviewCommand(ReviewEdit.Week,d).input
        assertEquals("wellness.week.2026-11-23",input.getString("key"))
        assertEquals("2026-11-30",input.getString("valid_to_exclusive"))
        assertEquals(5,input.getInt("expected_revision"));assertEquals(10,input.getInt("minutes"))
        assertEquals("project_original",input.getJSONObject("project_ref").getString("id"))
        assertEquals("not_done",input.getString("goal_outcome"))
    }
    @Test fun clinicalResultsKeepQualitativeTextOriginalSourceAndEpisodeTracksInItsOwnTimeZone() {
        val base=JSONObject().put("id","labobs_existing").put("revision",3).put("report_id","library_original").put("report_revision",2)
            .put("raw_name","一个指标").put("value","弱阳性").put("reference","以报告为准").put("page",2).put("tested_on","2026-11-29")
        val lab=reviewCommand(ReviewEdit.Lab,reviewDraft(ReviewEdit.Lab,base,day,zone)).input
        assertEquals("弱阳性",lab.getString("value"));assertEquals("library_original",lab.getString("report_id"))
        assertEquals(2,lab.getInt("report_revision"));assertFalse(lab.has("unit"))
        val d=reviewDraft(ReviewEdit.Episode,null,day,zone).put("title","不适").put("started_at","2026-11-29T23:40")
            .put("ended_on","2026-11-30").put("ended_at","2026-11-30T00:20")
        d.getJSONArray("points").put(episodePoint("2026-11-30T00:05",zone,"0","好转"))
        val episode=reviewCommand(ReviewEdit.Episode,d).input
        assertEquals("2026-11-29T15:05:00Z",episode.getJSONArray("points").getJSONObject(0).getString("at"))
        assertEquals(0,episode.getJSONArray("points").getJSONObject(0).getInt("severity"))
        assertThrows(IllegalArgumentException::class.java) { reviewCommand(ReviewEdit.Episode,d.put("ended_at","2026-11-30T00:01")) }
    }
    @Test fun linkedOccurrencesAndZeroMorningScoresAreNeverConvertedIntoMadeUpDatesOrMissingValues() {
        val old=JSONObject().put("event_id","interval_existing").put("id","occurrence_existing").put("revision",9)
            .put("source_kind","owned_item_event").put("source_id","event_owneditem").put("occurred_on","2026-11-01")
        val c=reviewCommand(ReviewEdit.Occurrence,reviewDraft(ReviewEdit.Occurrence,old,day,zone)).input
        assertFalse(c.has("occurred_on"));assertEquals("event_owneditem",c.getString("source_id"));assertEquals(9,c.getInt("expected_revision"))
        val morning=JSONObject().put("wake_date","2026-11-28").put("checkin",JSONObject().put("revision",2).put("energy_level",0))
        val m=reviewCommand(ReviewEdit.Morning,reviewDraft(ReviewEdit.Morning,morning,day,zone),Instant.EPOCH).input
        assertEquals("2026-11-28",m.getString("wake_date"));assertEquals(0,m.getInt("energy_level"))
        assertTrue(m.isNull("sleep_quality"));assertEquals(2,m.getInt("expected_revision"))
    }
    @Test fun receiptSeparatesParentFromChildAndAgendaOpensExactOriginalProjectAction() {
        val cmd="cmd_shadow_journal_synthetic";val input=JSONObject().put("event_id","interval_existing")
        val json=JSONObject().put("protocol","shadow.execution-result").put("status","committed").put("capability","life.record_occurrence")
            .put("command_id",cmd).put("actual_values",JSONObject().put("event_id","interval_existing").put("occurrence_id","occurrence_existing").put("revision",2))
            .put("resources",JSONArray().put(JSONObject().put("type","interval_occurrence").put("id","occurrence_existing").put("revision",2)))
        assertEquals(ReviewCommit("occurrence_existing",2,"interval_existing"),reviewCommit(ReviewEdit.Occurrence,cmd,input,json))
        assertThrows(IllegalArgumentException::class.java){reviewCommit(ReviewEdit.Occurrence,cmd,input.put("event_id","interval_foreign"),json)}
        assertEquals(DayRecordTarget("plans","action_completion","action_original","project_original"),agendaProject(JSONObject()
            .put("source_kind","project_action").put("source_id","action_original")
            .put("target",JSONObject().put("kind","project").put("id","project_original").put("project_id","project_original"))))
    }
}
