package com.shadow.app.life

import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.ShadowApp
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
class LifeTravelTest {
    @Test fun confirmedBookingsOnlyOverlapWithinTheirGroup() {
        fun row(id:String,start:String,end:String,type:String="rail") = JSONObject().put("id",id).put("title",id)
            .put("state","confirmed").put("reservation_type",type).put("starts_at",start).put("ends_at",end)
        val a=row("列车","2026-10-27T15:00:00Z","2026-10-28T00:30:00Z")
        val b=row("入场","2026-10-28T08:00:00+08:00","2026-10-28T09:00:00+08:00","activity")
        val hotel=row("酒店","2026-10-27T15:00:00Z","2026-10-28T02:00:00Z","hotel")
        val cancelled=JSONObject(a.toString()).put("id","旧票").put("state","cancelled")
        assertEquals(mapOf("列车" to "与「入场」时间重叠 30 分钟","入场" to "与「列车」时间重叠 30 分钟"),
            bookingOverlaps(listOf(b,a,hotel,cancelled)))
        assertTrue(bookingOverlaps(listOf(a,b.put("starts_at","2026-10-28T00:30:00Z"))).isEmpty())
    }
    private val trip="trip_test_coast"
    private val day="trip_day_coast"
    private val date="2026-12-01"
    private fun fixture(subject:String="subject_traveller"):TravelData {
        val w=JSONObject().put("selected_trip_id",trip).put("as_of",date+"T02:30:00Z")
        for(k in listOf("places","maps","trips","visits","tracks","day_plans","segments"))w.put(k,JSONArray())
        val places=w.getJSONArray("places")
        for((id,lon)in mapOf("place_test_bay" to 179.8,"place_test_pier" to -179.8,"place_unrelated" to 120.0))
            places.put(JSONObject().put("id",id).put("name",id).put("latitude","-20.0").put("longitude",lon.toString()))
        val entries=JSONArray().put(JSONObject().put("stop_id","stop_test_bay").put("title","海湾").put("place_id","place_test_bay").put("note","保留原注"))
            .put(JSONObject().put("stop_id","stop_test_pier").put("title","码头").put("place_id","place_test_pier"))
        w.getJSONArray("day_plans").put(JSONObject().put("id",day).put("plan_date",date).put("revision",4).put("trip_id",trip).put("items",entries))
        val d=JSONObject().put("trip",JSONObject().put("id",trip).put("title","海岸行").put("starts_on",date).put("ends_on","2026-12-03").put("time_zone","Pacific/Fiji"))
            .put("members",JSONArray().put(JSONObject().put("member_id",subject).put("role","owner")))
        for(k in listOf("visits","reservations","segments","day_plans","plan_versions","my_runs"))d.put(k,w.optJSONArray(k)?:JSONArray())
        d.getJSONArray("reservations").put(JSONObject().put("id","booking_coast").put("trip_id",trip).put("title","海边").put("confirmation_code","PRIVATE-CODE"))
        return travelBase(TravelTarget(trip),w,d,setOf("travel.workspace","travel.get_record","travel.set_day_plan","travel.save_diary_entry"))
    }
    @Test fun nativeMapFitsDatelineAndOnlyDrawsLocatedStopsFromTheChosenTrip(){
        val app=RuntimeEnvironment.getApplication() as ShadowApp
        val data=fixture()
        val layer=travelLayer(data)
        assertEquals(setOf("place_test_bay","place_test_pier"),layer.pins.map{it.id}.toSet())
        assertEquals(2,layer.plans.single().size)
        val camera=TravelCamera.fit(layer.pins.map{it.point})
        assertTrue(camera.span<.01);assertTrue(kotlin.math.abs(camera.coordinate(100.0,100.0,200.0,200.0).lon)>179)
        assertNull(travelPoint("NaN","0"));assertNull(travelPoint("0","181"))
        val asset=JSONObject(app.assets.open("life-travel-land.json").bufferedReader().use{it.readText()})
        assertTrue(asset.getJSONArray("rings").length()>100)
        assertEquals("public domain",asset.getString("license"))
        val items=data.day(date)!!.getJSONArray("items")
        items.put(1,JSONObject().put("title","待定地点").put("stop_id","stop_no_place"))
        assertTrue(travelLayer(data).plans.isEmpty())
    }
    @Test fun reorderKeepsStopIdsNotesAndVersionAndRefusesChangedOwnerOrDate(){
        val data=fixture()
        val draft=travelForm(data,TravelEdit.Day,date).put("move","stop_test_pier").put("step",-1)
        val cmd=travelBuild(data,TravelEdit.Day,draft,"subject_traveller")
        assertEquals("travel.set_day_plan",cmd.capability);assertEquals(4,cmd.input.getInt("expected_revision"))
        val rows=cmd.input.travelRows("items")
        assertEquals(listOf("stop_test_pier","stop_test_bay"),rows.map{it.getString("stop_id")})
        assertEquals("保留原注",rows.last().getString("note"))
        assertThrows(IllegalStateException::class.java){travelBuild(data,TravelEdit.Day,draft,"subject_other")}
        data.day(date)!!.put("revision",5)
        assertThrows(IllegalStateException::class.java){travelBuild(data,TravelEdit.Day,draft,"subject_traveller")}
        assertThrows(IllegalArgumentException::class.java){data.tripDate("2026-12-04")}
    }

