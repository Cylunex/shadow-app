package com.shadow.app.life

import android.net.Uri
import com.shadow.app.commitChanges
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal data class CapturePage(val kind:String,val id:String) {
    init{require(kind in setOf("recording","capture_order","activity_capture"));travelId(id)}
    val path get()=if(kind=="activity_capture")"/api/life/activities/$id" else "/api/life/capture-records/$kind/$id"
    fun read(json:JSONObject):JSONObject{
        val row=if(kind=="activity_capture")json else json.getJSONObject("record").also{check(json.getString("kind")==kind)}
        check(row.getString("id")==id){"返回的采集来源与请求不一致。"}
        if(kind=="recording")recordingDuration(row)
        if(kind=="capture_order"){val ids=row.getJSONArray("source_ids");check(ids.length()==row.getInt("source_count"))
            check((0 until ids.length()).map{travelId(ids.getString(it))}.toSet().size==ids.length())}
        return row
    }
}
internal fun recordingDuration(row:JSONObject):Int {
    val duration=Duration.between(Instant.parse(row.getString("started_at")),Instant.parse(row.getString("ended_at"))).toMillis()
    check(duration in 1..300000){"录音时段无效。"};var last=0
    for(span in row.travelRows("spans")){
        val start=span.getInt("start_ms");val end=span.getInt("end_ms")
        check(start>=last && end>start && end<=duration){"转写时刻超出原始录音。"};last=end
    }
    return duration.toInt()
}
internal enum class CaptureEdit(val label:String,val cap:String) {
    Transcript("更正这一段转写","life.revise_transcript"),Rule("保存订单采集规则","life.set_order_capture"),
    Visibility("更改助手可见性","life.set_capture_visibility"),
    Protect("更改录音保留状态","life.protect_capture"),Retry("重试转写","life.retry_recording"),Review("生成采集回顾","life.generate_activity_review"),
    Classify("更正活动分类","life.classify_activity"),Policy("保存处理与保留设置","life.set_capture_policy"),
    Archive("另存到生活资料","life.archive_activity"),
    Manual("记录活动","life.ingest_activity"),Expense("按原始账单补记","life.record_captured_expenses"),Goal("保存时间目标","life.set_capture_goal"),DeleteRecording("删除这段录音","life.delete_recording"),DeleteActivity("删除这条活动","life.delete_activity"),Cleanup("执行保留策略","life.cleanup_captures")
}
internal val capturePlatforms=linkedMapOf("generic" to "通用","taobao" to "淘宝","jd" to "京东","meituan" to "美团","alipay" to "支付宝","wechat" to "微信")
internal val captureState=mapOf("queued" to "待处理","running" to "转写中","failed" to "转写失败","completed" to "已转写",
    "paid" to "已支付","pending" to "待付款","cancelled" to "已取消","refunded" to "已退款","unknown" to "待核对","refund_pending" to "退款中")
