package com.shadow.app.life

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.activity.compose.LocalActivity
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.time.Duration
import java.time.Instant

internal fun canReviewMeal(fields:JSONObject):Boolean {
    val takeout=fields.optJSONObject("takeout")
    if(fields.has("complete") && !fields.optBoolean("complete"))return false
    if(takeout!=null && !takeout.optBoolean("complete",true))return false
    if(takeout?.optString("delivery_status")?.contains("取消")==true)return false
    val coverage=fields.optJSONObject("coverage") ?: return true
    return coverage.optInt("expected_parts")>0 &&
        coverage.optInt("expected_parts")==coverage.optInt("readable_parts") &&
        listOf("missing_parts","unreadable_parts","conflicting_parts").all {
            (coverage.optJSONArray(it)?.length()?:0)==0
        }
}

internal fun orderFoodNames(fields:JSONObject): List<String> {
    if(!canReviewMeal(fields))return emptyList()
    val takeout=fields.optJSONObject("takeout")
    val items=(takeout?:fields).optJSONArray("items")?.mealRows().orEmpty()
    val exclude=Regex("包装|打包|餐具|配送|运费|服务费|优惠|折扣|赠品|赠送|赠饮|塑料袋|纸巾|保温袋|满减|红包|代金券|吸管|筷子|^赠")
    val food=Regex("饭|面条|拉面|拌面|米粉|牛奶|鸡蛋|饺子|粥|咖啡|面包|水果|蛋糕|奶茶|米线|披萨|汉堡|沙拉|酸奶|牛肉|鸡肉")
    return items.mapNotNull { item->
        item.travelText("name")?.trim()?.takeIf { name->
            name.isNotBlank() && name.length<=200 && !exclude.containsMatchIn(name) &&
                !item.optBoolean("option") && !item.optBoolean("gift") && !item.optBoolean("is_gift") &&
                (takeout!=null || food.containsMatchIn(name))
        }
    }
}

internal fun withOrderExpense(draft:JSONObject,id:String,record:JSONObject):JSONObject {
    val entry=record.getJSONObject("money_entry")
    check(record.getString("record_id")==id && entry.getString("record_id")==id &&
        record.getString("state")=="confirmed" && entry.getString("entry_type")=="expense" &&
        record.getInt("revision")>0){"原账已变化，请重新打开订单。"}
    val label=listOfNotNull(entry.mealText("occurred_on"),entry.mealText("counterparty"),
        lifeMoneyText(entry.getString("amount"),entry.getString("currency"))).joinToString(" · ")
    return JSONObject(draft.toString()).put("paymentMode","existing").put("recordId",id)
        .put("recordRevision",record.getInt("revision")).put("recordLabel",label)
}

@Composable internal fun OrderMeals(model:LifeCaptureModel,owner:ProductSession,fields:JSONObject,ledger:String?){
    val context=LocalActivity.current as? androidx.activity.ComponentActivity ?: return
    val names=remember(fields){orderFoodNames(fields)}
    val create=names.isNotEmpty() && "life.record_meal" in model.caps
    val link=ledger!=null && "life.list_meals" in model.caps && "life.link_meal_consumption" in model.caps
    if(!create&&!link)return
    var shown by remember(fields){mutableStateOf(false)}
    TextButton(onClick={shown=!shown}){Text(if(shown)"收起餐次" else "记录实吃或关联餐次")}
    if(!shown)return
    val launch=rememberLifeChildLauncher(context)
    var date by remember { mutableStateOf(model.day) }
    JournalDateSelector(date,{date=it})
    fun editor(meal:String?)=LifeMealItemsActivity.intent(context,owner.accountId,owner.subjectId,owner.generation,date,meal)
        .apply { if(ledger!=null)putExtra("orderExpense",ledger) }
    if(create){
        DataCaption("只勾选实际吃过的菜品，下一步填写本次份量。分餐时可再次从本单记录。")
        if(ledger==null)DataCaption("没有确认关联的原账，餐次不会预填支出。")
        val selected=remember(names){mutableStateListOf<Int>()}
        names.forEachIndexed { i,name->
            val checked=i in selected
            Row(Modifier.fillMaxWidth().toggleable(checked){if(it)selected.add(i) else selected.remove(i)},
                verticalAlignment=Alignment.CenterVertically){
                Checkbox(checked,null)
                Text(name)
            }
        }
        OutlinedButton(enabled=selected.size in 1..100,onClick={
            launch(editor(null).putStringArrayListExtra("names",ArrayList(selected.sorted().map{names[it]})))
        }){Text("从选中菜品记一餐")}
    }
    if(link){
        var list by remember(date){ mutableStateOf(false) }
        if(!list)TextButton(onClick={list=true}){Text("把原账关联到已有餐次")}
        else{
            var meals by remember(date){mutableStateOf<List<JSONObject>?>(null)}
            var error by remember(date){mutableStateOf<String?>(null)}
            LaunchedEffect(date){
                try{
                    val reply=captureRead(model.app,owner,"/api/meals?occurred_on=$date&limit=100")
                    meals=reply.travelRows("items").filter{it.travelText("occurred_on")==date.toString()}
                    if(reply.travelText("next_cursor")!=null)error="此处只显示前 100 餐。"
                }catch(e:CancellationException){throw e}
                catch(_:Exception){error="当前无法读取餐次。"}
            }
            error?.let{Text(it)}
            if(meals?.isEmpty()==true)DataCaption("当天未找到餐次，可切换日期。")
            meals?.forEach { meal->
                val label=meal.travelRows("items").joinToString("、",limit=4){it.getString("name")}
                val type=mapOf("breakfast" to "早餐","lunch" to "午餐","dinner" to "晚餐","snack" to "加餐")[meal.travelText("meal_type")]?:"餐食"
                TextButton(onClick={launch(editor(meal.getString("id")))}){Text("关联$type · $label")}
            }
        }
    }
}

