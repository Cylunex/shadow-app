package com.shadow.app.life

import com.shadow.life.CaptureKind
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

internal data class RecoveredForm(val title:String,val labels:Map<String,String>,val defaults:Map<String,String>,
    val source:DayRecordTarget?=null,val command:(Map<String,String>)->JournalCommand)

private fun fields(vararg values:Pair<String,String>)=linkedMapOf(*values)
private val dateLabel="date" to "记录日期"
private val noteLabel="note" to "备注"
private fun JSONObject.optional(k:String,v:String):JSONObject=apply{if(v.isNotBlank())put(k,v.trim())}
private fun requireRevision(old:Int,actual:Int){check(old>0 && actual==old){"原记录已修订（草稿版本 "+old+"，当前 "+actual+"）。可打开原记录核对，草稿保留在本机。"}}

internal fun recoveredTarget(scope:String):DayRecordTarget?{
    val pieces=scope.split('/')
    val id=pieces.getOrNull(3) ?:return null
    val target=when(pieces.getOrNull(1)){
        "intake"->DayRecordTarget("meals","meal",pieces[2],null)
        "detail"->when(pieces[2]){
            "Money"->DayRecordTarget("money","money_entry",id,null)
            "Meals"->DayRecordTarget("meals","meal",id,null)
            "Travel"->DayRecordTarget("travel","trip",id,null)
            "Health"->DayRecordTarget("health","measurement",id,null)
            "Library"->DayRecordTarget("library","library_item",id,null)
            else->null
        }
        "capture"->when(pieces[2]){
            "Visit"->DayRecordTarget("travel","trip",id,null)
            "Refund"->DayRecordTarget("money","money_entry",id,null)
            "Meal"->if(id=="copy")pieces.getOrNull(4)?.let{DayRecordTarget("meals","meal",it,null)} else null
            else->null
        }
        else->null
    }
    return target?.takeIf{it.path!=null}
}

private val oldFoodFields=listOf("name","quantity","unit","energy_kcal","protein_g","fat_g","carb_g")

private fun restoredFood(original:JSONObject,group:HandoffGroup):JSONObject {
    val encoded=group.values["row"] ?:return JSONObject(original.toString())
    val rows=JSONArray(encoded)
    require(rows.length()==1){"原菜品草稿包含多个项目，不能确定要更正哪一项。"}
    val row=rows.getJSONArray(0)
    require(row.length() in 7..8)
    if(original.length()==0)return HandoffGroup("draft/capture/Meal/",mapOf("mealRows" to encoded))
        .mealDraft(JSONObject()).optJSONArray("foods")?.optJSONObject(0) ?: JSONObject()
    val updated=JSONObject(original.toString())
    oldFoodFields.forEachIndexed{index,key->
        val value=row.getString(index).trim()
        if(value.isBlank())updated.remove(key) else updated.put(key,value)
    }
    val before=original.mealText("quantity")?.toBigDecimalOrNull()
    val after=updated.mealText("quantity")?.toBigDecimalOrNull()
    val sameUnit=updated.mealText("unit")==original.mealText("unit")
    val renamed=updated.mealText("name")!=original.mealText("name")
    val changed=before?.stripTrailingZeros()!=after?.stripTrailingZeros() || !sameUnit
    if(!changed && !renamed)return updated
    if(renamed){updated.remove("food_ref_id");updated.put("free_text",updated.mealText("name"))}
    val scale=!renamed && sameUnit && before!=null && before.signum()>0 && after!=null && after.signum()>0
    var calculated=false
    for(key in nutrientFields.keys-"consumed_fraction"){
        val value=updated.mealText(key)?.toBigDecimalOrNull() ?:continue
        if(original.mealText(key)?.toBigDecimalOrNull()?.compareTo(value)!=0)continue
        if(!scale)updated.remove(key) else{
            val scaled=value.multiply(requireNotNull(after)).divide(requireNotNull(before),6,RoundingMode.HALF_UP).stripTrailingZeros()
            if(key=="amount_g" && scaled.signum()==0)updated.remove(key) else{updated.put(key,scaled.toPlainString());calculated=true}
        }
    }
    updated.remove("weight_basis")
    if(calculated){
        val note="根据原份量 "+before?.stripTrailingZeros()?.toPlainString()+" "+original.mealText("unit").orEmpty()+" 等比例换算。"
        updated.put("estimate",true).put("evidence_note",(note+original.mealText("evidence_note").orEmpty()).take(500))
    }else if(!scale){updated.remove("estimate");updated.remove("evidence_note");updated.put("provenance","manual")}
    return updated
}

