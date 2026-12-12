package com.shadow.app.life

import androidx.compose.ui.text.input.ImeAction
import com.shadow.app.ShadowDateField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType

import com.shadow.app.Mark
import com.shadow.app.ShadowTextField
import com.shadow.app.ShadowFilterChip
import com.shadow.app.ShadowSearchBar

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDate

@Composable internal fun DiningBrowseForm(merchant: String, merchants: List<String>, query: String,
    showQuery: Boolean, enabled: Boolean, search: (String, String) -> Unit) {
    var name by rememberSaveable(query) { mutableStateOf(query) }
    var menu by remember { mutableStateOf(false) }
    var enteringShop by rememberSaveable { mutableStateOf(false) }
    var shop by rememberSaveable(merchant) { mutableStateOf(merchant) }
    fun select(value: String) { menu = false; search(value, name.trim()) }
    Box {
        ShadowFilterChip(merchant.isNotBlank(), { menu = true }, enabled = enabled,
            modifier = Modifier.semantics { contentDescription = "筛选门店" },
            leadingIcon = { Icon(Icons.Outlined.ArrowDropDown, null) }, label = {
                Text(merchant.ifBlank { "全部门店" }, maxLines = 1, overflow = TextOverflow.Ellipsis)
            })
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem(text = { Text("全部门店") }, onClick = { select("") })
            for (option in (merchants + merchant).filter(String::isNotBlank).distinct()) {
                DropdownMenuItem(text = { Text(option) }, onClick = { select(option) })
            }
            DropdownMenuItem(text = { Text("按名称选门店") }, onClick = { menu = false; enteringShop = true })
        }
    }
    if (enteringShop) AlertDialog(onDismissRequest = { enteringShop = false },
        title = { Text("按名称选门店") },
        text = { ShadowTextField(shop, { shop = it.take(160) }, label = { Text("门店名称") }, singleLine = true) },
        confirmButton = { TextButton(onClick = { enteringShop = false; select(shop.trim()) },
            enabled = shop.isNotBlank() && enabled) { Text("应用") } },
        dismissButton = { TextButton(onClick = { enteringShop = false }) { Text("取消") } })
    if (showQuery) ShadowSearchBar(name, { name = it.take(160) }, "菜名或别名", onSubmit = { search(merchant, name.trim()) },
        submitEnabled = enabled, onClear = { name = ""; search(merchant, "") })
}