internal fun nearPayment(at:Instant,row:JSONObject): Boolean =
    row.optString("domain")=="money" && row.optString("kind")=="money_entry" && row.optBoolean("has_exact_time") &&
        Duration.between(at,Instant.parse(row.getString("happened_at"))).abs()<=Duration.ofMinutes(15)

@Composable internal fun NearbyPayments(model:LifeCaptureModel,owner:ProductSession,row:JSONObject,open:(String,String)->Unit){
    var visible by remember(row){mutableStateOf(false)}
    TextButton(onClick={visible=!visible}){Text(if(visible)"收起附近流水" else "查看附近流水")}
    if(!visible)return
    val at=Instant.parse(row.getString("started_at"))
    var message by remember{mutableStateOf("正在读取附近流水…")}
    var rows by remember{mutableStateOf(emptyList<JSONObject>())}
    LaunchedEffect(row){
        try {
            val dates=listOf(at.minusSeconds(900),at.plusSeconds(900)).map{it.atZone(model.zone).toLocalDate()}.distinct()
            val all=mutableListOf<JSONObject>()
            for(date in dates){
                var cursor:String?=null
                do{
                    val page=captureRead(model.app,owner,dayPath(date,model.zone,cursor,true,"money").replace("&limit=30","&limit=100"))
                    check(page.getJSONArray("authorized_domains").let { a -> (0 until a.length()).any{a.getString(it)=="money"} })
                    val items=page.travelRows("items")
                    all.addAll(items.filter { nearPayment(at,it) })
                    cursor=page.travelText("next_cursor")
                    if(items.isEmpty() || items.last().getString("happened_at").let{Instant.parse(it)<at.minusSeconds(900)})break
                }while(cursor!=null)
            }
            rows=all.distinctBy{it.getString("id")}.sortedBy { Duration.between(at,Instant.parse(it.getString("happened_at"))).abs() }
            message=if(rows.isEmpty())"前后 15 分钟未见带准确时间的流水。" else "前后 15 分钟的流水仅供对照，未自动关联。"
        }catch(e:CancellationException){throw e}
        catch(_:Exception){message="暂时无法核对附近流水。"}
    }
    DataCaption(message)
    for(r in rows)TextButton(onClick={open("money_entry",r.getString("id"))}){
        Text(listOf(captureClock(model,r.getString("happened_at")),r.getString("title"),
            lifeMoneyText(r.getString("amount"),r.getString("currency"))).joinToString(" · "))
    }
}

@Composable internal fun ReceiptOrders(app:ShadowApp,owner:ProductSession,recordId:String,open:(String,String)->Unit){
    var show by remember(recordId){mutableStateOf(false)}
    TextButton(onClick={show=!show}){Text(if(show)"收起订单凭证" else "查找原订单与手机凭证")}
    if(!show)return
    var result by remember{mutableStateOf<List<JSONObject>?>(null)}
    var error by remember{mutableStateOf(false)}
    LaunchedEffect(recordId,owner){
        try{
            val data=captureRead(app,owner,"/api/money/consumption-sources?record_id="+travelId(recordId))
            check(data.getString("record_id")==recordId && data.getString("state")=="confirmed")
            result=data.travelRows("items").filter { it.optString("kind")=="android_order" && it.getJSONArray("capture_ids").length()>0 }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){error=true}
    }
    when{
        error->DataCaption("无法读取订单来源，请核对权限和原账状态。")
        result==null->LinearProgressIndicator()
        result!!.isEmpty()->DataCaption("原账未返回可见的手机订单凭证。")
        else->result!!.forEachIndexed { i,r->
            val count=r.getJSONArray("capture_ids").length()
            TextButton(onClick={open("capture_order",r.getString("id"))}){
                Text("订单 ${i+1} · $count 份材料"+if(r.optString("relation")=="order_conflict")" · 有冲突" else "")
            }
        }
    }
}