internal suspend fun recoverForm(group:HandoffGroup,read:suspend(String)->JSONObject):RecoveredForm{
    val p=group.scope.split('/')
    require(p.firstOrNull()=="draft" && p.size>=3){"旧草稿没有可识别的表单来源，原内容仍可查看。"}
    val target=recoveredTarget(group.scope)
    val raw=target?.path?.let{read(it)}
    if(p[1]=="detail")return recoveredCorrection(p,requireNotNull(target),requireNotNull(raw))
    if(p[1]=="intake"){
        require(p.size==4 || p.size==5)
        val detail=MealDetails.read(p[2],requireNotNull(raw))
        val item=if(p[3]=="new" && p.size==4)null else detail.items.singleOrNull{it.id==p[3]}.also{
            check(it!=null){"原餐中的这道菜已不存在。"};requireRevision(p[4].toInt(),it.revision)}
        val current=item?.let{JSONObject(it.input)} ?: JSONObject()
        val source=restoredFood(current,group)
        val names=fields("name" to "菜名","quantity" to "份量","unit" to "单位",*nutrientFields.map{it.key to it.value}.toTypedArray(),"evidence_note" to "来源依据")
        val prefill=names.keys.associateWith{source.mealText(it).orEmpty()}.toMutableMap()
        group.values["percent"]?.takeIf(String::isNotBlank)?.let{prefill["consumed_fraction"]=it.toBigDecimal().movePointLeft(2).toPlainString()}
        return RecoveredForm("继续填写餐食菜品",names,prefill,target){v->
            val food=JSONObject(source.toString())
            names.keys.forEach{k->if(v[k].isNullOrBlank())food.remove(k) else food.put(k,v.getValue(k))}
            val d=JSONObject().put("date",detail.meal.date.toString()).put("zone",detail.meal.zone).put("meal",detail.meal.id)
                .put("revision",detail.meal.revision).put("foods",JSONArray().put(food))
            val action=if(item==null)MealAction.AddFood else { d.put("itemId",item.id).put("itemRevision",item.revision).put("originalFood",item.input);MealAction.EditFood }
            mealItemsCommand(action,d)
        }
    }
    require(p[1]=="capture")
    val kind=CaptureKind.entries.find{it.name==p[2]} ?: error("此旧表单类型暂无法识别，原草稿可继续查看。")
    val context=p.drop(3).joinToString("/")
    val zone=ZoneId.systemDefault().id
    var parent:String?=null
    val defaults=mutableMapOf<String,String>()
    var exact=target
    when(kind){
        CaptureKind.Refund->{
            val selected=group.values["secondary"]
            check(context.isBlank() || selected.isNullOrBlank() || selected==context){"原草稿关联的交易与手选的交易编号不同，请分别核对后从正确支出登记退款。"}
            val origin=selected ?: context
            require(origin.isNotBlank()){"旧退款草稿没有保存原交易编号。请从对应支出发起退款登记，原草稿可继续查看。"}
            val id=mealIdValue(origin);exact=DayRecordTarget("money","money_entry",id,null)
            val record=MoneyCorrectionRecord.read(raw ?: read(requireNotNull(exact.path)),id)
            check(record.type=="expense" && record.fields["currency"]=="CNY"){"原记录不是该草稿对应的人民币支出。"}
            parent=record.entryId
        }
        CaptureKind.Visit->if(context.isNotBlank()){
            val trip=requireNotNull(raw){"旧到访草稿的旅程编号无法验证。"} .getJSONObject("trip")
            check(trip.getString("id")==context);parent=context;defaults["option"]=trip.getString("time_zone")
        }
        CaptureKind.OwnedItem->if(context.isNotBlank()){
            val id=mealIdValue(context);val rows=read("/api/life/purchase-prices?item_id="+id+"&limit=1").getJSONArray("items").mealRows()
            val item=rows.singleOrNull()?.let(AfterSaleItem::price)
            check(item!=null && item.id==id){"原购买明细无法核对，已保留物品草稿。"}
            exact=DayRecordTarget("money","purchase",item.record,null);parent=id
        }
        else->require(context.isBlank()){"旧草稿的关联来源无法核对，仍可查看保存的内容。"}
    }
    val labels=when(kind){
        CaptureKind.Expense->fields("primary" to "金额（人民币）","option" to "收支类型（expense / income）","secondary" to "交易对方","category" to "分类","paymentMethod" to "支付方式",dateLabel,noteLabel)
        CaptureKind.Purchase->fields("primary" to "商家或商品","option" to "购买场景","secondary" to "实际付款金额（人民币）","category" to "渠道","paymentMethod" to "支付方式",dateLabel,noteLabel)
        CaptureKind.Refund->fields("primary" to "已到账金额（人民币）",dateLabel,noteLabel)
        CaptureKind.Health->fields("option" to "指标","primary" to "数值","secondary" to "单位",dateLabel,noteLabel)
        CaptureKind.Workout->fields("primary" to "运动类型","secondary" to "时长（分钟）",dateLabel,noteLabel)
        CaptureKind.Visit->fields("primary" to "到访地点","option" to "时区",dateLabel,noteLabel)
        CaptureKind.Trip->fields("primary" to "旅程名称","date" to "开始日期","secondary" to "结束日期",noteLabel)
        CaptureKind.OwnedItem->fields("primary" to "物品名称","secondary" to "存放位置","option" to "持有状态",dateLabel)
        CaptureKind.Project->fields("primary" to "项目名称","secondary" to "目标","option" to "状态",dateLabel)
        CaptureKind.Library->fields("primary" to "资料标题","option" to "资料类型","secondary" to "正文或链接",noteLabel)
        CaptureKind.Meal->error("请从餐食草稿继续填写。")
    }
    defaults.putIfAbsent("option",when(kind){CaptureKind.Expense->"expense";CaptureKind.Purchase->"offline_purchase";CaptureKind.Health->"weight";CaptureKind.Visit->zone;CaptureKind.Project->"active";CaptureKind.OwnedItem->"owned";CaptureKind.Library->"note";else->""})
    if(kind==CaptureKind.Health)defaults["secondary"]=when(group.values["option"] ?: defaults["option"]){
        "sleep_duration"->"分钟"
        else->homeMetricUnits[group.values["option"] ?: defaults["option"]].orEmpty()
    }
    return RecoveredForm("继续填写"+kind.label,labels,defaults,exact){v->
        fun field(k:String)=v[k].orEmpty().trim()
        val a=field("primary");val b=field("secondary");val opt=field("option");val note=field("note");val j=JSONObject()
        val date=if(kind==CaptureKind.Library)LocalDate.now() else LocalDate.parse(field("date"))
        val input=DailyEntryInput(date,if(kind==CaptureKind.Visit)ZoneId.of(opt).id else zone,name=a,note=note)
        when(kind){
            CaptureKind.Expense->LifeMoneyInput(date,opt,a,"CNY",b,field("category"),note).command(ZoneId.of(zone)).also{c->c.input.optional("payment_method",field("paymentMethod"))}
            CaptureKind.Purchase->input.copy(lines=a,choice=opt,amount=b).command(DailyEntry.Purchase,null,null).also{c->
                c.input.optional("channel_name_raw",field("category"));c.input.optJSONObject("payment")?.let{pay->pay.optional("payment_method",field("paymentMethod"));c.input.getJSONArray("items").getJSONObject(0).put("line_amount",pay.getString("amount"))}}
            CaptureKind.Refund->input.copy(amount=a).command(DailyEntry.Refund,parent,"CNY")
            CaptureKind.Workout->input.copy(minutes=b).command(DailyEntry.Workout,null,null).also{it.input.optional("session_type",a);if(note.isNotEmpty())it.input.put("detail",JSONObject().put("note",note))}
            CaptureKind.Trip->input.copy(end=LocalDate.parse(b)).command(DailyEntry.Trip,null,null)
            CaptureKind.Visit->input.command(DailyEntry.Visit,parent,null)
            CaptureKind.Health->{require(a.toBigDecimal().signum()>=0 && b.isNotBlank());JournalCommand(kind.capability,j.put("metric",opt).put("value",a).put("unit",b).put("occurred_on",date.toString()).put("time_zone",zone).optional("note",note))}
            CaptureKind.Project->{require(a.isNotEmpty() && b.isNotEmpty());JournalCommand(kind.capability,j.put("title",a).put("goal",b).put("starts_on",date.toString()).put("state",opt).put("milestones",JSONArray()).put("links",JSONArray()))}
            CaptureKind.OwnedItem->{require(a.isNotEmpty());JournalCommand(kind.capability,j.put("name",a).put("ownership_state",opt).put("started_on",date.toString()).put("documents",JSONArray()).optional("location",b).put("purchase_item_id",parent))}
            CaptureKind.Library->{val content=b.ifBlank{note};require(content.isNotBlank());val link=content.startsWith("https://") || content.startsWith("http://")
                JournalCommand(kind.capability,j.put("title",a.ifEmpty{content.lineSequence().first().take(300)}).put("item_type",opt).put(if(link)"url" else "text",content).put("tags",JSONArray()))}
            CaptureKind.Meal->error("该草稿类型已变化。")
        }
    }
}

