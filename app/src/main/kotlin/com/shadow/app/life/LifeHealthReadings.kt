package com.shadow.app.life

import com.shadow.app.Mark

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.json.JSONObject

internal fun JSONObject.readings(vararg fields: Triple<String, String, String>) = fields.mapNotNull { (key, label, unit) ->
    reviewText(key)?.let {
        val reading = when {
            key in setOf("distance_km", "calories_kcal", "effective_calories_kcal") -> it.healthNumberText()
            unit.isNotBlank() -> it.decimalText()
            else -> it
        }
        label to listOf(reading, unit).filter(String::isNotBlank).joinToString(" ")
    }
}

@Composable internal fun TrainingSetTable(sets: List<JSONObject>) {
    if (sets.isEmpty()) return
    val load = sets.any { it.mealText("load_kg") != null }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp)) {
            for (title in listOfNotNull("组次", "完成量", "每只重量".takeIf { load })) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        sets.forEachIndexed { index, set ->
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(horizontal = 10.dp, vertical = 9.dp)) {
                Text("第 ${index + 1} 组", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = Mark.Health.ink)
                val reps = set.mealText("reps")
                Text(reps?.let { "$it 次" } ?: set.mealText("seconds")?.let { "$it 秒" } ?: "未记录", Modifier.weight(1f))
                if (load) Text(set.mealText("load_kg")?.let { "${it.healthNumberText()} kg" } ?: "未记录", Modifier.weight(1f))
            }
        }
    }
}

@Composable internal fun LabReading(row: JSONObject, source: String, divider: Boolean = true, open: () -> Unit) {
    val reference = row.reviewText("reference")
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = open).padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1.3f)) {
            Text(row.getString("raw_name"), style = MaterialTheme.typography.titleSmall)
            Text(source, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            reference?.let { Text("参考范围 $it", style = MaterialTheme.typography.bodySmall) }
        }
        Text(labValue(row), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            textAlign = TextAlign.End, color = MaterialTheme.colorScheme.primary)
    }
    if (divider) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable internal fun NutrientReading(key: String, entry: JSONObject, divider: Boolean = true) {
    val (label, unit) = dietNutrients.getValue(key)
    val known = entry.getInt("known_items")
    val estimates = entry.getInt("estimated_items")
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1.35f)) {
            Text(label, style = MaterialTheme.typography.titleSmall)
            Text("有值 $known 项 · 含估算 $estimates 项", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(entry.reviewText("known_total")?.let { "${it.decimalText()} $unit" } ?: "未记录", Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"), textAlign = TextAlign.End)
    }
    if (divider) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}
