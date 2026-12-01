package com.shadow.app.life

import android.content.Context
import com.shadow.life.LocalHandoff
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import com.shadow.life.handoffOwner
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

private val handoffKinds=mapOf("Expense" to "收支","Refund" to "退款","Purchase" to "购买","Meal" to "饮食","Health" to "健康",
    "Workout" to "训练","Trip" to "旅行","Visit" to "到访","Project" to "项目","Library" to "资料","OwnedItem" to "物品")
private val fieldLabels=mapOf("primary" to "内容","secondary" to "补充内容","date" to "日期","option" to "类型","category" to "分类",
    "note" to "备注","paymentMethod" to "支付方式","row" to "菜品","mealRows" to "菜品","reason" to "更正原因")

internal data class HandoffGroup(val key:String,val values:Map<String,String>){
    val scope get()=key.substringBeforeLast("/~",key)
    val training get()=key.startsWith("training/current")
    val meal get()=scope.startsWith("draft/capture/Meal/")
    val destinationCache get()=scope.startsWith("draft/destination/")
    val canResume get()=training || scope.startsWith("draft/") && !destinationCache
    val title:String get(){
        val display=mapOf("cards" to "旧首页卡片顺序","compact" to "旧首页紧凑卡片","hidden" to "旧版隐藏的健康指标","references" to "自定健康参考范围")
        val title=when{
            training->"训练草稿"
            destinationCache->"旅程当日目的地 · "+scope.substringAfterLast('/')
            scope.startsWith("display/")->display[scope.substringAfter('/').substringBefore('~')] ?: "展示偏好"
            scope.startsWith("draft/capture/")->(handoffKinds[scope.split('/').getOrNull(2)] ?: "记录")+"草稿"
            scope.startsWith("draft/detail/")->"记录更正 · "+scope.removePrefix("draft/detail/")
            scope.startsWith("draft/intake/")->"餐食菜品 · "+scope.removePrefix("draft/intake/")
            else->scope.removePrefix("draft/")
        }
        return if('~' in key) "$title（另一份交接版本）" else title
    }
    fun display():String{
        if(training) return runCatching{
            val t=JSONObject(values.getValue("value"))
            buildString {
                appendLine(t.getString("date")+" · "+t.getString("timeZone"))
                t.optJSONArray("exercises")?.mealRows()?.forEach{e->
                    appendLine(JSONObject(e.getString("snapshot")).getString("name"))
                    e.getJSONArray("sets").mealRows().forEachIndexed{i,v->appendLine("第 "+(i+1)+" 组 · "+v.optString("value")+" · "+v.optString("load").takeIf(String::isNotBlank)?.plus(" kg").orEmpty()+if(v.optBoolean("completed"))" 已完成" else " 未完成")}
                }
                t.mealText("commandId")?.let{appendLine("提交编号 "+it)}
            }.trim()
        }.getOrElse{values.getValue("value")}
        if(destinationCache)return runCatching{
            val copy=JSONObject(values.getValue("card"))
            val place=copy.getJSONObject("destination")
            listOfNotNull(place.mealText("name"),place.mealText("address"),place.mealText("entrance"),copy.mealText("saved_at")?.let{"保存于 "+it}).joinToString("\n")
        }.getOrElse{"原目的地缓存无法解析。"}
        return values.filterValues{it.isNotBlank()}.map{(k,v)->
            val content=when(k){
                "mealRows","row"->runCatching{val a=JSONArray(v); List(a.length()){i->val row=a.getJSONArray(i);(0 until row.length()).map{row.optString(it)}.filter{it.isNotBlank()}.joinToString(" · ")}.joinToString("\n")}.getOrDefault(v)
                else->v
            }
            if(k=="value") content else (fieldLabels[k] ?: k)+"  "+content
        }.joinToString("\n").ifBlank{"已保留空白设置"}
    }
    fun command(owner:ProductSession):String {
        val stable=JSONArray(listOf(handoffOwner(owner).toString(),key,JSONArray(values.toSortedMap().map{JSONArray(listOf(it.key,it.value))}))).toString()
        return journalCommandId(UUID.nameUUIDFromBytes(stable.toByteArray()).toString())
    }
    fun mealDraft(base:JSONObject,copy:MealDetails?=null):JSONObject {
        require(meal)
        val nutrients=listOf("name","quantity","unit","energy_kcal","protein_g","fat_g","carb_g")
        val rows=values["mealRows"]?.let(::JSONArray)
        val foods=JSONArray()
        if(rows!=null)for(i in 0 until rows.length()){
            val r=rows.getJSONArray(i);require(r.length() in 7..8)
            val food=r.optString(7).takeIf(String::isNotBlank)?.let(::JSONObject) ?: JSONObject()
            nutrients.forEachIndexed{index,name->r.optString(index).takeIf(String::isNotBlank)?.let{food.put(name,it)}}
            if(food.length()>0)foods.put(food)
        }
        if(foods.length()==0)values["primary"].orEmpty().lineSequence().filter(String::isNotBlank).forEach{line->
            val parts=line.split('|').map(String::trim);val food=JSONObject().put("name",parts[0])
            parts.getOrNull(1)?.let{food.put("quantity",it)};parts.getOrNull(2)?.let{food.put("unit",it)};foods.put(food)
        }
        val contextKey=scope.removePrefix("draft/capture/Meal/").split('/')
        if(contextKey.firstOrNull()=="day"){base.put("date",LocalDate.parse(contextKey[1]).toString());base.put("type",contextKey[2])}
        else if(contextKey.firstOrNull()=="copy"){
            require(contextKey.size==3 && copy?.meal?.id==contextKey[1]){"原餐食已变化，无法恢复复制的餐别。"}
            base.put("date",LocalDate.parse(contextKey[2]).toString()).put("type",requireNotNull(copy).meal.type)
            if(foods.length()==0 && rows==null)copy.items.forEach{foods.put(JSONObject(it.input))}
        }
        else base.put("type","other")
        values["date"]?.takeIf(String::isNotBlank)?.let{base.put("date",LocalDate.parse(it).toString())}
        values["option"]?.takeIf(String::isNotBlank)?.let{base.put("type",it)}
        values["note"]?.let{base.put("note",it)}
        if(foods.length()>0 || rows!=null)base.put("foods",if(foods.length()>0)foods else JSONArray().put(JSONObject()))
        return base
    }
}