private fun recoveredCorrection(parts:List<String>,target:DayRecordTarget,raw:JSONObject):RecoveredForm{
    require(parts.size==5){"原草稿缺少记录版本。"}
    val revision=parts[4].toInt()
    val id=target.id
    val labels=linkedMapOf<String,String>()
    val values=linkedMapOf<String,String>()
    fun label(key:String,label:String,value:String?=null){labels[key]=label;values[key]=value.orEmpty()}
    fun reason(v:Map<String,String>)=v["reason"].orEmpty().ifBlank{"从原记录更正草稿恢复"}.also{require(it.length<=500)}
    label("reason","更正说明")
    val build:(Map<String,String>)->JournalCommand=when(target.domain){
        "money"->{
            val entry=MoneyCorrectionRecord.read(raw,id);requireRevision(revision,entry.revision)
            val map=mapOf("primary" to "amount","secondary" to "category","date" to "date","option" to "counterparty","note" to "note")
            val titles=mapOf("primary" to "原币金额（"+entry.fields["currency"]+"）","secondary" to "分类","date" to "发生日期","option" to "交易对方","note" to "备注")
            map.forEach{(local,field)->label(local,titles.getValue(local),entry.fields[field])}
            val fn:(Map<String,String>)->JournalCommand={v->entry.correct(entry.fields.toMutableMap().apply{map.forEach{(local,field)->put(field,v[local].orEmpty())};put("reason",reason(v))})};fn
        }
        "meals"->{
            val meal=MealSnapshot.from(raw,"meal_id");check(meal.id==id);requireRevision(revision,meal.revision)
            label("option","餐别",meal.type);label("date","所属日期",meal.date.toString());label("note","备注",meal.note)
            val fn:(Map<String,String>)->JournalCommand={v->
                val day=LocalDate.parse(v.getValue("date"))
                require(meal.occurredAt==null || Instant.parse(meal.occurredAt).atZone(ZoneId.of(meal.zone)).toLocalDate()==day){"原餐有精确时间，不能在此更改所属日期。"}
                val type=v.getValue("option");require(type in mealLabels)
                val input=JSONObject().put("meal_id",id).put("expected_revision",revision).put("occurred_on",day.toString()).put("time_zone",meal.zone).put("meal_type",type)
                    .put("reason",reason(v)).put("occurred_at",meal.occurredAt).optional("note",v["note"].orEmpty())
                JournalCommand("life.correct_meal",input)
            };fn
        }
        "health"->{
            val fact=raw.getJSONObject("fact")
            check(raw.getString("kind")=="measurement" && fact.getString("id")==id && raw.isNull("raw") && fact.optBoolean("effective",true)){"原记录不是可更正的健康测量。"}
            requireRevision(revision,fact.getInt("revision"))
            label("primary","测量值",fact.getString("value"));label("secondary","原单位",fact.getString("unit"));label("option","自定义标签",fact.mealText("label"))
            label("date","发生日期",fact.getString("occurred_on"));label("note","备注",fact.mealText("note"))
            val fn:(Map<String,String>)->JournalCommand={v->
                val day=LocalDate.parse(v.getValue("date"));val at=fact.mealText("occurred_at");val zone=ZoneId.of(fact.getString("time_zone"))
                require(at==null || Instant.parse(at).atZone(zone).toLocalDate()==day){"该测量有精确时间，不能在此更改所属日期。"}
                val value=v.getValue("primary").toBigDecimal();require(value.signum()>=0 && v.getValue("secondary").isNotBlank())
                JournalCommand("health.correct_measurement",JSONObject().put("measurement_id",id).put("expected_revision",revision).put("metric",fact.getString("metric"))
                    .put("value",value.toPlainString()).put("unit",v.getValue("secondary")).put("time_zone",zone.id).put("occurred_on",day.toString())
                    .put("occurred_at",at).put("reason",reason(v)).optional("label",v["option"].orEmpty()).optional("note",v["note"].orEmpty()))
            };fn
        }
        "travel"->{
            val trip=raw.getJSONObject("trip");check(trip.getString("id")==id);requireRevision(revision,trip.getInt("revision"))
            label("primary","旅程名称",trip.getString("title"));label("date","开始日期",trip.getString("starts_on"))
            label("secondary","结束日期",trip.getString("ends_on"));label("note","备注",trip.mealText("note"))
            val fn:(Map<String,String>)->JournalCommand={v->
                val date=LocalDate.parse(v.getValue("date"));val end=LocalDate.parse(v.getValue("secondary"))
                val command=DailyEntryInput(date,trip.getString("time_zone"),name=v.getValue("primary"),note=v.getValue("note"),end=end).command(DailyEntry.Trip,null,null)
                JournalCommand("travel.correct_trip",command.input.put("trip_id",id).put("expected_revision",revision).put("reason",reason(v)))
            };fn
        }
        "library"->{
            val article=LifeLibraryLink(id,revision.toLong()).resolve(raw)
            label("primary","资料标题",article.title);label("secondary","正文或链接",article.text ?: article.url)
            label("date","资料日期",article.documentDate);label("option","资料分类",article.category)
            val fn:(Map<String,String>)->JournalCommand={v->
                val value=v["secondary"].orEmpty()
                val editLink=article.text.isNullOrEmpty() && !article.url.isNullOrEmpty()
                val cmd=LibraryEdit(LibraryAction.Revise,article.revision,title=v.getValue("primary"),
                    text=if(editLink)article.text.orEmpty() else value,url=if(editLink)value else article.url.orEmpty(),
                    category=v.getValue("option"),documentDate=v.getValue("date"),note=reason(v)).command(id,article)
                val revs=raw.optJSONArray("revisions")?.mealRows().orEmpty()
                revs.firstOrNull{it.optLong("revision")==article.revision}?.mealText("source_processing_job_id")?.let{cmd.input.put("source_processing_job_id",it)}
                cmd
            };fn
        }
        else->error("不支持该来源的更正。")
    }
    return RecoveredForm("继续原记录更正",labels,values,target,build)
}
