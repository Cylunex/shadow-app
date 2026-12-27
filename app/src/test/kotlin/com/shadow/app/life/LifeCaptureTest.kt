package com.shadow.app.life

import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.time.Duration
import kotlin.concurrent.thread
import org.junit.Rule
import org.robolectric.Shadows.shadowOf
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.ShadowApp
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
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
class LifeCaptureTest {
    @get:Rule val compose=createEmptyComposeRule()
    private val day=LocalDate.of(2026,11,30)
    @Test fun paymentReceiptsMustMatchSourceAndCaptureAndCannotGuessFromOldCounts() {
        val result=JSONObject().put("capture_id","source_capture").put("source_id","screen_a")
            .put("platform","wechat").put("outcome","created").put("reason","已入账").put("record_id","record_entry").put("record_revision",1)
        val actual=JSONObject().put("linked_records",1)
        assertNull(actual.paymentReceipt("source_capture","screen_a"))
        actual.put("payment_results",JSONArray().put(result).put(JSONObject(result.toString())
            .put("capture_id","source_other").put("source_id","screen_b")).toString())
        assertNotNull(actual.paymentReceipt("source_capture","screen_a"))
        assertNull(actual.paymentReceipt("source_other","screen_a"))
        assertNull(actual.paymentReceipt("source_capture","screen_b"))
        actual.put("payment_results",JSONArray().put(result).put(result).toString())
        assertNull(actual.paymentReceipt("source_capture","screen_a"))
    }
    @Test fun evidenceReviewDoesNotOfferToReplayTheSameMissingCurrencyOrIncome() {
        val row = JSONObject().put("platform","wechat").put("status","paid").put("paid_amount","38.00")
            .put("payment_time","2026-10-30 09:10:00").put("transaction_id","WX-TEST-1000")
        assertTrue(row.matchesOrderFilter("待核对"))
        assertFalse(row.canRequestPayment())
        row.put("payment_currency","CNY").put("direction","income")
        assertFalse(row.canRequestPayment())
        row.put("direction","expense")
        assertTrue(row.canRequestPayment())
        val payment = JSONObject().put("source_id","screen_a").put("capture_id","source_capture")
            .put("platform","wechat").put("outcome","unrecorded").put("reason","缺少币种")
        row.put("payment_result",payment)
        assertFalse(row.canRequestPayment())
        assertTrue(row.matchesOrderFilter("待核对"))
        payment.put("outcome","saved")
        assertTrue(row.canRequestPayment())
        assertFalse(row.matchesOrderFilter("待核对"))
        payment.put("outcome","conflict").put("record_id","record_original")
        assertFalse(row.canRequestPayment())
        assertTrue(row.matchesOrderFilter("待核对"))
        assertFalse(row.matchesOrderFilter("已关联账目"))
    }
    private val zone=ZoneId.of("UTC")
    private fun sample():JSONObject{
        val lines=JSONArray()
        for((i,speaker) in listOf("甲","乙").withIndex())lines.put(JSONObject().put("start_ms",i*4000).put("end_ms",i*4000+3000).put("text","原转写$i").put("speaker",speaker))
        return JSONObject().put("id","recording_fixture").put("revision",4).put("started_at","2026-11-30T11:12:00Z")
            .put("ended_at","2026-11-30T11:12:09Z").put("state","completed").put("spans",lines)
    }
    @Test fun multipartProgressKeepsLocalQueueSeparateFromReceiptAndRecognition() {
        val batch="order_"+"d".repeat(32)
        val now=java.time.Instant.parse("2026-11-30T11:13:00Z")
        val attachment=com.shadow.life.PendingAttachment("${batch}_2","account","subject","cmd_${batch}_2","unused","image/jpeg",
            createdAt=now.toEpochMilli(),capturedOn=day.toString(),displayName="订单长截图 · 第 2/2 段（含重叠）")
        val receipt=com.shadow.life.PendingCommand("cmd_${batch}_2","account","subject","life.capture_screenshot","",createdAt=now.toEpochMilli())
        fun remote(second:Boolean,status:String)=JSONObject().put("captured_at","2026-11-30T11:12:59Z").put("order_screenshot",
            JSONObject().put("order_id","capture_order_fixture").put("batch_id",batch).put("part",if(second)2 else 1).put("parts",2)
                .put("received_at","2026-11-30T11:14:00Z").put("recognition",status).apply {
                    if(status=="completed") put("recognized_at","2026-11-30T11:15:00Z")
                })
        fun rows(local:List<com.shadow.life.PendingAttachment>, writes:List<com.shadow.life.PendingCommand>, vararg originals:JSONObject) =
            orderCaptureProgress(local,writes,originals.toList(),day,zone).single()
        val pending=rows(listOf(attachment),listOf(receipt),remote(false,"queued"))
        assertEquals("pending",pending.stage)
        assertEquals(2,pending.expected)
        assertEquals(1,pending.received)
        assertEquals(now,pending.savedAt)
        assertEquals("uploading",rows(listOf(attachment.copy(state="uploading")),emptyList(),remote(false,"queued")).stage)
        assertEquals("running",rows(emptyList(),listOf(receipt.copy(state="committed")),remote(false,"completed"),remote(true,"running")).stage)
        val completed=rows(emptyList(),emptyList(),remote(false,"completed"),remote(true,"completed"))
        assertEquals("completed",completed.stage)
        val partlySaved = rows(emptyList(), emptyList(), remote(false, "completed"), remote(true, "saved"))
        assertEquals("partly_saved", partlySaved.stage)
        assertFalse(partlySaved.pending)
        assertEquals(2,completed.recognized)
        assertEquals(java.time.Instant.parse("2026-11-30T11:15:00Z"),completed.recognizedAt)
        val withoutParts = listOf(remote(false, "completed"), remote(true, "completed")).map {
            it.also { source -> source.getJSONObject("order_screenshot").remove("parts") }
        }
        val remoteOnly = orderCaptureProgress(emptyList(), emptyList(), withoutParts, day, zone).single()
        assertEquals(2, remoteOnly.expected)
        assertEquals("completed", remoteOnly.stage)
        val partialTimestamp = remote(false,"queued").put("captured_at", "unknown")
        partialTimestamp.getJSONObject("order_screenshot").put("recognized_at", "not an instant")
        val restored = rows(emptyList(), emptyList(), partialTimestamp)
        assertEquals(java.time.Instant.parse("2026-11-30T11:14:00Z"), restored.savedAt)
        assertNull(restored.recognizedAt)
    }