@Composable internal fun DiningDishDetail(body:JSONObject,row:JSONObject,open:(String,String)->Unit) {
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Text(body.diningText("merchant"),style=MaterialTheme.typography.titleMedium)
        val profile=row.optJSONObject("profile")
        if (profile!=null) {
            for ((key,label) in mapOf("stall" to "档口","cooking" to "做法")) profile.diningText(key).takeIf(String::isNotBlank)?.let { Text("$label　$it") }
            profile.optJSONArray("aliases")?.let { a -> if(a.length()>0) Text("别名　"+List(a.length(),a::getString).joinToString("、")) }
            profile.optJSONArray("groups")?.let { a -> if(a.length()>0) Text(List(a.length()){diningGroups[a.getString(it)]}.filterNotNull().joinToString("、")) }
            if(!profile.isNull("staple")) Text(if(profile.getBoolean("staple")) "主食" else "非主食")
            profile.optJSONObject("portion")?.let { p ->
                val portion = listOfNotNull((p.diningText("quantity") + p.diningText("unit")).takeIf(String::isNotEmpty),
                    p.diningText("grams").takeIf(String::isNotEmpty)?.let { "$it 克" }).joinToString(" · ")
                ValuePanel(if (p.optBoolean("estimated")) "每份用量 · 估算" else "每份用量", portion.ifBlank { "未记录" }, Mark.Meal) {
                    p.diningText("basis").takeIf(String::isNotBlank)?.let { Text("份量依据 · $it",style=MaterialTheme.typography.bodySmall) }
                    p.optJSONObject("nutrients")?.let { n ->
                        NutrientFacts(diningNutrients.mapNotNull { (key,label) ->
                            n.diningText(key).takeIf(String::isNotEmpty)?.let { value ->
                                label.substringBefore("（") to "$value ${label.substringAfter("（").substringBefore("）")}"
                            }
                        })
                    }
                }
            }
        }
        row.diningRows("evidence").forEach { evidence ->
            val meal=evidence.opt("meal_id") as? String; val photo=evidence.opt("library_item_id") as? String
            when { meal!=null -> TextButton(onClick={open("meal",meal)}){Text("查看来源餐食")}
                photo!=null -> TextButton(onClick={open("library_item",photo)}){Text("查看菜单原件")}
                else -> evidence.diningText("note").takeIf(String::isNotEmpty)?.let { Text("来源　$it") } }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun DiningEditor(page:String,row:JSONObject?,shop:String,name:String,day:LocalDate,draft:JournalCommandDraft,
    editing: (Boolean, Boolean) -> Unit, save:suspend(JournalCommand)->Unit,open:()->Unit) {
    val scope=rememberCoroutineScope()
    // Persist the editable values across rotation. The committed write retains its original command ID.
    val start=remember(row,day){ JSONObject(diningForm(row,day)).apply {
        put("merchant",row?.diningText("shop_name").orEmpty().ifBlank { shop })
        put("source",row?.diningText("shop_source").orEmpty().ifBlank { "门店" })
        if(page=="prefEdit") { put("dish",row?.diningText("dish_name").orEmpty().ifBlank { name });put("note",row?.diningText("note").orEmpty())
            put("preference",row?.diningText("preference").orEmpty().ifBlank { "repeat" }) }
        put("groups",row?.optJSONObject("profile")?.optJSONArray("groups") ?: org.json.JSONArray())
    } }
    var form by rememberSaveable(draft.draftId) { mutableStateOf(start.toString()) }
    val values=remember(form){JSONObject(form)}
    fun set(key:String,value:Any){form=JSONObject(form).put(key,value).toString()}
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var enqueued by rememberSaveable(draft.draftId) { mutableStateOf(false) }
    androidx.compose.runtime.SideEffect { editing(draft.receipt == null && !enqueued && form != start.toString(), busy) }
    val editable = !busy && !draft.checking && !draft.observationError && draft.receipt==null && !enqueued
    @Composable fun field(key:String,label:String,multi:Boolean=false,enabled:Boolean=editable,next:Boolean=false){
        if (key in setOf("from", "to")) ShadowDateField(values.diningText(key), label, enabled) { set(key, it) }
        else ShadowTextField(values.diningText(key), { set(key, it) }, label = { Text(label) }, enabled = enabled,
            modifier = Modifier.fillMaxWidth(), singleLine = !multi,
            imeAction = if (next) ImeAction.Next else ImeAction.Unspecified,
            keyboardOptions = KeyboardOptions(keyboardType = if (key in diningNutrients ||
                key in setOf("quantity", "grams", "price", "perGrams", "stapleFee")) KeyboardType.Decimal else KeyboardType.Text))
    }
    @Composable fun options(key:String,options:Map<String,String>){ FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)){
        options.forEach{(k,label)->ShadowFilterChip(selected=values.diningText(key)==k,onClick={set(key,k)},label={Text(label)},enabled=editable)}
    } }
    val tags=values.getJSONArray("groups").let{ a->List(a.length(),a::getString).toSet() }
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
        field("merchant", "门店", enabled = editable && row == null, next = true)
        field("dish", "菜名", enabled = editable && (page != "prefEdit" || row == null), next = true)
        if(page=="prefEdit"){
            field("source","来源",enabled=editable && row==null)
            options("preference",diningPreferences.filterKeys{it!="cleared" || row!=null})
            field("note","备注",true)
        }else{
            field("stall","档口",next=true);field("aliases","别名（每行一个）",true);field("cooking","做法")
            Text("食物类别");FlowRow{diningGroups.forEach{(key,label)->ShadowFilterChip(selected=key in tags,
                onClick={set("groups",org.json.JSONArray((if(key in tags) tags-key else tags+key).toList()))},enabled=editable,label={Text(label)})}}
            options("staple", mapOf("" to "主食属性未填写","true" to "主食","false" to "非主食"))
            var portion by rememberSaveable { mutableStateOf(values.diningText("quantity").isNotEmpty()) }
            TextButton(onClick={portion=!portion}){Text(if(portion)"收起份量与营养" else "份量与营养")}
            if(portion){field("quantity","每份数量",next=true);field("unit","单位",next=true);field("grams","克重",next=true);field("portionBasis","份量依据")
                options("estimated",mapOf("false" to "实测","true" to "估算"))
                diningNutrients.forEach { (key,label) -> field(key,label,next = key != diningNutrients.keys.last()) }}
            var price by rememberSaveable { mutableStateOf(false) }
            TextButton(onClick={price=!price}){Text(if(price)"收起档口价格" else "登记档口价格")}
            if(price){field("priceName","价目名称"); options("priceMode",mapOf("per_portion" to "按份","by_weight" to "按克"))
                field("price","价格（元）",next=true);if(values.diningText("priceMode")=="by_weight")field("perGrams","每份克数",next=true)
                field("stapleFee","主食费（元）");field("from","生效日期");field("to","失效日期（当天起不适用）")}
            field("basis","资料或价格来源",true)
        }
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        draft.receipt?.let{Text(it.message);if(it.status==JournalStatus.COMMITTED && values.diningText("preference")!="cleared")TextButton(onClick=open){Text("查看原记录")}}
        if(draft.observationError)Text("暂时无法核对提交状态，请返回后重开。")
        Button(enabled=editable,onClick={
            if(!busy){busy=true;scope.launch{try{
                val map=values.keys().asSequence().associateWith(values::diningText)
                val command=if(page=="prefEdit"){
                    val input=JSONObject().put("shop_name",map.getValue("merchant").trim()).put("shop_source",map.getValue("source").trim())
                        .put("dish_name",map.getValue("dish").trim()).put("preference",map.getValue("preference")).put("note",map.getValue("note").trim())
                    require(listOf("shop_source","shop_name","dish_name").all { input.getString(it).isNotBlank() }){"请填写来源、门店和菜名。"}
                    if(row!=null){input.put("expected_revision",row.getInt("revision"));row.opt("purchase_item_id")?.takeUnless { it==JSONObject.NULL }?.let{input.put("purchase_item_id",it)}}
                    JournalCommand("life.save_dish_preference",input)
                }else diningDishCommand(map,row,tags,map.getValue("merchant"))
                save(command);enqueued=true
            }catch(cancel:CancellationException){throw cancel}catch(e:Exception){error=e.message ?:"保存失败。"}finally{busy=false}}}
        }){Text("保存")}
    }
}