    @Test fun itineraryShowsCrossDayArrivalAndLinksCheckoutToTheSameBooking() {
        val data = fixture()
        val stay = data.rows("reservations").single().put("reservation_type", "hotel").put("state", "confirmed")
            .put("starts_at", "2026-12-01T09:00:00Z").put("ends_at", "2026-12-02T00:00:00Z")
        data.detail!!.getJSONArray("segments").put(JSONObject().put("id", "segment_coast").put("origin", "港口")
            .put("destination", "码头").put("starts_at", "2026-12-01T10:00:00Z").put("ends_at", "2026-12-01T13:00:00Z"))
        val events = travelItinerary(data)
        val checkin = events.single { it.category == "入住" }
        val checkout = events.single { it.category == "退房" }
        assertEquals(checkin.id, checkout.id)
        assertEquals(checkin.day?.plusDays(1), checkout.day)
        assertTrue(checkin.detail.orEmpty().contains("退房 2026-12-02"))
        assertEquals("到达 2026-12-02 01:00", events.single { it.kind == "trip_segment" }.detail)
        stay.put("state", "cancelled")
        assertFalse(travelItinerary(data).any { it.category == "退房" })
    }
    @Test fun reusedPackingNamesStayScopedAndCreateFreshRowsWithoutCopyingPrivateFields() = runBlocking {
        val source = "trip_prior_coast"
        val data = fixture().let { it.copy(caps = it.caps + TravelEdit.Check.cap) }
        data.workspace.getJSONArray("trips").put(JSONObject().put("id", source))
        val old = JSONObject().put("selected_trip_id", source).put("checklist", JSONObject().put("trip_id", source)
            .put("items", JSONArray("""[
                {"id":"item_very_old","title":"USB  线","note":"私人","state":"packed"},
                {"id":"item_skipped","title":"无需物品","state":"skipped"},
                {"id":"item_needed","title":"雨衣\n备用","note":"尺码","state":"needed"}
            ]""")))
        val titles = reusableBagTitles(data, source) { path ->
            assertEquals("/api/travel/workspace?trip_id=$source", path)
            old
        }
        assertEquals(listOf("USB  线", "雨衣 备用"), titles)
        val draft = "ＵＳＢ 线\r\n证件\n 证件 \n" + titles.joinToString("\n")
        val changes = bagAdditions(emptyList(), draft)
        assertEquals(2, changes.duplicates)
        val form = travelForm(data, TravelEdit.Check).put("title", draft)
        val command = travelBuild(data, TravelEdit.Check, form, "subject_traveller").input
        assertFalse(command.has("expected_revision"))
        assertEquals(trip, command.getString("trip_id"))
        val added = command.travelRows("items")
        assertEquals(listOf("ＵＳＢ 线", "证件", "雨衣 备用"), added.map { it.getString("title") })
        assertTrue(added.all { it.getString("state") == "needed" && !it.has("note") && !it.has("id") })
        for (blocked in listOf(trip, "trip_unknown")) {
            assertTrue(runCatching { reusableBagTitles(data, blocked) { fail("unlisted source"); old } }.exceptionOrNull() is IllegalStateException)
        }
        old.getJSONObject("checklist").put("trip_id", trip)
        assertTrue(runCatching { reusableBagTitles(data, source) { old } }.isFailure)
    }

