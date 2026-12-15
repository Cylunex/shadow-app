package com.shadow.app.life

import com.shadow.app.ShadowFilterChip
import com.shadow.app.ShadowCard
import com.shadow.app.Mark
import androidx.compose.ui.Alignment

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

internal val trainingEquipment = mapOf("bodyweight" to "徒手","dumbbell" to "哑铃")
internal val trainingDifficulty = mapOf("easy" to "入门","moderate" to "进阶","challenging" to "挑战")

@Composable internal fun TrainingFilter(label:String,options:Map<String,String>,value:String,onChange:(String)->Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        ShadowFilterChip(value.isEmpty(),{onChange("")},{Text("全部$label")})
        options.forEach { (key,title) -> ShadowFilterChip(value==key,{onChange(key)},{Text(title)}) }
    }
}

@Composable internal fun trainingRestRemaining(until: Long): Long {
    var now by remember(until) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(until) {
        while (now < until) {
            delay(((until - now - 1) % 1000) + 1)
            now = System.currentTimeMillis()
        }
    }
    return (until - now).coerceAtLeast(0).let { (it + 999) / 1000 }
}

@Composable internal fun TrainingRestTimer(remaining: Long, enabled: Boolean, change: ((JSONObject) -> Unit) -> Unit) {
    ShadowCard(padding = 12.dp, color = Mark.Health.wash) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("组间休息", style = MaterialTheme.typography.labelMedium, color = Mark.Health.ink)
                Text("$remaining 秒", style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"))
            }
            TextButton(onClick = { change { it.remove("restUntil") } }, enabled = enabled) { Text("结束休息") }
        }
    }
}

@Composable internal fun TrainingRestOptions(draft: JSONObject, enabled: Boolean, change: ((JSONObject) -> Unit) -> Unit) {
    val length = draft.optInt("restSeconds", 60)
    Text("完成一组后的休息时间", style = MaterialTheme.typography.labelLarge)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(30, 60, 90).forEach { seconds ->
            ShadowFilterChip(length == seconds, { change { it.put("restSeconds", seconds) } },
                { Text("${seconds}秒") }, enabled = enabled)
        }
    }
}

internal fun alternativeExercise(rows: JSONArray, index:Int, replacement:JSONObject): JSONArray {
    val source=rows.getJSONObject(index)
    val id=replacement.getString("id")
    require(source.getJSONObject("exercise").getString("id")!=id)
    val target=rows.mealRows().firstOrNull { it.getJSONObject("exercise").getString("id")==id }
    val originals=source.getJSONArray("sets").mealRows()
    val completed=originals.filter{it.optBoolean("done")}
    val count = originals.size - completed.size
    require(count > 0) { "这个动作已全部完成，请从动作库添加新动作。" }
    require((target?.getJSONArray("sets")?.length() ?: 0) + count <= 30) { "替代动作最多 30 组。" }
    require(completed.isEmpty() || target!=null || rows.length()<30) { "一次训练最多 30 个动作。" }
    val blanks=List(count){JSONObject().put("done",false)}
    val result=mutableListOf<JSONObject>()
    rows.mealRows().forEachIndexed { i,row ->
        when {
            i==index -> {
                if(completed.isNotEmpty())result += row.trainingCopy().put("sets",JSONArray(completed))
                if(target==null)result += trainingExerciseDraft(replacement).put("sets",JSONArray(blanks))
            }
            row===target -> result += row.trainingCopy().put("sets",JSONArray(row.getJSONArray("sets").mealRows()+blanks))
            else -> result+=row
        }
    }
    return JSONArray(result)
}
