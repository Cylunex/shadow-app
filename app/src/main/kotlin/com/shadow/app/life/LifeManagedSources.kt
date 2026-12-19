package com.shadow.app.life

import com.shadow.app.ShadowFilterChip

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import org.json.JSONArray
import org.json.JSONObject

internal val itemDocumentRoles=linkedMapOf("receipt" to "票据","manual" to "说明书","warranty" to "保修凭证","repair" to "维修资料")
internal fun itemDocumentPayload(encoded:String):JSONArray{
    val refs=JSONArray(encoded).mealRows()
    require(refs.size<=20){"每个物品最多保存 20 项资料。"}
    val identities=mutableSetOf<Pair<String,String>>()
    return JSONArray(refs.map{row->
        val id=reviewId(row.getString("library_item_id"));val rev=row.getInt("library_revision");val role=row.getString("role")
        require(role in itemDocumentRoles && rev>0 && identities.add(role to id)){"同一份资料和用途只能关联一次。"}
        JSONObject().put("library_item_id",id).put("library_revision",rev).put("role",role)
    })
}
@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ItemDocumentEditor(owner:ProductSession,encoded:String,enabled:Boolean,change:(String)->Unit){
    val app=LocalContext.current.applicationContext as ShadowApp
    val store=remember(owner){LifeReviewStore(app,owner)}
    val docs=remember(encoded){ JSONArray(encoded).mealRows() }
    var picking by rememberSaveable{mutableStateOf(false)}
    var role by rememberSaveable{mutableStateOf("receipt")}
    var error by remember{mutableStateOf<String?>(null)}
    Text("关联原件",style=MaterialTheme.typography.titleMedium)
    for((index,d) in docs.withIndex()){
        Row(Modifier.fillMaxWidth()){
            Column(Modifier.weight(1f)){Text(d.reviewText("title")?:itemDocumentRoles.getValue(d.getString("role")))
                Text("${itemDocumentRoles[d.getString("role")]} · 原件第 ${d.getInt("library_revision")} 版",style=MaterialTheme.typography.bodySmall)}
            TextButton(onClick={change(JSONArray(docs.filterIndexed{i,_->i!=index}).toString())},enabled=enabled){Text("移除关联")}
        }
    }
    if(error!=null)Text(requireNotNull(error),color=MaterialTheme.colorScheme.error)
    if(!picking) OutlinedButton(onClick={picking=true},enabled=enabled&&docs.size<20){Text("关联资料")} else{
        FlowRow(horizontalArrangement=Arrangement.spacedBy(5.dp)){for((k,label)in itemDocumentRoles)ShadowFilterChip(selected=role==k,onClick={role=k},label={Text(label)})}
        ReportPicker(store){ref->
            val id=ref.getString("id")
            val added=JSONObject().put("library_item_id",id).put("library_revision",ref.getInt("revision")).put("role",role).put("title",ref.getString("title"))
            val index=docs.indexOfFirst{it.getString("role")==role&&it.getString("library_item_id")==id}
            val next=docs.toMutableList();if(index<0)next+=added else next[index]=added
            val raw=JSONArray(next).toString()
            try{itemDocumentPayload(raw);change(raw);picking=false;error=null}catch(e:Exception){error=e.message}
        }
        TextButton(onClick={picking=false}){Text("取消选择")}
    }
}
internal fun managedSourceIntent(host:LifeManagedActivity,owner:ProductSession,kind:String,id:String,revision:Int):Intent?{
    if(runCatching{reviewId(id)}.isFailure||revision<=0)return null
    if(kind=="library_item"){
        val link=LifeReferenceActivity.forAccount(host,id,owner.accountId,owner.subjectId)
        return link.setData(link.data?.buildUpon()?.appendQueryParameter("revision",revision.toString())?.build())
    }
    if(kind=="recurring_plan")return LifeFinanceActivity.intent(host,owner,LifeFinanceSection.Recurring,id)
    val dest=when(kind){
        "meal"->DayRecordTarget("meals","meal",id,null)
        "money_entry"->DayRecordTarget("money","money_entry",id,null)
        "trip"->DayRecordTarget("travel","trip",id,null)
        "owned_item"->DayRecordTarget("items","owned_item",id,null)
        "recipe"->DayRecordTarget("kitchen","recipe",id,null)
        else->return null
    }
    return LifeDayDetailActivity.intent(host,owner,dest)
}

@Composable internal fun ItemExpenseEditor(owner:ProductSession, fields:Map<String,String>, change:(String,String)->Unit) {
    val app=LocalContext.current.applicationContext as ShadowApp
    val store=remember(owner){FinanceStore(app,owner)}
    var picking by rememberSaveable(owner.accountId){mutableStateOf(false)}
    val linked = !fields["cost_entry_id"].isNullOrBlank()
    if (linked) {
        Text(fields["cost_label"].orEmpty())
        TextButton(onClick={change("cost_entry_id","");change("cost_label","")}) { Text("取消关联支出") }
    }
    TextButton(onClick={picking=!picking}) {
        Text(when { picking -> "收起支出列表"; linked -> "更换支出"; else -> "关联已有支出（可选）" })
    }
    if (picking) FinanceExpensePicker(store) { _,entryId,title ->
        change("cost_entry_id",entryId)
        change("cost_label",title)
        picking=false
    }
}