    @Test fun packingEditsPreserveSiblingDataRevisionAndRejectOversizeOrStaleBatches() {
        val data = fixture().let { it.copy(caps = it.caps + TravelEdit.Check.cap) }
        val items = JSONArray("""[
            {"id":"bag_phone","state":"packed","title":"手机","note":"原备注"},
            {"id":"bag_water","state":"skipped","title":"水杯"}
        ]""")
        val list = JSONObject().put("id", "check_test_trip").put("trip_id", trip).put("revision", 3).put("items", items)
        data.workspace.put("checklist", list)
        fun build(form: JSONObject) = travelBuild(data, TravelEdit.Check, form, "subject_traveller").input
        val change = travelForm(data, TravelEdit.Check).put("item", "bag_phone").put("title", "备用手机").put("note", " 关机 ")
        val result = build(change)
        assertEquals(3, result.getInt("expected_revision"))
        val rows = result.travelRows("items")
        assertEquals("packed", rows.first().getString("state"))
        assertEquals("备用手机", rows.first().getString("title"))
        assertEquals("关机", rows.first().getString("note"))
        assertEquals("skipped", rows.last().getString("state"))
        val reset = travelForm(data, TravelEdit.Check).put("item", "bag_water").put("state", "needed")
        assertEquals("needed", build(reset).travelRows("items").last().getString("state"))
        assertEquals("skipped", build(reset.put("state", "skipped")).travelRows("items").last().getString("state"))
        val draft = travelForm(data, TravelEdit.Check).put("title", "手机\n水杯\n雨伞")
        assertEquals(3, build(draft).travelRows("items").size)
        assertEquals("原备注", build(draft).travelRows("items").first().getString("note"))
        for (bad in listOf("手机\n水杯", "a".repeat(201), (1..199).joinToString("\n"))) {
            assertThrows(IllegalArgumentException::class.java) { build(draft.put("title", bad)) }
        }
        list.put("revision", 4)
        assertThrows(IllegalStateException::class.java) { build(change) }
    }

