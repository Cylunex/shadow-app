package com.shadow.app.life

import com.shadow.app.ShadowSearchBar

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

internal data class MealFoodChoice(val key: String, val name: String, val caption: String, val id: String?, val snapshot: JSONObject?)
internal data class MealFoodOptions(val choices: List<MealFoodChoice>, val next: String?)

internal fun profileFood(row: JSONObject): JSONObject {
    val item = JSONObject().put("name", row.getString("dish")).put("food_ref_id",mealIdValue(row.getString("id")))
    val portion = row.optJSONObject("profile")?.optJSONObject("portion") ?: return item
    for ((src,dest) in mapOf("quantity" to "quantity","unit" to "unit","grams" to "amount_g")) {
        portion.mealText(src)?.let { item.put(dest,it) }
    }
    portion.optJSONObject("nutrients")?.let { nutrients ->
        diningNutrients.keys.forEach { key -> nutrients.mealText(key)?.let { item.put(key,it) } }
    }
    return item.put("estimate",portion.getBoolean("estimated")).put("provenance","reference_snapshot")
        .put("evidence_note","菜品档案第${row.getInt("revision")}版的常用份量 · ${portion.getString("basis")}".take(500))
}

internal suspend fun mealFoodOptions(query: String, date: LocalDate, zone: String, after: String?,
    get: suspend (String) -> JSONObject): MealFoodOptions {
    if (query.isBlank()) {
        val result = get(diningPath("merchant-menu",mapOf("browse" to "1","limit" to "1","on" to date.toString(),"time_zone" to zone)))
        val choices = result.getJSONObject("directory").getJSONArray("dishes").mealRows().map { row ->
            val name=row.getString("name")
            val merchant=row.mealText("merchant")
            val id=row.mealText("food_id")
            MealFoodChoice(id ?: JSONArray(listOf(merchant,name)).toString(),name,
                listOfNotNull(merchant,"${row.getInt("meals")} 餐").joinToString(" · "),id,null)
        }
        return MealFoodOptions(choices.distinctBy { it.key },null)
    }
    val params = mapOf("query" to query,"with_profiles" to "1","limit" to "30","after" to after.orEmpty())
    val result = get(diningPath("merchant-menu",params))
    return MealFoodOptions(result.getJSONArray("items").mealRows().map { row ->
        val id=row.getString("id")
        MealFoodChoice(id,row.getString("dish"),row.getString("name"),id,profileFood(row))
    },result.mealText("next"))
}

internal fun mergeMealFoods(foods: JSONArray, add: List<JSONObject>): JSONArray {
    val existing = foods.mealRows().filterNot { it.length() == 0 || it.length()==1 && it.has("name") && it.optString("name").isBlank() }
    require(add.isNotEmpty() && existing.size + add.size <= 100) { "每餐最多 100 道菜。" }
    return JSONArray(existing + add)
}

@Composable internal fun MealFoodPicker(model: MealItemsModel, close: () -> Unit) {
    var input by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var cursor by remember(query) { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var choices by remember(query) { mutableStateOf(emptyList<MealFoodChoice>()) }
    val used = remember(query) { mutableSetOf<String>() }
    var next by remember(query) { mutableStateOf<String?>(null) }
    var loading by remember(query) { mutableStateOf(true) }
    var error by remember(query) { mutableStateOf<String?>(null) }
    var selectedJson by rememberSaveable { mutableStateOf("{}") }
    val selected=remember(selectedJson) { JSONObject(selectedJson) }
    val selectedKeys = selected.keys().asSequence().toSet()
    var adding by remember { mutableStateOf(false) }
    val max = (if (model.mode == MealAction.Create) 100 else 1) - model.draft.getJSONArray("foods").mealRows().count {
        it.length() > 0 && !(it.length()==1 && it.has("name") && it.optString("name").isBlank())
    }
    LaunchedEffect(query,cursor,retry) {
        loading=true
        error=null
        try {
            val result=model.foodOptions(query,cursor)
            require(result.next==null || result.next!=cursor && result.next !in used) { "暂时无法继续翻页。" }
            choices=(choices+result.choices).distinctBy { it.key }
            cursor?.let(used::add)
            next=result.next
        } catch(c:CancellationException) { throw c } catch(e:Exception) { error=e.message ?: "读取菜品失败。" }
        finally { loading=false }
    }
    LaunchedEffect(adding) {
        if (!adding) return@LaunchedEffect
        try {
            model.addSelectedFoods(selectedKeys.map { key -> selected.getJSONObject(key) })
            close()
        } catch(c:CancellationException) { throw c } catch(e:Exception) { error=e.message ?: "未能添加菜品。" }
        finally { adding=false }
    }
    Column(Modifier.fillMaxSize().imePadding().padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        ShadowSearchBar(input, { input = it.take(160) }, "搜索门店菜品", submitEnabled = !adding && !loading,
            onSubmit = { query = input.trim(); retry++ }, onClear = { input = ""; query = "" })
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Text(if(query.isEmpty()) "常吃菜品" else "搜索结果",style=MaterialTheme.typography.titleMedium)
            if(query.isNotEmpty())TextButton(onClick={input="";query=""},enabled=!adding){Text("回到常吃菜品")}
        }
        if(loading || adding)LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { JournalError(it) { retry++ } }
        LazyColumn(Modifier.weight(1f)) {
            if(!loading && error==null && choices.isEmpty())item{Text(if(query.isBlank()) "还没有常吃菜品，可搜索菜名或手动填写。" else "没有匹配的菜品。")}
            items(choices,key={it.key}) { row ->
                val checked = row.key in selectedKeys
                Surface(onClick={
                    selectedJson=JSONObject(selectedJson).apply {
                        if(checked) remove(row.key) else put(row.key,JSONObject().put("name",row.name).put("id",row.id).put("snapshot",row.snapshot))
                    }.toString()
                },enabled=!adding && (checked || selectedKeys.size<max),shape=MaterialTheme.shapes.medium) {
                    ListItem(supportingContent = { Text(row.caption) }, trailingContent = { Checkbox(checked, null) }) {
                        Text(row.name)
                    }
                }
            }
            next?.let { item { TextButton(onClick={cursor=it},enabled=!adding && !loading){Text("更多菜品")} } }
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick=close,enabled=!adding){Text("返回")}
            Button(onClick={adding=true},enabled=!adding && selectedKeys.isNotEmpty() && selectedKeys.size<=max){Text("加入 ${selectedKeys.size} 道菜")}
        }
    }
}
