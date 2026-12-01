package com.shadow.app.life

import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.ShadowApp
import com.shadow.life.handoffOwner
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=ShadowApp::class,instrumentedPackages=["androidx.security.crypto","com.shadow.life"],
    shadows=[TestLifeMasterKeys::class,TestLifeEncryptedPreferences::class,JournalTestKeys::class])
class LifeRecoverySettingsTest {
    private val app get()=RuntimeEnvironment.getApplication() as ShadowApp
    private val date="2026-11-30"

    @Test fun importedRangesCanBeChangedAndRestoredOnlyForTheirOwner(){
        val owner=testLifeSession(app,"recovery-owner-a")
        val source=app.getSharedPreferences("shadow-life-handoff-fields",0)
        val prefix=importHash(handoffOwner(owner).toString().toByteArray())+"/display/"
        val range=HomeHealthRange(55.0,75.0,"kg","旧参考")
        val imported=JSONObject().put("weight",range.json()).toString()
        source.edit().putString(prefix+"references",imported).putString(prefix+"hidden","steps,sleep_minutes").commit()
        val prefs=HomeHealthPreferences(app,owner)
        val initial=prefs.read()
        assertEquals(range,initial.custom["weight"])
        assertEquals(setOf("steps","sleep_minutes"),initial.hidden)
        assertNull(initial.annotation("weight",66.0,"lb"))
        assertTrue(initial.annotation("weight",66.0,"kg")!!.contains("旧参考"))
        val edited=HomeHealthRange(57.0,73.0,"kg","自定参考")
        prefs.update("weight",initial,true,edited)
        assertTrue(runCatching{prefs.update("weight",initial,false,range)}.isFailure)
        val newer=prefs.update("steps",initial,true,HomeHealthRange(5000.0,null,"步","自定目标"))
        assertTrue(newer.annotation("steps",5000.0,"步")!!.contains("已达目标"))
        assertEquals(edited,newer.custom["weight"])
        prefs.adopt(HandoffGroup("display/references~old",mapOf("value" to imported)))
        assertEquals(range,prefs.read().custom["weight"])
        assertEquals(setOf("sleep_minutes"),prefs.read().hidden)
        val foreign=testLifeSession(app,"recovery-owner-b")
        assertTrue(runCatching{prefs.read()}.isFailure)
        val unrelated=HomeHealthPreferences(app,foreign).read()
        assertTrue(unrelated.hidden.isEmpty() && unrelated.custom.isEmpty())
    }

    @Test fun draftChangesHaveOneStableCommandAndConflictsKeepBothSourcesSeparate(){
        val owner=testLifeSession(app,"draft-source")
        val first=HandoffGroup("draft/capture/Expense/",mapOf("primary" to "18.5","date" to date))
        val original=RecoveredEdits(app,owner,first)
        val untouched=original.read()
        val saved=original.save(untouched,untouched.copy(fields=mapOf("note" to "保留草稿")))
        val secondWindow=RecoveredEdits(app,owner,first)
        assertEquals(saved,secondWindow.read())
        assertTrue(runCatching{secondWindow.save(untouched,untouched.copy(fields=emptyMap()))}.isFailure)
        val next=secondWindow.save(saved,saved.copy(frozen="already-frozen"))
        assertEquals(first.command(owner),next.command)
        assertEquals(next,original.read())
        val version=first.copy(key=first.key+"/~changed")
        assertEquals(first.scope,version.scope)
        assertNotEquals(first.command(owner),version.command(owner))
        assertEquals(0,RecoveredEdits(app,owner,version).read().version)
        testLifeSession(app,"other-source")
        assertTrue(runCatching{original.read()}.isFailure)
    }