internal fun handoffGroups(fields:Map<String,String>):List<HandoffGroup>{
    val groups=linkedMapOf<String,MutableMap<String,String>>()
    fields.toSortedMap().forEach{(k,v)->
        val draft=k.startsWith("draft/")
        val group=if(draft)k.substringBeforeLast('/') else k
        groups.getOrPut(group){linkedMapOf()}[if(draft)k.substringAfterLast('/') else "value"]=v
    }
    return groups.map{HandoffGroup(it.key,it.value)}
}
internal fun resumedHandoff(app:ShadowApp,owner:ProductSession,key:String)=handoffGroups(
    LocalHandoff(app,app.database,app.queue,app.sessions::active).importedFields(owner)).single{it.key==key}

internal fun resumeHandoffDraft(context:Context,owner:ProductSession,group:HandoffGroup){
    val app=context.applicationContext as ShadowApp
    app.checkLifeAccount(owner)
    if(group.meal){
        val contextKey=group.scope.removePrefix("draft/capture/Meal/").split('/')
        val seedDay=when(contextKey.first()){
            ""->null
            "day"->contextKey.getOrNull(1)
            "copy"->contextKey.getOrNull(2)
            else->error("无法核对原餐食草稿的关联；保留原字段供查看。")
        }
        val day=(group.values["date"]?.takeIf(String::isNotBlank) ?: seedDay)?.let(LocalDate::parse) ?: LocalDate.now()
        context.startActivity(LifeMealItemsActivity.intent(context,owner.accountId,owner.subjectId,owner.generation,day).putExtra("handoffDraft",group.key))
        return
    }
    if(!group.training){context.startActivity(LifeRecoveredDraftActivity.intent(context,owner,group.key));return}
    val t=JSONObject(group.values.getValue("value"))
    val day=LocalDate.parse(t.getString("date"))
    val zone=ZoneId.of(t.getString("timeZone"))
    val plan=t.mealText("planId")?.let(::trainingId)
    val original=t.mealText("commandId")
    require(original==null || original.matches(Regex("cmd_android_training_[a-f0-9]{32}"))){"原训练提交编号无效。"}
    val rows=JSONArray()
    t.getJSONArray("exercises").mealRows().forEach{e->
        val snapshot=JSONObject(e.getString("snapshot"));require(snapshot.getString("id")==e.getString("id"))
        listOf("name","focus","unit","equipment","guidance","caution").forEach(snapshot::getString)
        rows.put(JSONObject().put("exercise",snapshot).put("sets",JSONArray(e.getJSONArray("sets").mealRows().map{v->
            JSONObject().put("value",v.optString("value")).put("load",v.optString("load")).put("done",v.optBoolean("completed"))
        })))
    }
    val command=original ?: group.command(owner)
    val draft=JSONObject().put("kind","actual").put("command",command).put("plan",plan ?: JSONObject.NULL).put("rows",rows)
        .put("zone",zone.id).put("date",day.toString()).put("focus",t.optString("focus","chest"))
    if(original!=null)draft.put("frozen",JournalCommand("health.record_workout",JSONObject(t.getString("submission"))).envelope(original))
    val slot="Session/"+(plan ?: "new")
    val storage=TrainingDraftStore(app)
    val prior=storage.read(owner,slot)
    check(prior==null || prior.optString("command")==command){"此训练位置已有 Shadow 草稿，请先在训练页完成或处理它。"}
    if(prior==null)storage.replace(owner,slot,null,draft)
    context.startActivity(LifeTrainingActivity.intent(context,owner,planId=plan,date=day).putExtra("view",TrainingScreen.Session.name))
}
