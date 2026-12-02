package com.shadow.app.life

import com.shadow.app.ShadowFilterChip

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal data class TravelDiaryMaterial(val kind:String,val id:String,val title:String)
internal data class TravelDiaryMaterials(val items:List<TravelDiaryMaterial>,val next:String?,val limited:Boolean)
internal fun travelDiaryMaterials(source:JSONObject,day:LocalDate,zone:ZoneId):TravelDiaryMaterials {
    fun date(value:String)=Instant.parse(value).atZone(zone).toLocalDate()
    val photos=if(source.has("image_materials"))source.travelRows("image_materials").filter{row->
        val captured=row.travelText("captured_at")
        if(captured==null)row.travelText("captured_on")==day.toString() else date(captured)==day
    }.map{TravelDiaryMaterial("photo",travelId(it.getString("item_id")),it.getString("title"))} else emptyList()
    val audio=source.travelRows("recordings").filter{it.getBoolean("audio_available") && date(it.getString("started_at"))==day}
        .map{TravelDiaryMaterial("audio",travelId(it.getString("id")),it.getString("title"))}
    return TravelDiaryMaterials(photos+audio,source.travelText("recordings_next_before_id")?.let(::travelId),source.optBoolean("truncated"))
}

@Composable internal fun TravelDiaryMaterialPicker(model:LifeTravelModel,form:JSONObject) {
    val day=form.getString("date")
    var show by rememberSaveable(day){mutableStateOf(false)}
    var cursor by remember(day){mutableStateOf<String?>(null)}
    var rows by remember(day){mutableStateOf(emptyList<TravelDiaryMaterial>())}
    var page by remember(day){mutableStateOf<TravelDiaryMaterials?>(null)}
    var issue by remember(day){mutableStateOf<String?>(null)}
    var retry by remember(day){mutableIntStateOf(0)}
    if(show)LaunchedEffect(model.owner,day,cursor,retry){
        issue=null;page=null
        try{
            val loaded=model.diaryMaterials(day,cursor)
            rows=(rows+loaded.items).distinctBy{it.kind+":"+it.id}
            check(cursor==null || loaded.next!=cursor)
            page=loaded
        }catch(cancel:CancellationException){throw cancel}catch(e:Exception){issue=travelError(e)}
    }
    Column{
        TravelButton(if(show)"收起当天原件" else "关联当天照片或原音"){show=!show}
        if(show){
            val selected=if(form.has("materials"))form.travelRows("materials") else emptyList()
            for(r in rows){
                val checked=selected.any{it.getString("kind")==r.kind&&it.getString("id")==r.id}
                ShadowFilterChip(checked,{
                    val picks=selected.filterNot{it.getString("kind")==r.kind&&it.getString("id")==r.id}.toMutableList()
                    if(!checked)picks+=JSONObject().put("kind",r.kind).put("id",r.id)
                    model.set(JSONObject(form.toString()).put("materials",JSONArray(picks)))
                },enabled=checked || selected.size+(if(form.travelText("visit")==null)0 else 1)<30,
                    label={Text((if(r.kind=="photo")"照片 · " else "原音 · ")+r.title)})
            }
            issue?.let{Text(it);TravelButton("重新读取原件"){retry++}}
            page?.let{p->
                if(rows.isEmpty())Text("这一天没有可关联的原件。")
                if(p.next!=null)TravelButton("较早的录音"){cursor=p.next}
                if(p.limited)Text("服务仅显示本页范围内的可见原件。")
            }
        }
    }
}