    @Test fun preciseTripVisitAndRefundNeverGuessAMissingOriginal()=runBlocking{
        val id="trip_original"
        val g=HandoffGroup("draft/capture/Visit/"+id,mapOf("primary" to "城门","date" to date))
        val form=recoverForm(g){path->
            assertEquals("/api/travel/trips/"+id,path)
            JSONObject().put("trip",JSONObject().put("id",id).put("time_zone","Asia/Shanghai"))
        }
        val command=form.command(form.defaults+g.values)
        assertEquals("travel.record_visit",command.capability)
        assertEquals(id,command.input.getString("trip_id"))
        assertEquals("Asia/Shanghai",command.input.getString("time_zone"))
        assertTrue(runCatching{recoverForm(g){JSONObject().put("trip",JSONObject().put("id","trip_other"))}}.isFailure)
        val missing=HandoffGroup("draft/capture/Refund/",mapOf("primary" to "1"))
        assertTrue(runCatching{recoverForm(missing){error("没有编号不应查库")}}.exceptionOrNull()?.message.orEmpty().contains("原交易编号"))
        val detached=recoverForm(HandoffGroup("draft/capture/Visit/",g.values)){error("独立到访不读旅程")}
        assertFalse(detached.command(detached.defaults+g.values).input.has("trip_id"))
    }

    @Test fun staleIntakeCannotCorrectAnotherRevisionAndMealCopyKeepsItsType()=runBlocking{
        val id="meal_original"
        val row=JSONObject().put("id","intake_fixture").put("meal_id",id).put("revision",4)
            .put("name","米饭").put("consumed_fraction","1").put("quantity","180").put("unit","g").put("energy_kcal","200").put("iron_mg","0.6")
        val raw=MealSnapshot(id,7,LocalDate.parse(date),null,"Asia/Shanghai","dinner",null).json()
            .put("meal_id",id).put("state","active").put("items",JSONArray().put(row))
        val p="draft/intake/"+id+"/intake_fixture/"
        assertTrue(runCatching{recoverForm(HandoffGroup(p+"3",emptyMap())){raw}}.exceptionOrNull()?.message.orEmpty().contains("已修订"))
        val item=recoverForm(HandoffGroup(p+"4",mapOf("percent" to "25"))){path->
            assertEquals("/api/life/records/"+id+"?sections=meal",path);raw
        }
        assertEquals("0.25",item.defaults.getValue("consumed_fraction"))
        val edit=item.command(item.defaults).input
        assertEquals("intake_fixture",edit.getString("item_id"));assertEquals(4,edit.getInt("expected_revision"))
        assertEquals("0.25",edit.getJSONObject("item").getString("consumed_fraction"))
        val portion=JSONArray().put(JSONArray(listOf("米饭","90","g","200","","","",""))).toString()
        val smaller=recoverForm(HandoffGroup(p+"4",mapOf("row" to portion))){raw}
        val scaled=smaller.command(smaller.defaults).input.getJSONObject("item")
        assertEquals("100",scaled.getString("energy_kcal"));assertEquals("0.3",scaled.getString("iron_mg"))
        assertTrue(scaled.getBoolean("estimate"));assertTrue(scaled.getString("evidence_note").contains("180 g"))
        val copy=HandoffGroup("draft/capture/Meal/copy/"+id+"/2026-12-01",emptyMap())
        val restored=copy.mealDraft(JSONObject(),MealDetails.read(id,raw))
        assertEquals("dinner",restored.getString("type"));assertEquals("2026-12-01",restored.getString("date"))
        assertEquals("米饭",restored.getJSONArray("foods").getJSONObject(0).getString("name"))
        assertTrue(runCatching{copy.mealDraft(JSONObject())}.isFailure)
    }

    @Test fun healthSummaryUsesOnlyVisibleMeasurementsAndCompatibleUnits(){
        val data=JSONObject("""{"occurred_on":"2026-11-30","result":{"facts":[{"kind":"measurement","id":"measure_original","key":"weight","value":"63","unit":"kg"}],"activity":{"steps":45,"active_minutes":0},"workouts":[],"sleep":{"id":"sleep_original","total_minutes":390,"total_day_minutes":390,"naps":[]}}}""")
        val prefs=HomeHealthSettings(setOf("weight","sleep_minutes"),mapOf("steps" to HomeHealthRange(100.0,null,"步","我的目标")))
        val cards=homeHealthCards(data,LocalDate.parse(date),prefs)
        assertTrue(cards.getValue(HomeSection.Body).lines.isEmpty())
        assertTrue(cards.getValue(HomeSection.Sleep).lines.isEmpty())
        assertTrue(cards.getValue(HomeSection.Sleep).summary.contains("隐藏"))
        assertTrue(cards.getValue(HomeSection.Activity).summary.contains("45 步 · 未达目标"))
        assertTrue(cards.getValue(HomeSection.Activity).summary.contains("0 分钟"))
    }
}