    @Test fun archiveUsesTheOriginalActivityIdentity() {
        val command = captureBody(CaptureEdit.Archive, JSONObject().put("id","activity_original"),
            JSONObject().put("id","activity_other"),day,zone)
        assertEquals("life.archive_activity",command.capability)
        assertEquals("activity_original",command.input.getString("id"))
    }

    @Test fun exactRecordingAndEditedSegmentPreserveOriginalTimingSpeakerOtherSpansAndRevision(){
        val row=sample();val page=CapturePage("recording",row.getString("id"))
        val envelope=JSONObject().put("kind","recording").put("record",row)
        assertEquals(row,page.read(envelope));assertEquals(9000,recordingDuration(row))
        assertThrows(IllegalStateException::class.java){CapturePage("recording","recording_other").read(envelope)}
        val fields=JSONObject().put("index",1).put("start",4000).put("end",7000).put("revision",4).put("text","纠正文字")
        val command=captureBody(CaptureEdit.Transcript,row,fields,day,zone)
        assertEquals("life.revise_transcript",command.capability);assertEquals(4,command.input.getInt("expected_revision"))
        val spans=command.input.travelRows("spans")
        assertEquals("原转写0",spans[0].getString("text"));assertEquals("乙",spans[1].getString("speaker"))
        assertEquals(4000,spans[1].getInt("start_ms"));assertEquals("纠正文字",spans[1].getString("text"))
        assertEquals("原转写1",row.travelRows("spans")[1].getString("text"))
        row.put("revision",5);assertThrows(IllegalStateException::class.java){captureBody(CaptureEdit.Transcript,row,fields,day,zone)}
        row.travelRows("spans")[1].put("end_ms",10000);assertThrows(IllegalStateException::class.java){page.read(envelope)}
    }
    @Test fun orderCardsHaveExactUniqueSourcesAndRulesBindToTheVerifiedLogin(){
        val o=JSONObject().put("id","capture_order_test").put("source_count",2).put("source_ids",JSONArray(listOf("source_test_one","source_test_two")))
        val envelope=JSONObject().put("kind","capture_order").put("record",o)
        val target=CapturePage("capture_order","capture_order_test");assertEquals(o,target.read(envelope))
        o.getJSONArray("source_ids").put(1,"source_test_one");assertThrows(IllegalStateException::class.java){target.read(envelope)}
        val app=RuntimeEnvironment.getApplication() as ShadowApp
        val owner=testLifeSession(app,"capture-owner")
        val rule=JSONObject().put("revision",2).put("app_package","com.tencent.mm").put("platform","wechat").put("source_account","个人").put("enabled",true).put("auto_accounting",true)
        val cmd=captureBody(CaptureEdit.Rule,null,rule,day,zone)
        assertEquals(2,cmd.input.getInt("expected_revision"))
        val properties = JSONObject().put("app_package", JSONObject())
        val capability = JSONObject().put("name", CaptureEdit.Rule.cap)
            .put("input_schema", JSONObject().put("properties", properties))
        val olderCommand = captureBody(CaptureEdit.Rule, null, rule, day, zone, captureRuleAcceptsRevision(capability))
        assertFalse(olderCommand.input.has("expected_revision"))
        assertEquals("个人", olderCommand.input.getString("source_account"))
        properties.put("expected_revision", JSONObject())
        val newerCommand = captureBody(CaptureEdit.Rule, null, rule, day, zone, captureRuleAcceptsRevision(capability))
        assertEquals(2, newerCommand.input.getInt("expected_revision"))
        com.shadow.life.CaptureAppPermissions.save(app,owner,"com.tencent.mm",true,true)
        assertTrue(com.shadow.life.CaptureAppPermissions.screen(app,owner,"com.tencent.mm"))
        captureSetLocalAuto(app,owner,rule,true);assertTrue(captureLocalAuto(app,owner,"com.tencent.mm"))
        val other=owner.copy(subjectId="other-subject");app.sessions.save(other)
        assertFalse(com.shadow.life.CaptureAppPermissions.shake(app,other,"com.tencent.mm"))
        assertFalse(com.shadow.life.CaptureAppPermissions.screen(app,other,"com.tencent.mm"))
        assertFalse(captureLocalAuto(app,other,"com.tencent.mm"));assertThrows(IllegalStateException::class.java){captureSetLocalAuto(app,owner,rule,true)}
        val invalid=JSONObject(rule.toString()).put("enabled",false)
        assertThrows(IllegalArgumentException::class.java){captureBody(CaptureEdit.Rule,null,invalid,day,zone)}
        val intent=LifeCaptureActivity.intent(app,other,"capture_order","capture_order_test",day)
        assertEquals(other.subjectId,intent.getStringExtra("subject"));assertEquals(day.toString(),intent.getStringExtra("day"))
    }
    @Test fun originalRecordingCardRestoresSameIdAndClearsPrivateAudioAndTextOnRemap(){
        val app=RuntimeEnvironment.getApplication() as ShadowApp
        val fixture=sample().put("title","会议合成录音").put("audio_available",true).put("protected",false).put("asset_version_id","asset_audio_fixture")
        fun awaitText(label:String){
            compose.waitUntil(7000){shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(24))
                compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()}
        }
        ServerSocket(0,8,InetAddress.getByName("127.0.0.1")).use{server->
            val owner=testLifeSession(app,"audio-fixture").copy(apiBase="http://127.0.0.1:${server.localPort}");app.sessions.save(owner)
            val worker=thread(isDaemon=true){
                try{while(!server.isClosed)server.accept().use{connection->
                    val input=connection.getInputStream().bufferedReader()
                    val path=input.readLine().substringAfter(' ').substringBefore(' ')
                    val headers=generateSequence{input.readLine()?.takeIf(String::isNotEmpty)}.toList()
                    val result=if(headers.none{it.equals("Authorization: Bearer sample-token",true)})null else when(path){
                        "/api/capabilities"->JSONObject().put("subject_id",owner.subjectId).put("capabilities",JSONArray(listOf("life.capture_record","life.revise_transcript").map{JSONObject().put("name",it)}))
                        "/api/life/capture-records/recording/recording_fixture"->JSONObject().put("kind","recording").put("record",fixture)
                        else->null
                    }
                    val bytes=(result?.toString()?:"{}").toByteArray()
                    connection.getOutputStream().apply{write("HTTP/1.1 ${if(result==null)"404 Not Found" else "200 OK"}\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray());write(bytes);flush()}
                }}catch(closed:SocketException){if(!server.isClosed)throw closed}
            }
            ActivityScenario.launch<LifeCaptureActivity>(LifeCaptureActivity.intent(app,owner,"recording","recording_fixture")).use{scenario->
                awaitText("会议合成录音");awaitText("播放选段")
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("原转写1"))
                compose.onNodeWithText("原转写1").assertIsDisplayed()
                scenario.recreate()
                compose.waitUntil(7000){shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(24))
                    compose.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().isNotEmpty()}
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("会议合成录音"))
                compose.onNodeWithText("会议合成录音").assertIsDisplayed()
                app.sessions.save(owner.copy(subjectId="other-person"));scenario.recreate();awaitText("生活账号已切换，请重新打开采集。")
                compose.onNodeWithText("会议合成录音").assertDoesNotExist()
                compose.onNodeWithText("播放选段").assertDoesNotExist()
            }
            server.close();worker.join(1000)
        }
    }

    @Test fun roadRoutesUseOnlyCoordinatesPreserveLegBoundariesAndDistinguishOfflineLayers(){
        val a=TravelPoint(38.5,-120.2);val b=TravelPoint(40.7,-120.95);val c=TravelPoint(43.252,-126.453)
        val body=travelRoadBody(listOf(a,b,c))
        assertEquals(a.lat,body.getJSONObject("origin").getJSONObject("location").getJSONObject("latLng").getDouble("latitude"),0.0)
        assertEquals("DRIVE",body.getString("travelMode"));assertEquals(1,body.getJSONArray("intermediates").length())
        val route=JSONObject().put("distanceMeters",1250).put("duration","80.5s").put("polyline",JSONObject().put("encodedPolyline","_p~iF~ps|U_ulLnnqC_mqNvxq`@"))
        val response=JSONObject().put("routes",JSONArray().put(route))
        assertEquals(TravelRoad(listOf(a,b,c),1250,81),parseTravelRoads(response).single())
        val directions=travelDirections(a,b);assertEquals("com.google.android.apps.maps",directions.`package`);assertEquals("40.7,-120.95",directions.data!!.getQueryParameter("destination"))
        assertFalse(body.has("computeAlternativeRoutes"));assertTrue(travelRoadBody(listOf(a,b)).getBoolean("computeAlternativeRoutes"))
        val alternatives=JSONArray().put(JSONObject(route.toString()).put("distanceMeters",1800).put("routeLabels",JSONArray().put("DEFAULT_ROUTE_ALTERNATE")))
            .put(JSONObject(route.toString()).put("routeLabels",JSONArray().put("DEFAULT_ROUTE")))
        assertEquals(listOf(1250,1800),parseTravelRoads(JSONObject().put("routes",alternatives)).map{it.meters})
        route.getJSONObject("polyline").put("encodedPolyline","___");assertThrows(IllegalArgumentException::class.java){parseTravelRoads(response).single()}
        val many=(0..41).map{TravelPoint(0.0,it.toDouble())}
        val parts=roadSections(listOf(many,listOf(a,b)));assertEquals(3,parts.size);assertEquals(parts[0].last(),parts[1].first())
        assertEquals(listOf(a,b),parts[2]);assertEquals(listOf(TravelProvider.Offline),travelProviders(false,"configured","configured"))
        assertEquals(listOf(TravelProvider.Offline,TravelProvider.Google),travelProviders(true,"configured",""))
        val layer=TravelLayer(listOf(TravelPin("place","p","候选",a,null),TravelPin("visit","v","到访",b,"t")),listOf(listOf(a,b)),listOf(listOf(b,c)))
        val filtered=travelFilter(layer,places=false,visits=true,tracks=true,stops=false)
        assertEquals(listOf("v"),filtered.pins.map{it.id});assertEquals(1,filtered.tracks.size);assertTrue(filtered.plans.isEmpty())
    }
}
