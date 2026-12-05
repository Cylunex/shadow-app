package com.shadow.app.life

import androidx.compose.ui.text.input.ImeAction
import com.shadow.app.ShadowTextField
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowCheckRow
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal fun recipePortion(value:String?,base:String,portions:String):String? {
    val original=base.toBigDecimalOrNull()?.takeIf{it.signum()>0} ?: return null
    val target=portions.toBigDecimalOrNull()?.takeIf{it.signum()>0 && it.precision()<=18 && it.scale() in 0..6} ?: return null
    return value?.toBigDecimalOrNull()?.multiply(target)?.divide(original,MathContext.DECIMAL128)?.setScale(6,RoundingMode.HALF_UP)?.stripTrailingZeros()?.toPlainString()
}
internal fun recipeFromJsonLd(raw:String,url:String):KitchenDraft {
    require(raw.length in 1..200_000){"请粘贴不超过 20 万字的 Recipe JSON-LD。"}
    fun entries(v:Any?):List<Any> = when(v){is JSONArray->List(v.length()){v.get(it)};is String,is JSONObject->listOf(v);else->emptyList()}
    fun recipes(v:Any?):List<JSONObject> = entries(v).filterIsInstance<JSONObject>().flatMap{obj->
        listOf(obj)+entries(obj.opt("@graph")).filterIsInstance<JSONObject>()
    }.filter{obj->entries(obj.opt("@type")).any{it is String && it.substringAfterLast('/').equals("Recipe",true)}}
    val obj=recipes(JSONTokener(raw).nextValue()).singleOrNull() ?: error("请粘贴包含一份食谱的 Recipe JSON-LD。")
    val items=obj.getJSONArray("recipeIngredient")
    require(items.length() in 1..100){"食谱须有 1 至 100 项食材。"}
    val portion=Regex("^([0-9]+(?:\\.[0-9]+)?)\\s*(?:份|人份|servings?)?$",RegexOption.IGNORE_CASE)
        .matchEntire(entries(obj.opt("recipeYield")).filterIsInstance<String>().firstOrNull().orEmpty().trim())?.groupValues?.get(1).orEmpty()
    val pattern=Regex("^([0-9]+(?:\\.[0-9]+)?)\\s+(\\S+)\\s+(.+)$")
    val ingredients=(0 until items.length()).map{index->
        val original=items.getString(index).trim()
        val parts=pattern.matchEntire(original)
        val row=if(parts!=null)KitchenIngredient(parts.groupValues[3],parts.groupValues[1],parts.groupValues[2]) else KitchenIngredient(original,"","")
        row.also{it.json()}
    }
    fun steps(v:Any?,depth:Int):List<String>{
        require(depth<12){"来源中的做法嵌套过深。"}
        return entries(v).flatMap{x->when(x){
            is String->x.lines()
            is JSONObject->x.importText("text")?.let(::listOf) ?: listOfNotNull(x.importText("name"))+steps(x.opt("itemListElement"),depth+1)
            else->emptyList()
        }}.map(String::trim).filter(String::isNotEmpty)
    }
    val title=requireNotNull(obj.importText("name")){"来源缺少食谱名称。"}
    return KitchenDraft(KitchenAction.Recipe,mapOf("ingredientMode" to "full","title" to title,"servings" to portion,
        "instructions" to steps(obj.opt("recipeInstructions"),0).joinToString("\n"),"url" to url.trim().ifBlank{obj.importText("url").orEmpty()}),ingredients=ingredients)
}
@Composable internal fun RecipeImportBox(draft:KitchenDraft,change:(KitchenDraft)->Unit){
    var show by rememberSaveable{mutableStateOf(false)}
    var raw by remember{mutableStateOf("")};var url by rememberSaveable{mutableStateOf("")};var message by remember{mutableStateOf<String?>(null)}
    Column{
        TextButton(onClick={show=!show}){Text(if(show)"收起来源导入" else "从 Recipe JSON-LD 填入食谱")}
        if(show){
            ShadowTextField(url,{url=it},Modifier.fillMaxWidth(),label={Text("来源网页（选填）")},singleLine=true, imeAction = ImeAction.Next,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            ShadowTextField(raw,{if(it.length<=200_000)raw=it},Modifier.fillMaxWidth(),label={Text("粘贴 Recipe JSON-LD")},maxLines=6)
            OutlinedButton(onClick={runCatching{recipeFromJsonLd(raw,url)}.onSuccess{change(it);show=false;raw="";message=null}.onFailure{message=it.message ?: "无法读取这份食谱。"}}){
                Text(if(draft.ingredients.isEmpty() && draft.value("title").isEmpty())"预览到表单" else "用来源内容替换表单")
            };message?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        }
    }
}
@Composable internal fun RecipeIngredientEditor(draft:KitchenDraft,index:Int,ingredient:KitchenIngredient,change:(KitchenDraft)->Unit){
    val snapshot=ingredient.json()
    var expanded by rememberSaveable(index,snapshot.toString()){mutableStateOf(false)}
    var edit by rememberSaveable(index,snapshot.toString()){mutableStateOf(snapshot.toString())}
    var error by remember{mutableStateOf<String?>(null)}
    val fields=JSONObject(edit)
    fun update(k:String,v:Any?){val copy=JSONObject(edit);if(v==null || v=="" && k!="consumed_percent")copy.remove(k)else copy.put(k,v);edit=copy.toString();error=null}
    ShadowCard(padding = 12.dp) {
        Text(listOf(ingredient.name,ingredient.quantity,ingredient.unit).filter(String::isNotBlank).joinToString(" · "),style=MaterialTheme.typography.titleMedium)
        Row{
            TextButton(onClick={expanded=!expanded}){Text(if(expanded)"收起" else "编辑食材")}
            TextButton(onClick={change(draft.copy(ingredients=draft.ingredients.filterIndexed{i,_->i!=index}))}){Text("移除")}
            if(index>0) TextButton(onClick={val list=draft.ingredients.toMutableList();list.add(index-1,list.removeAt(index));change(draft.copy(ingredients=list))}){Text("上移")}
        }
        if(expanded){
            val labels=linkedMapOf("name" to "名称","quantity" to "数量","unit" to "单位","free_text" to "来源写法")
            labels.putAll(nutrientFields);labels["evidence_note"]="称量或估算依据"
            for ((k, l) in labels) {
                if (k == "consumed_fraction") {
                    MealPercentField(fields, true) { update("consumed_percent", it) }
                    continue
                }
                ShadowTextField(if (fields.isNull(k)) "" else fields.optString(k),
                    { update(k, it) }, Modifier.fillMaxWidth(), label = { Text(l) }, singleLine = k != "evidence_note",
                    imeAction = if (k != "evidence_note") ImeAction.Next else ImeAction.Unspecified,
                    keyboardOptions = KeyboardOptions(keyboardType = if (k == "quantity" || k in nutrientFields) KeyboardType.Decimal else KeyboardType.Text))
            }
            ImportChoice("净重依据",fields.optString("weight_basis"),mapOf("" to "未指定","measured_net" to "实际称量","payment_derived" to "按付款推算")){update("weight_basis",it)}
            ShadowCheckRow("估算值", fields.optBoolean("estimate"), { update("estimate", it) })
            if (fields.importText("food_ref_id") != null) DataCaption("已关联食物资料")
            error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
            Button(onClick={try{
                val validated = mealFoodInput(fields)
                fields.remove("consumed_percent")
                if (validated.has("consumed_fraction")) fields.put("consumed_fraction", validated.getString("consumed_fraction"))
                else fields.remove("consumed_fraction")
                val new=KitchenIngredient.from(fields)
                change(draft.copy(ingredients=draft.ingredients.toMutableList().apply{set(index,new)}))
                expanded=false
            }catch(e:Exception){error=e.message ?: "请核对食材。"}}){Text("应用食材更改")}
        }
    }
}
@Composable internal fun RecipeCooking(row:JSONObject){
    val key=row.getString("id")+":"+row.getInt("revision")
    val original=row.getString("servings")
    var servings by rememberSaveable(key){mutableStateOf(original)}
    var step by rememberSaveable(key){mutableIntStateOf(-1)}
    val steps=row.kText("instructions").orEmpty().lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
    val view=LocalView.current
    if(step in steps.indices)DisposableEffect(view){val prior=view.keepScreenOn;view.keepScreenOn=true;onDispose{view.keepScreenOn=prior}}
    Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
        if(step in steps.indices){
            com.shadow.app.ShadowCard(padding = 18.dp, highlight = com.shadow.app.Mark.Meal) {
                Text("第 ${step+1} 步 / 共 ${steps.size} 步", style = MaterialTheme.typography.labelLarge, color = com.shadow.app.Mark.Meal.ink)
                Text(steps[step], style = MaterialTheme.typography.headlineSmall)
            }
            Row{TextButton(onClick={step--}){Text(if(step==0)"食材" else "上一步")};Button(onClick={step=if(step==steps.lastIndex)-1 else step+1}){Text(if(step==steps.lastIndex)"完成烹饪" else "下一步")}}
        }else{
            ShadowTextField(servings,{servings=it.take(25)},Modifier.fillMaxWidth(),label={Text("想做几份")},singleLine=true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            val validScale = recipePortion("1",original,servings) != null
            if(!validScale)Text("请输入大于零的份数，最多六位小数。")
            val ingredients = row.kRows("items").sortedBy { it.getInt("position") }
            if (ingredients.isNotEmpty()) Text("食材 · ${ingredients.size} 项", style = MaterialTheme.typography.titleMedium)
            for(ingredient in ingredients){
                val snap=ingredient.getJSONObject("snapshot")
                val quantity=recipePortion(snap.kText("quantity"),original,servings)?.let{"$it ${snap.kText("unit").orEmpty()}"}
                val grams=recipePortion(snap.kText("amount_g"),original,servings)?.let{"净重 $it g"}
                ValueFacts(listOf(snap.getString("name") to listOfNotNull(quantity,grams).joinToString(" · ").ifBlank { if (validScale) "用量未记录" else "等待填写份数" }))
                HorizontalDivider()
            }
            if(steps.isNotEmpty()) {
                Button(onClick={step=0}){Text("开始逐步烹饪")};steps.forEachIndexed{i,text->Text("${i+1}. $text")}
            }
            row.kText("source_url")?.let{source->Text("食谱来源",style=MaterialTheme.typography.titleMedium);SelectionContainer{Text(source)}}
        }
    }
}
