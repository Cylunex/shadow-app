package com.shadow.app.life

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.ShadowApp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=ShadowApp::class,instrumentedPackages=["androidx.security.crypto","com.shadow.life"],
    shadows=[TestLifeMasterKeys::class,TestLifeEncryptedPreferences::class,JournalTestKeys::class])
class LifeDietDiaryTest {
    @get:Rule val ui=createComposeRule()
    private val app get()=RuntimeEnvironment.getApplication() as ShadowApp
    private val day=LocalDate.parse("2026-11-30")
    private val zone=ZoneId.of("Asia/Shanghai")
    private fun base(date:LocalDate=day,ref:JSONObject?=null):DietDiaryBase {
        val row=JSONObject().put("date",date.toString()).put("state",if(ref==null)"unknown" else "partial").put("declaration",ref)
        return DietDiaryBase.read(date,zone,JSONObject().put("time_zone",zone.id).put("diary",JSONArray().put(row)))
    }
    @Test fun stableDeclarationRecoversFromQueueAndRejectsDifferentChoiceAgainstSameRevision() = runBlocking {
        val who=testLifeSession(app,"diary_test")
        val store=AndroidLifeJournalStore(app)
        val initial=base()
        store.enqueue(who,initial.token(who),initial.command(true))
        val restored=base()
        store.enqueue(who,restored.token(who),restored.command(true))
        assertEquals(JournalStatus.QUEUED,store.submission(who,restored.token(who)).first()?.status)
        assertTrue(runCatching{store.enqueue(who,restored.token(who),restored.command(false))}.isFailure)
        assertEquals(1,store.submissions(who).first().count{it.commandId==restored.token(who)})
        assertNotEquals(restored.token(who),base(day.plusDays(1)).token(who))
        val change=base(ref=JSONObject().put("id","intent_test_001").put("revision",2))
        val input=change.command(false).input
        assertEquals(2,input.getInt("expected_revision"));assertEquals("intent_test_001",input.getString("id"))
        assertEquals("2026-12-01",input.getString("valid_to_exclusive"));assertNotEquals(change.token(who),restored.token(who))
        val other=testLifeSession(app,"diary_other")
        assertNotEquals(restored.token(who),restored.token(other));assertNull(store.submission(other,restored.token(who)).first())
    }
    @Test fun wellnessDayOpenersUseThePickedDayAndItsOriginalRecords(){
        fun entry(date:LocalDate,withFacts:Boolean)=JSONObject().put("date",date.toString()).put("meals",if(withFacts)1 else 0)
            .put("weight",if(withFacts)JSONObject().put("kind","observation").put("id","sample_weight_001").put("unit","kg").put("value","66.199999") else null)
            .put("sleep",if(withFacts)JSONObject().put("id","sample_sleep_001").put("minutes",423) else null)
            .put("workouts",JSONObject().put("sessions",0)).put("nutrients",JSONObject().put("energy_kcal",JSONObject().put("known_items",0).put("estimated_items",0)))
        val prior=day.minusDays(1)
        val period=JSONObject().put("days",JSONArray().put(entry(prior,true)).put(entry(day,false)))
        var meals:LocalDate?=null;var open:DayRecordTarget?=null
        ui.setContent{ MaterialTheme{androidx.compose.foundation.layout.Column { WellnessDayEvidence(period,day,{meals=it},{open=it}) }} }
        ui.onNodeWithText("11-29 餐秤眠").performClick()
        ui.onNodeWithText("2026-11-29 · 1 餐").performClick();assertEquals(prior,meals)
        ui.onNodeWithText("当天体重 66.2 kg").performClick();assertEquals("sample_weight_001",open?.id);assertEquals("observation",open?.kind)
        ui.onNodeWithText("主睡眠 7小时3分").performClick();assertEquals("sample_sleep_001",open?.id)
    }
}
