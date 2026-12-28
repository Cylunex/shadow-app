package com.shadow.app.life

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.unit.dp
import com.shadow.app.ShadowRefresh
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowChipRow
import com.shadow.app.ShadowFilterChip
import com.shadow.app.ShadowSearchBar
import com.shadow.life.ProductSession
import com.shadow.life.ActivityCaptureScheduler
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

internal fun momentRange(day:LocalDate, period:String):Pair<LocalDate,LocalDate> = when(period){
    "week" -> day.minusDays(day.dayOfWeek.value - 1L).let { it to it.plusWeeks(1) }
    "month" -> day.withDayOfMonth(1).let { it to it.plusMonths(1) }
    else -> day to day.plusDays(1)
}

private data class Request(val expand:String?=null,val cursor:String?=null)
private data class Filter(val day:LocalDate,val zone:ZoneId,val period:String,val query:String,
                          val pkg:String?,val focus:String,val review:Boolean) {
    fun path(page:Request):String {
        val (from,end)=momentRange(day,period)
        return Uri.Builder().path("/api/life/capture/moments")
            .appendQueryParameter("from_on",from.toString()).appendQueryParameter("to_on_exclusive",end.toString())
            .appendQueryParameter("time_zone",zone.id).appendQueryParameter("focus",focus)
            .appendQueryParameter("view",if(review)"review" else "moments")
            .apply {
                if(query.isNotEmpty())appendQueryParameter("q",query)
                pkg?.let{appendQueryParameter("app_package",it)}
                page.expand?.let{appendQueryParameter("expand_id",it)}
                page.cursor?.let{appendQueryParameter(if(page.expand==null)"before_id" else "after_source_id",it)}
            }.build().toString()
    }
}

