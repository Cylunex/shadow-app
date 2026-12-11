package com.shadow.app.life

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.shadow.bot.ResourceRef
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk=[34],application=com.shadow.life.ShadowApp::class)
class LifePersonalWorkspaceTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val groups get() = context.assets.open("life-personal-records.json").bufferedReader().use { personalGroups(it.readText()) }

    @Test fun personalRecordsUseAllPinnedGroupsAndPreserveQuantityTimeAndSourceIdentity() {
        assertEquals(10,groups.size)
        val actions=groups.flatMap { it.actions }
        assertEquals(37,actions.size)
        val clip=actions.single { it.capability=="life.save_clip" }
        assertEquals(1001,clip.input(mapOf("start_ms" to "1.001"),ZoneId.of("UTC")).getInt("start_ms"))
        assertTrue(runCatching { clip.input(mapOf("start_ms" to "1.0001"),ZoneId.of("UTC")) }.isFailure)
        val clear=actions.single { it.capability=="life.place_item" }.input(mapOf("item_id" to "owned_fixture"),ZoneId.of("UTC"))
        assertTrue(clear.has("container_id") && clear.isNull("container_id"))
        val meal=actions.single { it.capability=="life.record_meal" }.input(mapOf("dish" to "菜", "food_ref_id" to "food_fixture","amount_g" to "12.50"),ZoneId.of("UTC"))
        assertEquals("food_fixture",meal.getJSONArray("items").getJSONObject(0).getString("food_ref_id"))
        assertTrue(meal.getJSONArray("items").getJSONObject(0).getBoolean("estimate"))
        val zone=ZoneId.of("America/New_York")
        assertTrue(runCatching { personalTime("2026-11-01T01:30",zone) }.isFailure)
        assertEquals("2026-11-01T05:30:00Z",personalTime("2026-11-01T01:30-04:00",zone))
    }

    @Test fun reopeningPersonalClipRetainsExactSegmentRangeAndEditedDraft() {
        val args = androidx.lifecycle.SavedStateHandle(mapOf("segment" to "segment_fixture", "clipStart" to 1250, "clipEnd" to 4220, "clipTitle" to "录音"))
        val application = ApplicationProvider.getApplicationContext<com.shadow.life.ShadowApp>()
        val first = LifePersonalModel(application,args)
        assertEquals("1.250",first.values["start_ms"])
        first.edit("title","需要回听的片段")
        val restored = LifePersonalModel(application,args)
        assertEquals("life.save_clip",restored.action?.capability)
        assertEquals("segment_fixture",restored.values["segment_id"])
        assertEquals("4.220",restored.values["end_ms"])
        assertEquals("需要回听的片段",restored.values["title"])
        restored.openGroup(-1)
        assertNull(LifePersonalModel(application,args).action)
    }

    @Test fun exactSourcesRejectAnotherRowAndPreserveParentOnCardRoundTrip() {
        val scope="a".repeat(64)
        for (source in PersonalSource.entries) {
            val ref=ResourceRef("life."+source.kind,"record_fixture",scope)
            val target=dayRecordForCard(source.kind,ref.id,null)
            assertEquals(ref.copy(lifeSourceScope=null),target.cardRef())
            assertEquals(source.path(ref.id),target.path)
            val wrong=JSONObject().put(source.rows,org.json.JSONArray().put(JSONObject().put("id","other_fixture")))
            assertTrue(runCatching { source.record(wrong,ref.id) }.isFailure)
        }
        for (kind in listOf("library_annotation","service_card_use","interval_occurrence","import_candidate","day_plan","track","connection","version","diary","run","checklist")) {
            val ref=ResourceRef("life.$kind","child_fixture",scope,"parent_fixture")
            assertEquals(ref,dayRecordForCard(kind,ref.id,ref.parentId).cardRef()?.copy(lifeSourceScope=scope))
            assertTrue(runCatching { ResourceRef(ref.kind,ref.id,scope) }.isFailure)
        }
    }

    @Test fun historicalPartsRequireTheOriginalParentAndDisplayTheSelectedDetail() {
        val target=dayRecordForCard("library_annotation","annotation_second","library_sample")
        val note=JSONObject().put("id",target.id).put("item_id",target.parentId)
            .put("note","核对第七页").put("anchor",JSONObject().put("item_revision",2))
        val response=JSONObject().put("kind",target.kind).put("parent_id",target.parentId)
            .put("parent_title","报告").put("record",note)
        val detail=target.readDetail(response)
        assertTrue("批注" to "核对第七页" in detail.fields)
        assertTrue("资料修订" to "2" in detail.fields)
        assertThrows(IllegalStateException::class.java) { target.copy(parentId="library_other").readDetail(response) }
        note.put("item_id","library_other")
        assertThrows(IllegalStateException::class.java) { target.readDetail(response) }
        assertEquals("life.library_annotation",target.cardRef()?.kind)
    }

    @Test fun menuRevisionKeepsNutrientsAndExactDishReference() {
        val row=JSONObject("""{"id":"food_fixture","dish":"青菜","revision":4,"profile":{"stall":"北窗","aliases":["时蔬"],"groups":["vegetables"],"staple":false,"portion":{"quantity":"1","unit":"份","grams":"80","estimated":true,"basis":"称重","nutrients":{"protein_g":"1.20","iron_mg":"0.04"}}}}""")
        val form=diningForm(row,LocalDate.parse("2026-11-30"))+mapOf("basis" to "更新做法","cooking" to "清炒")
        val cmd=diningDishCommand(form,row,setOf("vegetables"),"一食堂")
        assertEquals("food_fixture",cmd.input.getString("food_id"))
        assertEquals(4,cmd.input.getInt("expected_revision"))
        val portion=cmd.input.getJSONObject("profile").getJSONObject("portion")
        assertEquals("0.04",portion.getJSONObject("nutrients").getString("iron_mg"))
        assertEquals("1.20",portion.getJSONObject("nutrients").getString("protein_g"))
    }

    @Test fun homeCustomizationIsScopedAndNewSectionsRemainReachable() {
        val first=LifeHomeLayout(context,"home-user","subject-first")
        val second=LifeHomeLayout(context,"home-user","subject-second")
        val defaults=second.read()
        val custom=first.read().reversed().map { it.copy(visible=it.section!=HomeSection.Meals) }
        first.save(custom)
        assertEquals(custom,LifeHomeLayout(context,"home-user","subject-first").read())
        assertEquals(defaults,second.read())
        assertEquals(HomeSection.entries.toSet(),defaults.map(HomeTile::section).toSet())
    }
}