    @Test fun modifyExactStopPackItemAndConfirmedBookingWithoutChangingSiblings(){
        val initial=fixture()
        val data=initial.copy(caps=initial.caps+setOf(TravelEdit.Check.cap,TravelEdit.Connection.cap,TravelEdit.Place.cap))
        val plan=data.day(date)!!;val stops=plan.travelRows("items")
        val edit=travelForm(data,TravelEdit.Day,date).put("editStop","stop_test_pier").put("title","新码头").put("note","换船")
        val changed=travelBuild(data,TravelEdit.Day,edit,"subject_traveller").input.travelRows("items")
        assertEquals("保留原注",changed.first().getString("note"));assertEquals("stop_test_pier",changed.last().getString("stop_id"))
        assertFalse(changed.last().has("place_id"));assertEquals("新码头",changed.last().getString("title"))
        val remove=travelForm(data,TravelEdit.Day,date).put("removeStop","stop_test_bay")
        assertEquals("码头",travelBuild(data,TravelEdit.Day,remove,"subject_traveller").input.travelRows("items").single().getString("title"))
        data.workspace.put("checklist",JSONObject().put("id","check_test_trip").put("trip_id",trip).put("revision",2)
            .put("items",JSONArray().put(JSONObject().put("id","pack_test_coat").put("state","packed").put("title","外套")).put(JSONObject().put("id","pack_test_water").put("state","needed").put("title","水"))))
        val pack=travelForm(data,TravelEdit.Check,date).put("item","pack_test_water").put("remove",true)
        assertEquals("pack_test_coat",travelBuild(data,TravelEdit.Check,pack,"subject_traveller").input.travelRows("items").single().getString("id"))
        val booking=data.rows("reservations").single().put("state","confirmed")
        val connection=travelConnectionForm(data,plan,stops.last(),null,booking.getString("id")).put("time","08:30")
        val wire=travelBuild(data,TravelEdit.Connection,connection,"subject_traveller").input
        assertEquals("booking_coast",wire.getString("reservation_id"));assertFalse(wire.has("to_stop_id"))
        booking.put("state","cancelled");assertThrows(IllegalStateException::class.java){travelBuild(data,TravelEdit.Connection,connection,"subject_traveller")}
        val place=data.rows("places").first().put("tags",JSONArray().put("海港")).put("favorite",true).put("address","北区").put("revision",7)
        assertTrue(travelPlaceMatches(place,"北区 海港",true));assertFalse(travelPlaceMatches(place,"南区",false))
        val placeEdit=JSONObject().put("base",place.getString("id")).put("revision",7).put("title","港口").put("tags","海港\n轮船").put("favorite",true)
        assertEquals(listOf("海港","轮船"),travelPlaceTags(travelBuild(data,TravelEdit.Place,placeEdit,"subject_traveller").input))
    }
    @Test fun diarySelectsOnlyAvailableOriginalsForTheTripDayAndKeepsTheirBusinessIds(){
        val d=fixture();val data=d.copy(caps=d.caps+"life.capture_workspace")
        val now=java.time.LocalDate.parse(date).atStartOfDay(data.zone).toInstant()
        val item=JSONObject().put("item_id","item_harbor_photo").put("title","原图").put("captured_at",now.toString())
        fun audio(id:String,available:Boolean)=JSONObject().put("id",id).put("title","录音").put("started_at",now.toString()).put("audio_available",available)
        val source=JSONObject().put("image_materials",JSONArray().put(item).put(JSONObject(item.toString()).put("item_id","item_yesterday").put("captured_at",now.minusSeconds(1).toString())))
            .put("recordings",JSONArray().put(audio("recording_at_harbor",true)).put(audio("recording_expired",false)))
        val refs=travelDiaryMaterials(source,java.time.LocalDate.parse(date),data.zone).items
        assertEquals(listOf("item_harbor_photo","recording_at_harbor"),refs.map{it.id})
        val fields=travelForm(data,TravelEdit.Diary,date).put("body","轮渡日志").put("materials",JSONArray(refs.map{JSONObject().put("kind",it.kind).put("id",it.id)}))
        assertEquals(listOf("photo","audio"),travelBuild(data,TravelEdit.Diary,fields,"subject_traveller").input.travelRows("refs").map{it.getString("kind")})
        assertThrows(IllegalStateException::class.java){travelBuild(d,TravelEdit.Diary,fields,"subject_traveller")}
    }
    @Test fun exactReadsCheckBothBusinessIdAndParentEvenIfEarlierListsContainTheSameName(){
        val data=fixture()
        val target=TravelTarget(trip,"day_plan",day)
        var wrong=false
        val fetch:TravelRead={path->when(path){
            "/api/capabilities"->JSONObject().put("subject_id","subject_traveller").put("capabilities",JSONArray(data.caps.map{JSONObject().put("name",it)}))
            "/api/travel/workspace?trip_id=$trip"->data.workspace
            "/api/travel/trips/$trip"->requireNotNull(data.detail)
            "/api/travel/records/day_plan/$day?trip_id=$trip"->JSONObject().put("kind","day_plan").put("trip_id",trip)
                .put("record",JSONObject(data.day(date).toString()).put("trip_id",if(wrong)"trip_other_wire" else trip))
            else->error(path)
        }}
        assertEquals(day,runBlocking{travelLoad(target,"subject_traveller",fetch)}.precise!!.getString("id"))
        wrong=true;assertThrows(IllegalStateException::class.java){runBlocking{travelLoad(target,"subject_traveller",fetch)}}
        assertThrows(IllegalArgumentException::class.java){TravelTarget(null,"diary","diary_test_other")}
    }
    @Test fun offlineItineraryIsEncryptedBoundToSessionAndExcludesUnrelatedPlacesAndPrivateTicketFields(){
        val app=RuntimeEnvironment.getApplication() as ShadowApp
        val owner=testLifeSession(app,"travel-offline")
        val data=fixture(owner.subjectId)
        val files=TravelOffline(app)
        files.save(owner,data)
        val encrypted=app.noBackupFilesDir.resolve("travel").walkTopDown().single{it.isFile}
        try{
            assertEquals(listOf(trip to "海岸行"),files.list(owner))
            val cached=files.open(owner,TravelTarget(trip))
            assertEquals(setOf("place_test_bay","place_test_pier"),cached.rows("places").map{it.getString("id")}.toSet())
            assertFalse(cached.rows("reservations").single().has("confirmation_code"))
            assertTrue(cached.caps.isEmpty())
            val bytes=encrypted.readText()
            assertFalse(bytes.contains("海岸行"));assertFalse(bytes.contains("PRIVATE-CODE"))
            val other=testLifeSession(app,"travel-next-person")
            assertTrue(files.list(other).isEmpty())
            assertThrows(IllegalStateException::class.java){files.open(owner,TravelTarget(trip))}
        }finally{encrypted.delete()}
    }
}