internal fun captureBody(action:CaptureEdit,row:JSONObject?,fields:JSONObject,day:LocalDate,zone:ZoneId,
    ruleAcceptsRevision:Boolean=true): JournalCommand{
    val out=JSONObject()
    when(action){
        CaptureEdit.Transcript->{
            val segment=requireNotNull(row);recordingDuration(segment)
            check(segment.getString("state")=="completed" && segment.getInt("revision")==fields.getInt("revision"))
                {"转写已变化，请重新读取。"}
            val index=fields.getInt("index");val spans=segment.travelRows("spans").map{JSONObject(it.toString())}
            val old=spans[index];check(old.getInt("start_ms")==fields.getInt("start") && old.getInt("end_ms")==fields.getInt("end"))
            val text=fields.optString("text").trim();require(text.length in 1..4000 && text!=old.getString("text")){"请填写有变化的转写。"}
            old.put("text",text)
            out.put("segment_id",segment.getString("id")).put("expected_revision",segment.getInt("revision")).put("spans",JSONArray(spans)).put("reason","按原音更正转写")
        }
        CaptureEdit.Retry->{val r=requireNotNull(row);require(r.getString("state")=="failed");out.put("segment_id",r.getString("id"))}
        CaptureEdit.Visibility->{
            val r=requireNotNull(row)
            check(r.getString("kind")=="screen_text" && r.getInt("revision")==fields.getInt("revision"))
            out.put("id",r.getString("id")).put("expected_revision",fields.getInt("revision")).put("excluded",fields.getBoolean("excluded"))
        }
        CaptureEdit.Protect->{val r=requireNotNull(row);out.put("id",r.getString("id")).put("kind",if(r.has("spans"))"recording" else "activity").put("protected",!r.getBoolean("protected"))}
        CaptureEdit.Manual->{
            val title=fields.getString("title").trim();val minutes=fields.getString("minutes").trim().toIntOrNull()
            require(title.length in 1..200&&minutes!=null&&minutes in 1..1440){"请填写活动名称和 1 至 1440 分钟的时长。"}
            val end=day.atTime(java.time.LocalTime.parse(fields.getString("time"))).atZone(zone).toInstant()
            require(!end.isAfter(Instant.now())){"活动结束时间不能晚于现在。"}
            val item=JSONObject().put("source_id",travelId(fields.getString("source_id"))).put("kind","manual").put("title",title)
                .put("started_at",end.minusSeconds(minutes*60L).toString()).put("ended_at",end.toString()).put("time_zone",zone.id)
            out.put("device_id",fields.getString("device_id")).put("items",JSONArray().put(item))
        }
        CaptureEdit.Expense->out.put("capture_ids",JSONArray().put(requireNotNull(row).getString("id")))
        CaptureEdit.Goal->{
            val title=fields.getString("title").trim();val minutes=fields.getString("minutes").toIntOrNull()
            require(title.length in 1..200 && minutes!=null&&minutes in 1..1440){"请填写目标和 1 至 1440 分钟的时长。"}
            out.put("title",title).put("minutes",minutes).put("active",fields.getBoolean("active"))
            for(k in listOf("period","direction"))out.put(k,fields.getString(k))
            for(k in listOf("behavior","life_domain","project_id"))out.put(k,fields.travelText(k)?:JSONObject.NULL)
            fields.travelText("id")?.let{out.put("id",travelId(it)).put("expected_revision",fields.getInt("revision"))}
        }
        CaptureEdit.Policy->{
            val current=requireNotNull(row);val rev=fields.getInt("revision")
            check(current.getInt("revision")==rev){"采集策略已变化，请重新读取。"}
            out.put("expected_revision",rev)
            for(key in listOf("process_recordings","process_screenshots"))out.put(key,fields.getBoolean(key))
            for((key,range)in mapOf("daily_audio_minutes" to 0..1440,"daily_screenshots" to 0..1000,
                "audio_keep_days" to 1..365,"screen_keep_days" to 1..365)){
                val v=fields.travelText(key)?.trim()
                if(v.isNullOrBlank()&&key.endsWith("keep_days"))out.put(key,JSONObject.NULL)
                else{val n=v?.toIntOrNull();require(n!=null&&n in range){"处理额度或保留天数超出范围。"};out.put(key,n)}
            }
        }
        CaptureEdit.Cleanup->out.put("limit",50)
        CaptureEdit.DeleteRecording->out.put("segment_id",requireNotNull(row).getString("id"))
        CaptureEdit.Archive, CaptureEdit.DeleteActivity->out.put("id",requireNotNull(row).getString("id"))
        CaptureEdit.Rule->{
            val pkg=fields.getString("app_package").trim();val platform=fields.getString("platform");val source=fields.getString("source_account").trim()
            require(pkg.matches(Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+")) && pkg.length<=300 && platform in capturePlatforms && source.length in 1..200){"请填写有效的应用包名、平台及来源账号。"}
            val enabled=fields.getBoolean("enabled");val accounting=fields.getBoolean("auto_accounting")
            require(enabled||!accounting){"启用自动记账前需开启订单归集。"}
            out.put("app_package",pkg).put("platform",platform).put("source_account",source).put("enabled",enabled)
                .put("auto_accounting",accounting)
            if (ruleAcceptsRevision) out.put("expected_revision",fields.getInt("revision"))
        }
        CaptureEdit.Review->{
            val period=fields.getString("period");require(period in setOf("day","week","month"))
            out.put("date",day.toString()).put("time_zone",zone.id).put("period",period)
        }
        CaptureEdit.Classify->{
            val r=requireNotNull(row)
            check(r.getInt("classification_revision")==fields.getInt("revision"))
            out.put("id",r.getString("id")).put("expected_revision",fields.getInt("revision")).put("behavior",fields.getString("behavior"))
                .put("life_domain",fields.getString("life_domain")).put("project_id",if(fields.has("project_id"))fields.travelText("project_id")?:JSONObject.NULL else r.opt("project_id")?:JSONObject.NULL).put("remember_app",fields.optBoolean("remember_app"))
        }
    }
    return JournalCommand(action.cap,out)
}
internal fun captureRuleAcceptsRevision(capability:JSONObject):Boolean {
    check(capability.getString("name") == CaptureEdit.Rule.cap) { "采集规则接口与请求不一致。" }
    return capability.getJSONObject("input_schema").getJSONObject("properties").has("expected_revision")
}
internal fun captureDatePath(day:LocalDate,zone:ZoneId,recordingCursor:String?=null)="/api/life/capture-workspace?date=$day&time_zone=${Uri.encode(zone.id)}"+
    recordingCursor?.let{"&recordings_before_id=${travelId(it)}"}.orEmpty()
internal suspend fun captureRead(app:ShadowApp,account:ProductSession,path:String)=readLifeApi(app,account,path){it.readLifeJson(8*1024*1024)}
internal fun captureRuleKey(account:ProductSession,pkg:String)="payment_auto:${account.accountId}:$pkg"
internal fun captureLocalAuto(app:ShadowApp,owner:ProductSession,pkg:String):Boolean {
    app.checkLifeAccount(owner)
    return app.getSharedPreferences("activity_capture",0).getString(captureRuleKey(owner,pkg),null)?.let { raw->
        runCatching{val v=JSONObject(raw);v.travelText("life_subject")==owner.subjectId && v.travelText("life_api")==owner.apiBase}.getOrDefault(false)
    }?:false
}
internal fun captureSetLocalAuto(app:ShadowApp,owner:ProductSession,rule:JSONObject,enabled:Boolean){
    app.checkLifeAccount(owner)
    val key = captureRuleKey(owner, rule.getString("app_package"))
    val prefs = app.getSharedPreferences("activity_capture", 0)
    check(prefs.commitChanges {
        if (enabled) {
            val platform = rule.getString("platform")
            check(platform in setOf("alipay", "wechat") && rule.getBoolean("enabled") && rule.getBoolean("auto_accounting"))
            val binding = JSONObject().put("life_subject", owner.subjectId).put("life_api", owner.apiBase)
                .put("platform", platform).put("source_account", rule.getString("source_account"))
            putString(key, binding.toString())
        } else remove(key)
    }) { "本机付款识别设置未保存。" }
}
