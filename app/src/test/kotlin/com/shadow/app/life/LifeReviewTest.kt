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
    @Test fun periodsRespectWeekStartsLeapMonthsAndCrossMonthDurations() {
        val p = reviewPresets(LocalDate.parse("2024-03-31"))
        assertEquals("2024-03-25",p.getValue("近七天").start.toString())
        assertEquals("2024-03-18",p.getValue("上周").start.toString())
        assertEquals("2024-02-29",p.getValue("上月").end.toString())
        assertEquals(p.getValue("上月"),p.getValue("本月").previous())
        val partial = ReviewPeriod(LocalDate.parse("2025-01-01"),LocalDate.parse("2025-01-09"))
        assertEquals("2024-12-23",partial.previous()?.start.toString())
        assertNull(ReviewPeriod(LocalDate.of(1,1,1),LocalDate.of(1,1,1)).previous())
    }

    @Test fun snapshotsAndSameProductQueriesUseExactScopesAndNeverCompareUnrelatedRows() {
        val snapshot = JSONObject("""{"id":"review_main","revision":3,"from_on":"2026-11-01","to_on":"2026-11-30",
            "time_zone":"Asia/Shanghai","domains":["money","library"],"algorithm_version":"life-review-v1"}""")
        val period = ReviewPeriod(snapshot)
        val previous = requireNotNull(period.previous())
        val path = android.net.Uri.parse(reviewMatchPath(snapshot,previous,null))
        assertEquals("2026-10-01",path.getQueryParameter("from_on"))
        assertEquals("2026-10-31",path.getQueryParameter("to_on"))
        assertEquals("Asia/Shanghai",path.getQueryParameter("time_zone"))
        assertEquals("library,money",path.getQueryParameter("domains"))
        assertEquals("/api/life/reviews?limit=1&id=review_main&revision=1",reviewMatchPath(snapshot,period,1))
        assertEquals("/api/life/reviews?limit=20&offset=20&domain=money&on=2026-11-29",reviewListPath("money","2026-11-29",20))
        assertThrows(IllegalStateException::class.java) { requireReviewMatch(snapshot,previous,null,snapshot) }
        assertThrows(IllegalStateException::class.java) { requireReviewMatch(snapshot,period,1,snapshot) }
        val old = JSONObject(snapshot.toString()).put("revision",1).put("domains",JSONArray(listOf("library","money")))
        requireReviewMatch(snapshot,period,1,old)
        assertThrows(IllegalStateException::class.java) { requireReviewMatch(snapshot,period,1,old.put("algorithm_version","v2")) }
        val product = "冷泡茶 & 50% +"
        val exact = android.net.Uri.parse(purchasePricePath(null,product,true,50))
        assertEquals(product,exact.getQueryParameter("product"))
        assertNull(exact.getQueryParameter("query"))
        assertEquals(product,android.net.Uri.parse(purchasePricePath(null,product,false,50)).getQueryParameter("query"))
        assertEquals("/api/life/purchase-prices?limit=50&item_id=purchase_item",purchasePricePath("purchase_item",product,true,50))
        assertEquals("+0.000001",amountChange("99999999999999999.000002","99999999999999999.000001"))
        assertNull(amountChange(null,"3"))
        assertEquals("0",amountChange("20.00","20"))
        assertEquals("-3.2",amountChange("10.00","13.2"))
        assertEquals("135%",budgetUsagePercent("13.500001".toBigDecimal(),"10".toBigDecimal()))
    }

    @Test fun intervalRemindersPreserveLegacyFieldsAndCanBeEnabledOrExplicitlyCleared() {
        val source = JSONObject("""{"id":"interval_test","revision":3,"name":"更换滤芯","archived":false}""")
        fun save(d: JSONObject) = reviewCommand(ReviewEdit.Event,d).input
        val old = reviewDraft(ReviewEdit.Event,source,day,zone)
        assertFalse(save(old).has("remind_after_days"))
        source.put("cadence_summary",JSONObject().put("days",3).put("median",6))
        val current = reviewDraft(ReviewEdit.Event,source.put("remind_after_days",90),day,zone)
        assertEquals(6,current.getInt("typical_days"))
        assertFalse(save(current).has("typical_days"))
        assertEquals(90,save(current).getInt("remind_after_days"))
        val clear = save(current.put("remind_after_days",""))
        assertTrue(clear.has("remind_after_days") && clear.isNull("remind_after_days"))
        assertEquals(3,clear.getInt("expected_revision"))
        assertThrows(IllegalStateException::class.java) { save(current.put("remind_after_days","3651")) }
    }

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
    @Test fun episodeSummaryRespectsZoneOrderMissingScoresAndDatePrecision() {
        val zone = ZoneId.of("Asia/Shanghai")
        val row=JSONObject().put("time_zone",zone.id).put("started_on","2026-11-13").put("started_at","2026-11-13T00:00:00Z")
        val original="2026-11-13T01:15:29.125Z"
        val note=episodePoint("2026-11-13T09:15",zone,"","8 点后  观察",original)
        assertEquals(original,note.getString("at"))
        assertFalse(note.has("severity"))
        row.put("points",JSONArray().put(note).put(episodePoint("2026-11-13T09:00",zone,"0","")).put(episodePoint("2026-11-13T08:30",zone,"6","")))
        assertEquals("2026-11-13 08:00 至 尚未结束",episodeInterval(row))
        assertEquals("进行中 · 3 条进展 · 最近评分 0/10 · 最高 6/10",episodeSummary(row))
        row.put("ended_on","2026-11-14")
        assertTrue(episodeSummary(row).contains("涉及 2 个日期"))
        row.put("duration_minutes",120)
        assertTrue(episodeSummary(row).contains("120 分钟"))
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