@Composable internal fun CaptureMomentsPanel(model:LifeCaptureModel,owner:ProductSession,review:Boolean,open:(String,String)->Unit,devices:()->Unit){
    var period by rememberSaveable { mutableStateOf("day") }
    var focus by rememberSaveable { mutableStateOf("all") }
    var query by rememberSaveable { mutableStateOf("") }
    var submitted by rememberSaveable { mutableStateOf("") }
    var pkg by rememberSaveable { mutableStateOf<String?>(null) }
    val host=LocalActivity.current as? androidx.activity.ComponentActivity ?: return
    val launch=rememberLifeChildLauncher(host)
    val filter=Filter(model.day,model.zone,period,submitted,pkg,focus,review)
    var reload by remember { mutableIntStateOf(0) }
    // Keep original material out of SavedState. A new owner, foreground refresh or changed
    // filter drops all loaded pages, even if the next request is denied.
    key(owner,filter,reload,model.workspace,model.caps) {
        val rows=remember { mutableStateListOf<JSONObject>() }
        var result by remember { mutableStateOf<JSONObject?>(null) }
        var expanded by remember { mutableStateOf<String?>(null) }
        val sources=remember { mutableStateListOf<JSONObject>() }
        var more by remember { mutableStateOf<String?>(null) }
        var request by remember { mutableStateOf<Request?>(Request()) }
        var issue by remember { mutableStateOf<String?>(null) }
        val busy=request!=null
        LaunchedEffect(request){
            val page=request?:return@LaunchedEffect
            try{
                val data=captureRead(model.app,owner,filter.path(page))
                check(data.getString("coverage")=="captured_intervals_only")
                val groups=data.travelRows("items")
                if(page.expand==null){
                    val ids=rows.mapTo(hashSetOf()){it.getString("id")}
                    check(groups.none{it.getString("id") in ids})
                    rows.addAll(groups)
                    result=data
                }else{
                    val g=groups.single()
                    check(g.getString("id")==page.expand)
                    if(page.cursor==null)sources.clear()
                    val ids=sources.mapTo(hashSetOf()){it.getString("id")}
                    val batch=g.travelRows("sources")
                    check(batch.none{it.getString("id") in ids})
                    sources.addAll(batch)
                    expanded=page.expand
                    more=g.travelText("next_source_id")
                }
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                rows.clear()
                sources.clear()
                result=null
                issue=e.message?.takeIf { it.any{c->c.code>127} } ?: "片段可能已变化，请刷新或缩小日期范围。"
            }
            request=null
        }
        ShadowRefresh(busy,{reload++},"刷新片段",Modifier.fillMaxSize(),enabled=!busy){
            LazyColumn(Modifier.fillMaxSize().imePadding(),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                item("date"){JournalDateSelector(model.day,model::chooseDay)}
                item("filters"){
                    TravelTabs(linkedMapOf("day" to "当天","week" to "本周","month" to "本月"),period){period=it}
                    ShadowSearchBar(query,{query=it.take(200)},"在原文、标题和应用中搜索",onSubmit={submitted=query.trim()})
                    ShadowChipRow {
                        for((value,name) in linkedMapOf("all" to "全部","payment" to "付款","order" to "订单","after_sale" to "售后进展")){
                            if(value!="payment" || "money.records" in model.caps)
                                ShadowFilterChip(focus==value,{focus=value},label={Text(name)})
                        }
                    }
                    if(focus=="after_sale") {
                        ShadowChipRow{
                            if("money.return_cases" in model.caps)TextButton(onClick={launch(LifeAfterSaleActivity.intent(host,owner))}){Text("查看售后单")}
                            if("life.owned_items" in model.caps)for(option in listOf(CollectionFocus.Return,CollectionFocus.Warranty)){
                                TextButton(onClick={launch(LifeCollectionsActivity.intent(host,owner.accountId,owner.subjectId,LifeCollection.Items)
                                    .putExtra("itemDeadline",option.deadline))}){Text(option.title)}
                            }
                        }
                        DataCaption("临期事项按今天和已登记的日期查看。")
                    }
                    pkg?.let { TextButton(onClick={pkg=null}){Text("取消筛选 · "+lifeApplicationName(it))} }
                    if(submitted.isNotEmpty())TextButton(onClick={submitted="";query=""}){Text("清除「$submitted」")}
                    result?.let { response ->
                        val days=response.getJSONArray("observed_days").length()
                        val usage=response.getJSONArray("usage_days").length()
                        val (from,end)=momentRange(model.day,period)
                        val length=end.toEpochDay()-from.toEpochDay()
                        DataCaption("${response.getInt("total")} 个片段 · 有材料 $days/$length 天 · 使用时段 $usage/$length 天")
                        if(usage==0 && !model.day.isAfter(LocalDate.now(model.zone)) && "life.ingest_activity" in model.caps){
                            val reason=remember(owner,model.workspace){runCatching{
                                when{
                                    !ActivityCaptureScheduler.authorized(model.app)->"本机尚未授权使用情况访问"
                                    !ActivityCaptureScheduler.enabled(model.app,owner.accountId)->"本机未开启自动采集"
                                    else->"检查使用时段回执"
                                }
                            }.getOrDefault("检查采集状态")}
                            TextButton(onClick=devices){Text("$reason · 设备与补采")}
                        }
                        if(length>1 && usage<length){
                            val covered=response.getJSONArray("usage_days")
                            val dates=(0 until covered.length()).mapTo(hashSetOf()){covered.getString(it)}
                            val missing=(0L until length).map(from::plusDays).filterNot{it.toString() in dates || it.isAfter(LocalDate.now(model.zone))}
                            if(missing.isNotEmpty())DataCaption("未收到使用时段 · "+missing.joinToString("、"){it.dayOfMonth.toString()+"日"})
                        }
                        DataCaption(if(review)"按十分钟回顾，首末观察时间不代表使用时长。" else "片段按应用和观察时间折叠。缺少记录的时段保持未知。")
                        if(focus=="after_sale")DataCaption("页面显示的进展仅供查证，退款到账请核对原账流水。")
                        if(rows.isEmpty())Text("所选范围内没有匹配的可见材料。")
                    }
                    issue?.let { JournalError(it){reload++} }
                    if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                for(group in rows){
                    val id=group.getString("id")
                    val count=group.getInt("source_count")
                    val showing=expanded==id
                    item("group/$id"){
                        ShadowCard(padding=14.dp){
                            val start=captureClock(model,group.getString("first_at"))
                            val end=captureClock(model,group.getString("last_at"))
                            Text(if(start==end)start else start+" — "+end.takeLast(8), style=MaterialTheme.typography.titleSmall)
                            val hidden=group.getInt("hidden_payments")
                            DataCaption("$count 条来源 · ${group.getInt("match_count")} 条匹配"+
                                if(hidden>0&&!showing)" · 另有 $hidden 条付款材料" else "")
                            if(!showing)for(source in group.travelRows("sources")){
                                MomentSource(source,model,open,pkg){pkg=it}
                            }
                            if(count>group.getJSONArray("sources").length()) TextButton(enabled=!busy,onClick={
                                if(showing){expanded=null;sources.clear()}else request=Request(id)
                            }){Text(if(showing)"收起" else "按时间查看全部 $count 条")}
                        }
                    }
                    if(showing){
                        items(sources,key={"source/"+it.getString("id")}) { source ->
                            ShadowCard(padding=12.dp){ MomentSource(source,model,open,pkg){pkg=it} }
                        }
                        if(more!=null)item("next/$id"){
                            TextButton(enabled=!busy,onClick={request=Request(id,more)}){Text("继续展开 · 已读 ${sources.size}/$count")}
                        }
                    }
                }
                result?.travelText("next_before_id")?.let { cursor ->
                    item("more"){TextButton(enabled=!busy,onClick={request=Request(cursor=cursor)}){Text("更早的片段")}}
                }
            }
        }
    }
}

@Composable private fun MomentSource(source:JSONObject,model:LifeCaptureModel,open:(String,String)->Unit,
                                     pkg:String?,filter:(String)->Unit){
    HorizontalDivider(Modifier.padding(vertical=6.dp))
    val app=source.travelText("app_package")
    val name=app?.let { lifeApplicationName(it) } ?: activityKinds[source.getString("kind")].orEmpty()
    val time=captureClock(model,source.getString("at")).takeLast(8)
    DataCaption(time+" · "+name+if(!source.getBoolean("matched"))" · 上下文" else "")
    Text(source.getString("label"),style=MaterialTheme.typography.bodyMedium)
    if(source.optBoolean("conflict")) Text("来源冲突，请核对原文。",color=MaterialTheme.colorScheme.error)
    else if(source.optBoolean("after_sale")){
        val status=when(source.travelText("after_sale_stage")){
            "submitted"->"页面显示已提交申请"
            "processing"->"页面显示处理中"
            "return_approved"->"页面显示商家同意退货"
            "refund_reported"->"页面显示退款成功或到账"
            else->"售后页面线索"
        }
        DataCaption("$status · 到账以退款流水为准")
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton(onClick={open("activity_capture",source.getString("id"))}) {Text("原文")}
        source.travelText("order_id")?.let { id->TextButton(onClick={open("capture_order",id)}){Text("订单")} }
        source.travelText("record_id")?.let { id->TextButton(onClick={open("money_entry",id)}){Text("原账")} }
        source.travelText("related_record_id")?.let { id->TextButton(onClick={open("money_entry",id)}){Text("相关线索")} }
        if(pkg==null && app!=null)TextButton(onClick={filter(app)}){Text("同应用")}
    }
}
