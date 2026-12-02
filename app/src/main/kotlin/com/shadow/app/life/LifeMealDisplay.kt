package com.shadow.app.life

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.json.JSONObject

internal fun JSONObject.mealFoodForDisplay() = JournalFood(
    getString("name"), mealText("quantity"), mealText("unit"),
    nutrientFields.mapNotNull { (key,label) -> mealText(key)?.let { label to it } },
    optBoolean("estimate") || mealText("provenance") == "estimated" || mealText("weight_basis") == "payment_derived",
    mealText("evidence_note")
)

private fun JournalFood.metric(key: String): BigDecimal? =
    nutrients.firstOrNull { it.first == nutrientFields[key] }?.second?.toBigDecimalOrNull()

internal fun mealEnergy(foods: List<JournalFood>): Pair<String,String>? {
    val known = foods.mapNotNull { food ->
        food.metric("energy_kcal")?.let { it * (food.metric("consumed_fraction") ?: BigDecimal.ONE) }
    }
    if (known.isEmpty()) return null
    val amount = known.fold(BigDecimal.ZERO, BigDecimal::add).setScale(0, java.math.RoundingMode.HALF_UP).toPlainString()
    val estimated = foods.count { it.estimated && it.metric("energy_kcal") != null }
    return "$amount 千卡" to listOfNotNull("按食用比例 · ${known.size}/${foods.size} 项有能量记录",
        "其中 $estimated 项估算".takeIf { estimated > 0 }).joinToString(" · ")
}

internal fun MealSnapshot.recordedTime(viewerZone: ZoneId = ZoneId.systemDefault()): String? = occurredAt?.let { stamp ->
    runCatching {
        val local = Instant.parse(stamp).atZone(ZoneId.of(zone))
        val clock = local.format(DateTimeFormatter.ofPattern(if (local.toLocalDate() == date) "HH:mm" else "yyyy-MM-dd HH:mm"))
        if (viewerZone.rules.getOffset(local.toInstant()) == local.offset) clock
        else "$clock UTC" + local.offset.id.takeUnless { it == "Z" }.orEmpty()
    }.getOrNull()
}

@Composable internal fun MealFoodRow(food: JournalFood, actions: (@Composable () -> Unit)? = null) {
    Surface(Modifier.fillMaxWidth(),shape = MaterialTheme.shapes.medium,color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(14.dp),verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SelectionContainer { Text(food.name,style = MaterialTheme.typography.titleMedium) }
            val portion = listOfNotNull(food.quantity,food.unit).joinToString(" ")
            if (portion.isNotBlank()) Text(portion,style = MaterialTheme.typography.titleLarge)
            food.metric("consumed_fraction")?.let { fraction ->
                Text("食用 ${fraction.movePointRight(2).stripTrailingZeros().toPlainString()}%",style = MaterialTheme.typography.labelLarge)
                ValueBar(valueFraction(fraction,BigDecimal.ONE))
            }
            val measures = food.nutrients.filter { it.first != nutrientFields["consumed_fraction"] }
            if (measures.isNotEmpty()) {
                Text(if (food.estimated) "原份量计量 · 估算" else "原份量计量",style = MaterialTheme.typography.labelMedium)
                ValueFacts(measures.map { (label,value) ->
                    val unit = label.substringAfter("（","").substringBefore("）")
                    label.substringBefore("（") to listOf(value,unit).filter(String::isNotBlank).joinToString(" ")
                })
            }
            food.evidence?.let { Text("依据 · $it",style = MaterialTheme.typography.bodySmall) }
            actions?.invoke()
        }
    }
}
