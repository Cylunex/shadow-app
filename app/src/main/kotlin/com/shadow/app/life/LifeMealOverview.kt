package com.shadow.app.life

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.shadow.app.Mark
import com.shadow.app.MetricGrid
import com.shadow.app.ShadowRow
import com.shadow.app.ShadowRowDivider
import java.math.BigDecimal
import java.math.RoundingMode

internal data class MealMacro(val label: String, val grams: String, val known: Int, val estimated: Boolean)

internal fun mealMacros(foods: List<JournalFood>): List<MealMacro> =
    listOf("protein_g" to "蛋白质", "carb_g" to "碳水", "fat_g" to "脂肪").mapNotNull { (key, label) ->
        var total = BigDecimal.ZERO
        var known = 0
        var estimated = false
        for (food in foods) {
            val grams = food.consumedNutrient(key) ?: continue
            known++
            total += grams
            estimated = estimated || food.estimated
        }
        if (known == 0) return@mapNotNull null
        val rounded = total.setScale(1, RoundingMode.HALF_UP)
        val display = if (total.signum() > 0 && rounded.signum() == 0) "<0.1" else rounded.stripTrailingZeros().toPlainString()
        MealMacro(label, display, known, estimated)
    }

@Composable internal fun MealMacros(foods: List<JournalFood>) {
    val macros = remember(foods) { mealMacros(foods) }
    if (macros.isEmpty()) return
    val partial = macros.any { it.known < foods.size }
    MetricGrid(macros.map { metric ->
        val coverage = if (partial) " ${metric.known}/${foods.size}" else ""
        metric.label + coverage to "${metric.grams} 克"
    }, MaterialTheme.typography.titleMedium, preferThreeColumns = true, itemColors = macros.map { nutrientInk(it.label) })
    DataCaption(listOfNotNull("按食用比例折算", "仅统计有数据的菜品".takeIf { partial },
        "含估算".takeIf { macros.any(MealMacro::estimated) }).joinToString(" · "))
}

private val dailySlots = listOf("breakfast", "lunch", "dinner", "snack")

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun MealIntakeOverview(
    meals: List<JournalMeal>,
    record: ((String) -> Unit)?,
    open: (JournalMeal) -> Unit,
) {
    val grouped = remember(meals) { meals.groupBy(JournalMeal::mealType) }
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = filter?.takeIf { it in grouped && it in mealLabels }
    val visible = selected?.let(grouped::get) ?: meals
    val slots = mealLabels.keys.filter { it in grouped || (record != null && it in dailySlots) }
    if (slots.isNotEmpty()) BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = when {
            LocalDensity.current.fontScale > 1.3f || maxWidth < 252.dp -> 2
            slots.size == 5 -> if (maxWidth >= 318.dp) 5 else 3
            else -> 4
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (row in slots.chunked(columns)) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (type in row) {
                    val count = grouped[type].orEmpty().size
                    val label = mealLabels.getValue(type)
                    val active = selected == type
                    val action = when {
                        count == 0 -> "记$label"
                        active -> "显示全部餐食"
                        else -> "查看$label，共 ${count} 条"
                    }
                    val colors = MaterialTheme.colorScheme
                    Surface(selected = active, onClick = {
                        filter = if (active || count == 0) null else type
                        if (count == 0) record?.invoke(type)
                    }, modifier = Modifier.weight(1f).semantics { contentDescription = action },
                        shape = MaterialTheme.shapes.medium,
                        color = if (active) Mark.Meal.accent else colors.surfaceContainerHigh,
                        contentColor = if (active) Mark.Meal.onAccent else colors.onSurface) {
                        Column(Modifier.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(label, style = MaterialTheme.typography.labelLarge)
                            Text(if (count == 0) "＋ 记录" else "$count 条",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (active) Mark.Meal.onAccent else if (count == 0) Mark.Meal.ink else colors.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
    if (selected != null) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { filter = null },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)) {
                Text("全部餐食")
            }
            if (record != null) FilledTonalButton(onClick = { record(selected) },
                colors = ButtonDefaults.filledTonalButtonColors(containerColor = Mark.Meal.tileColor,
                    contentColor = Mark.Meal.tileInk)) {
                Text("再记${mealLabels.getValue(selected)}")
            }
        }
    }
    if (meals.isEmpty()) DataCaption("今天还没有记录餐食")
    MealMacros(remember(visible) { visible.flatMap(JournalMeal::foods) })
    visible.forEachIndexed { index, meal ->
        if (index > 0) ShadowRowDivider()
        val title = listOfNotNull(mealLabels[meal.mealType] ?: "餐食", meal.snapshot?.recordedTime()).joinToString(" · ")
        val detail = meal.foods.joinToString("、", limit = 4, truncated = "…") { it.name }.ifBlank {
            meal.note?.takeIf { it.isNotBlank() } ?: if (meal.photos.isNotEmpty()) "仅保存了图片" else "查看餐食详情"
        }
        val energy = mealEnergy(meal.foods)?.first
        val stacked = LocalDensity.current.fontScale > 1.2f
        val note = if (stacked && energy != null) "$detail · 已知 $energy" else detail
        ShadowRow(Mark.Meal, title, note, if (stacked) "" else energy.orEmpty(), titleMaxLines = 2, open = { open(meal) })
    }
}
