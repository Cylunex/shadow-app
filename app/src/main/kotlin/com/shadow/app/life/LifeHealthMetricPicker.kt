package com.shadow.app.life

import com.shadow.app.rememberExpandedSheetState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.shadow.app.ShadowFilterChip
import com.shadow.app.ShadowTextField
import com.shadow.app.ShadowTone

private enum class MetricGroup(val title: String, val tone: ShadowTone) {
    Size("体重与围度", ShadowTone.Cyan),
    Vitals("生命体征与血糖", ShadowTone.Pink),
    Composition("身体成分", ShadowTone.Purple),
    Other("检验与体能", ShadowTone.Gold)
}

private fun groupOf(key: String) = when (key) {
    "weight", "bmi", "height", "waist", "chest", "hip" -> MetricGroup.Size
    "heart_rate", "blood_pressure_systolic", "blood_pressure_diastolic", "temperature", "spo2",
    "blood_glucose" -> MetricGroup.Vitals
    "lab_value", "fitness_value" -> MetricGroup.Other
    else -> MetricGroup.Composition
}

private val metricAliases = mapOf(
    "bmi" to "身体质量指数 体质指数",
    "blood_pressure_systolic" to "血压 高压",
    "blood_pressure_diastolic" to "血压 低压",
    "spo2" to "血氧饱和度",
    "bmr" to "基础代谢率",
    "body_fat" to "体脂百分比"
)

internal fun matchingBodyMetrics(visible: Map<String, String>, query: String): Map<String, String> {
    val term = query.trim()
    return visible.filter { (key, label) ->
        groupOf(key).title == term ||
            listOfNotNull(label, key, metricAliases[key]).any { it.contains(term, ignoreCase = true) }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable internal fun BodyMetricPicker(
    visible: Map<String, String>, selected: String?, configure: () -> Unit, select: (String) -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        if (selected != null) {
            TextButton(onClick = { expanded = true }) {
                Icon(Icons.Outlined.Search, null, Modifier.size(18.dp))
                Spacer(Modifier.width(5.dp))
                Text("全部指标")
            }
        }
        TextButton(onClick = configure) { Text("显示与参考设置") }
    }
    if (selected == null) return
    InsightChoices(visible, selected, pick = select)
    if (!expanded) return
    ModalBottomSheet(
        onDismissRequest = { expanded = false },
        sheetState = rememberExpandedSheetState(),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        var query by rememberSaveable { mutableStateOf("") }
        val matches = remember(visible, query) { matchingBodyMetrics(visible, query) }
        Column(Modifier.fillMaxWidth().fillMaxHeight(.88f).imePadding().padding(horizontal = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LifeSectionTitle("身体指标", Modifier.weight(1f))
                IconButton(onClick = { expanded = false }) { Icon(Icons.Outlined.Close, "关闭指标列表") }
            }
            ShadowTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("搜索指标") }, placeholder = { Text("体脂、血压、BMI") },
                trailingIcon = if (query.isBlank()) null else ({
                    IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, "清空搜索") }
                }))
            key(query) {
                LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (matches.isEmpty()) item {
                        DataCaption("没有匹配的指标。已隐藏的指标可在「显示与参考设置」中恢复。")
                    }
                    for (group in MetricGroup.entries) {
                        val fields = matches.filterKeys { groupOf(it) == group }
                        if (fields.isEmpty()) continue
                        item(key = group.name) {
                            Text(group.title, Modifier.semantics { heading() }, color = group.tone.ink,
                                style = MaterialTheme.typography.titleSmall)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                fields.forEach { (key, label) ->
                                    ShadowFilterChip(selected == key, {
                                        expanded = false
                                        select(key)
                                    }, label = { Text(label) })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
