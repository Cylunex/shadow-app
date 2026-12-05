package com.shadow.app.life

import com.shadow.app.ShadowDateField
import com.shadow.app.ShadowCheckRow

import com.shadow.app.ShadowTextField

import android.app.Application
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.*
import java.time.LocalDate
import java.time.ZoneId

internal class CaptureArchiveModel(application:Application,private val saved:SavedStateHandle):AndroidViewModel(application){
    private val app=application as ShadowApp
    var preview by mutableStateOf<CaptureArchiveInfo?>(null);private set
    var selected by mutableStateOf(emptySet<String>());private set
    var busy by mutableStateOf(false);private set
    var note by mutableStateOf<String?>(null);private set
    private var source:Uri?=null
    private fun owner():ProductSession{
        val o=app.sessions.active()
        check(o!=null && o.accountId==saved.get<String>("owner") && o.subjectId==saved.get<String>("subject") &&
            o.generation==saved.get<Long>("generation")){"生活账号已变化，请重新进入采集归档。"}
        app.checkLifeAccount(o);return o
    }
    private fun run(action:suspend (ProductSession)->String){
        if(busy)return
        busy=true;note=null
        viewModelScope.launch{
            try{val o=withContext(Dispatchers.IO){owner()};val message=action(o);withContext(Dispatchers.IO){app.checkLifeAccount(o)};note=message}
            catch(e:CancellationException){throw e}catch(e:Exception){note=e.message?.takeIf{m->m.any{it.code>127}}?:"无法读取采集归档，请确认文件完整后重试。"}
            finally{busy=false}
        }
    }
    fun range(from:LocalDate,to:LocalDate,originals:Boolean){saved["from"]=from.toString();saved["to"]=to.toString();saved["originals"]=originals}
    fun export(uri:Uri){run{o->
        val from=LocalDate.parse(requireNotNull(saved.get<String>("from")));val end=LocalDate.parse(requireNotNull(saved.get<String>("to")))
        exportCaptureZip(app,o,uri,from,end,ZoneId.systemDefault(),saved.get<Boolean>("originals")==true)
    }}
    fun inspect(uri:Uri){if(busy)return;source=null;preview=null;selected=emptySet()
        run{o->val info=inspectCaptureArchive(app,o,uri);app.checkLifeAccount(o);source=uri;preview=info;"归档校验通过。"}
    }
    fun choose(id:String){if(!busy && preview?.labels?.containsKey(id)==true) selected=if(id in selected)selected-id else selected+id}
    fun restore(){
        val uri=source?:return;val index=preview?:return;val chosen=selected
        run{o->val c=captureRead(app,o,"/api/capabilities");check(c.getString("subject_id")==o.subjectId)
            restoreCaptureZip(app,o,uri,index,chosen,c.travelRows("capabilities").map{it.getString("name")}.toSet()).also{
                preview=null;source=null;selected=emptySet()
            }}
    }
}
internal data class CaptureFilePickers(val out:(String)->Unit,val open:()->Unit)
@Composable internal fun rememberCaptureFilePickers(model:CaptureArchiveModel):CaptureFilePickers{
    val output=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")){it?.let(model::export)}
    val input=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){it?.let(model::inspect)}
    return CaptureFilePickers({output.launch(it)},{input.launch(arrayOf("application/zip","application/x-zip-compressed","application/octet-stream"))})
}
@Composable internal fun CaptureArchivePanel(model:CaptureArchiveModel,pickers:CaptureFilePickers,day:LocalDate,caps:Set<String>){
    var from by rememberSaveable(day){mutableStateOf(day.toString())}
    var until by rememberSaveable(day){mutableStateOf(day.toString())}
    var originals by rememberSaveable{mutableStateOf(false)}
    val start=runCatching{LocalDate.parse(from)}.getOrNull();val end=runCatching{LocalDate.parse(until).plusDays(1)}.getOrNull()
    val valid=start!=null&&end!=null&&end>start&&end<=start.plusDays(31)
    var listCount by remember(model.preview){mutableIntStateOf(20)}
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
        if("life.capture_export" in caps){
            TravelHeading("导出采集材料")
            ShadowDateField(from, "开始日期", !model.busy, clearable = false) { from = it }
            ShadowDateField(until, "结束日期（含当天）", !model.busy, clearable = false) { until = it }
            ShadowCheckRow("包含可见的原音与截图", originals, { originals = it }, enabled = !model.busy)
            Button(enabled=!model.busy&&valid,onClick={model.range(requireNotNull(start),requireNotNull(end),originals);pickers.out("shadow-capture-$from.zip")}){Text("选择归档保存位置")}
        }
        if(caps.any{it in setOf("life.restore_activities","life.restore_recording","life.restore_screenshot")}){
            TravelHeading("从归档恢复副本")
            OutlinedButton(onClick=pickers.open,enabled=!model.busy){Text("选择 Life 采集归档")}
            model.preview?.let{index->
                Text("${index.from} 至 ${index.until.minusDays(1)} · ${index.count} 条活动 · ${index.originals.size} 份原件")
                if(!index.bound)Text("这是未记录账号来源的归档。确认所选资料属于当前账号后可恢复。")
                for(asset in index.originals.take(listCount)){
                    val label = index.labels[asset.id] ?: "原件"
                    com.shadow.app.ShadowCheckRow("$label · ${com.shadow.app.fileTypeTitle(asset.mime)} · ${com.shadow.app.attachmentSize(asset.bytes)}",
                        asset.id in model.selected, { model.choose(asset.id) }, enabled = !model.busy)
                }
                if(index.originals.size>listCount)TravelButton("更多原件"){listCount+=20}
                Text("将恢复全部活动与勾选的原件。付款材料只恢复为来源记录。")
                Button(onClick=model::restore,enabled=!model.busy&&index.count>0){Text("确认恢复活动与 ${model.selected.size} 份原件")}
            }
        }
        if(model.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        model.note?.let{Text(it)}
    }
}
