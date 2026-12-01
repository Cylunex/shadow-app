package com.shadow.app.life

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.life.CaptureAppPermissions
import com.shadow.life.ProductSession
import com.shadow.life.QueueSummary
import com.shadow.life.enqueueLifeCommand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.time.LocalDate

@Composable internal fun CaptureQueuePanel(model:LifeCaptureModel,owner:ProductSession,workspace:JSONObject){
    val app=model.app
    val queue=remember(app,owner){app.queue.observeStatus(owner)}
    val status by queue.collectAsState(initial=QueueSummary(0,0,0,0,0))
    var local by remember(owner){mutableStateOf(emptyList<String>())}
    var note by remember(owner){mutableStateOf<String?>(null)}
    var sync by remember(owner){mutableStateOf(runCatching{CaptureAppPermissions.sync(app,owner)}.getOrNull())}
    var visual by remember(owner){mutableStateOf(runCatching{CaptureAppPermissions.imageSettings(app,owner)}.getOrNull())}
    val models=workspace.travelRows("screenshot_models").associate{it.getString("id") to it.getString("name")}
    LaunchedEffect(owner,status){
        local=try{withContext(Dispatchers.IO){
            app.checkLifeAccount(owner);val dao=app.database.commands()
            val text=dao.localCaptures(owner.accountId,owner.subjectId).flatMap{r->
                val input=JSONObject(app.queue.commandBody(r)).optJSONObject("input")
                if(input==null)emptyList()else if(input.has("items"))input.travelRows("items").map{it.getString("title")}else listOf(input.travelText("title")?:"待同步材料")
            }
            (text+dao.pendingAttachments(owner.accountId,owner.subjectId,100).filter{it.captureMetadata.isNotBlank()}.map{it.displayName}).take(100).also{app.checkLifeAccount(owner)}
        }}catch(e:CancellationException){throw e}catch(_:Exception){emptyList()}
    }
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
        TravelHeading("本机同步")
        Text("待同步 ${status.waiting} 条、${status.attachments} 份原件 · 已完成 ${status.completed}")
        sync?.let{v->Row(verticalAlignment=Alignment.CenterVertically){Switch(v,{new->runCatching{
            CaptureAppPermissions.sync(app,owner,new);sync=CaptureAppPermissions.sync(app,owner)
        }.onFailure{note="同步设置保存失败，请重新打开。"}});Text("允许同步本账号采集材料")}}
        if(local.isNotEmpty()){var expand by rememberSaveable{mutableStateOf(false)}
            TravelButton(if(expand)"收起本机材料" else "查看本机待同步材料"){expand=!expand}
            if(expand)for(v in local)Text(v)
        }
        visual?.let { current->
            TravelHeading("截图原件处理")
            fun save(mode:String,id:String){
                runCatching{CaptureAppPermissions.imageSettings(app,owner,mode,id);visual=CaptureAppPermissions.imageSettings(app,owner)}
                    .onFailure{note="图片处理方式更新失败，请重新打开。"}
            }
            TravelTabs(mapOf("save" to "仅保存原件","losna" to "交给 Losna","llm" to "识图模型"),current.first){mode->save(mode,current.second)}
            if(current.first=="llm")TravelTabs(mapOf("default" to "服务默认模型")+models,current.second){id->save(current.first,id)}
        }
        note?.let{Text(it)}
    }
}
@Composable internal fun CaptureUsageImport(model:LifeCaptureModel,owner:ProductSession){
    var busy by remember{mutableStateOf(false)};var note by remember(owner,model.day){mutableStateOf<String?>(null)}
    val scope=rememberCoroutineScope();val app=model.app
    if("life.ingest_activity" in model.caps && model.day<=LocalDate.now(model.zone)){
        TravelButton("采集这一天的应用使用"){
            if(!busy){busy=true;val day=model.day;scope.launch {try{
                val count=withContext(Dispatchers.IO){
                    val rows=CaptureAppPermissions.usage(app,owner,day)
                    for(group in rows.chunked(100)){
                        app.checkLifeAccount(owner)
                        val input=JSONObject().put("device_id",app.sessions.installationId()).put("items",JSONArray(group))
                        val bytes=JSONArray(listOf(owner.accountId,owner.subjectId,owner.apiBase,input.toString())).toString().toByteArray()
                        val id="cmd_usage_"+MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
                        app.enqueueLifeCommand(app,"life.ingest_activity",input,id,owner.accountId,owner)
                    };rows.size}
                note=if(count==0)"当天没有可读取的完整使用时段。" else "已将 $count 条完整时段加入本机队列。"
            }catch(e:CancellationException){throw e}catch(e:Exception){note=e.message?.takeIf{v->v.any{it.code>127}}?:"无法读取使用情况，请先检查系统授权。"}finally{busy=false}}}
        }
        if(busy)LinearProgressIndicator();note?.let{Text(it)}
    }
}
@Composable internal fun CaptureOrderEvidence(model:LifeCaptureModel,owner:ProductSession,id:String){
    if("life.activity_order" !in model.caps)return
    var opened by rememberSaveable(id){mutableStateOf(false)}
    var detail by remember(owner,id){mutableStateOf<JSONObject?>(null)}
    var issue by remember(owner,id){mutableStateOf<String?>(null)}
    TravelButton(if(opened)"收起订单识别明细" else "核对订单识别明细"){opened=!opened;issue=null}
    LaunchedEffect(owner,id,opened){if(opened)try{
        detail=captureRead(model.app,owner,"/api/life/activities/${travelId(id)}/order").also{check(it.getString("activity_id")==id)}
    }catch(e:CancellationException){throw e}catch(_:Exception){issue="这条来源暂时无法解析为订单。"}}
    if(opened){issue?.let{Text(it)};detail?.let{r->
        for((key,label)in mapOf("merchant" to "商户","product" to "商品","order_id" to "订单号","transaction_id" to "交易号",
            "paid_amount" to "实付","order_amount" to "订单金额","refund_amount" to "退款","payment_time" to "付款时间"))
            r.travelText(key)?.let{Text("$label · $it")}
        Text(captureState[r.getString("status")]?:"待核对")
        val issues=r.getJSONArray("issues");for(i in 0 until issues.length())Text(issues.getString(i))
        if(!r.isNull("paid_amount") && r.getString("status")=="paid" && r.isNull("consumption_record_id") &&
            CaptureEdit.Expense.cap in model.caps)TravelButton("按此付款来源补记消费"){model.begin(CaptureEdit.Expense,JSONObject())}
    }}
}
