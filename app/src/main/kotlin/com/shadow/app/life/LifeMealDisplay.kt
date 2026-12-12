package com.shadow.app.life

import com.shadow.app.ShadowFilterChip
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable

import com.shadow.app.ShadowCard
import com.shadow.app.Mark
import com.shadow.app.ShadowTone

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.json.JSONObject

@Composable internal fun nutrientInk(label: String): Color? = when (label.substringBefore('（')) {
    "能量" -> ShadowTone.Orange.ink
    "蛋白质" -> ShadowTone.Blue.ink
    "碳水化合物", "碳水" -> ShadowTone.Purple.ink
    "脂肪" -> ShadowTone.Gold.ink
    "膳食纤维" -> ShadowTone.Green.ink
    "钠" -> ShadowTone.Cyan.ink
    "钙" -> ShadowTone.Pink.ink
    else -> null
}

@Composable internal fun NutrientFacts(facts: List<Pair<String, String>>) {
    ValueFacts(facts) { nutrientInk(it) }
}

internal fun JSONObject.mealFoodForDisplay() = JournalFood(
    getString("name"), mealText("quantity"), mealText("unit"),
    nutrientFields.mapNotNull { (key,label) -> mealText(key)?.let { label to it } },
    optBoolean("estimate") || mealText("provenance") == "estimated" || mealText("weight_basis") == "payment_derived",
    mealText("evidence_note")
)

private fun JournalFood.metric(key: String): String? {
    val label = nutrientFields[key] ?: return null
    return nutrients.firstOrNull { it.first == label }?.second
}

internal data class NutrientTotal(val amount: BigDecimal, val known: Int, val estimated: Int)

internal fun consumedTotal(foods: List<JournalFood>, key: String): NutrientTotal? {
    var total = BigDecimal.ZERO
    var known = 0
    var estimated = 0
    for (food in foods) {
        val amount = food.metric(key)?.toBigDecimalOrNull()?.takeIf { it.signum() >= 0 } ?: continue
        val fraction = food.metric("consumed_fraction")
        if (fraction == null) total += amount
        else {
            val share = fraction.toBigDecimalOrNull()?.takeIf { it >= BigDecimal.ZERO && it <= BigDecimal.ONE } ?: continue
            total += amount * share
        }
        known++
        if (food.estimated) estimated++
    }
    return if (known == 0) null else NutrientTotal(total, known, estimated)
}

internal fun mealEnergy(foods: List<JournalFood>): Pair<String,String>? {
    val (total, known, estimated) = consumedTotal(foods, "energy_kcal") ?: return null
    val amount = total.setScale(0, java.math.RoundingMode.HALF_UP).toPlainString()
    return "$amount 千卡" to listOfNotNull("按食用比例 · $known/${foods.size} 项有能量记录",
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

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun MealFoodRow(food: JournalFood, actions: (@Composable () -> Unit)? = null) {
    ShadowCard(padding = 0.dp) {
        Column(Modifier.padding(14.dp),verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val portion = listOfNotNull(food.quantity,food.unit).joinToString(" ")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                SelectionContainer(Modifier.weight(1f)) { Text(food.name, style = MaterialTheme.typography.titleMedium) }
                if (portion.isNotBlank()) Text(portion, Modifier.widthIn(max = 112.dp), style = MaterialTheme.typography.titleMedium)
            }
            val portionFraction = food.metric("consumed_fraction")?.toBigDecimalOrNull()
            portionFraction?.let { fraction ->
                Text("食用 ${fraction.movePointRight(2).stripTrailingZeros().toPlainString()}%",style = MaterialTheme.typography.labelLarge)
                ValueBar(valueFraction(fraction,BigDecimal.ONE), Mark.Meal)
            }
            val measures = food.nutrients.filter { it.first != nutrientFields["consumed_fraction"] }
            if (measures.isNotEmpty()) {
                val canSwitch = portionFraction != null && portionFraction >= BigDecimal.ZERO && portionFraction < BigDecimal.ONE
                var consumed by rememberSaveable(food.name, portionFraction?.toPlainString()) { mutableStateOf(canSwitch) }
                val basis = if (consumed) "按食用比例折算" else "原份量计量"
                val facts = measures.map { (label,value) ->
                    val unit = label.substringAfter("（","").substringBefore("）")
                    val actual = if (consumed && portionFraction != null) value.toBigDecimalOrNull()?.multiply(portionFraction)?.stripTrailingZeros()?.toPlainString() else null
                    label.substringBefore("（") to listOf(actual ?: value,unit).filter(String::isNotBlank).joinToString(" ")
                }
                val energyLabel = requireNotNull(nutrientFields["energy_kcal"]).substringBefore("（")
                val energy = facts.firstOrNull { it.first == energyLabel }?.second
                val controls: @Composable () -> Unit = {
                    if (canSwitch) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ShadowFilterChip(!consumed, { consumed = false }, { Text("原份量") })
                        ShadowFilterChip(consumed, { consumed = true }, { Text("实际食用") })
                    }
                }
                val basisLabel = if (food.estimated) "$basis · 估算" else basis
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    if (energy != null && maxWidth >= 260.dp && LocalDensity.current.fontScale <= 1.35f) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Box(Modifier.weight(1f)) {
                                    if (canSwitch) controls() else DataCaption(basisLabel)
                                }
                                Text(energy, color = Mark.Meal.ink, style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"))
                            }
                            if (canSwitch) DataCaption(basisLabel)
                        }
                    } else Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        controls()
                        DataCaption(basisLabel)
                        if (energy != null) Text(energy, color = Mark.Meal.ink, style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"))
                    }
                }
                val otherFacts = facts.filter { it.first != energyLabel }
                if (otherFacts.isNotEmpty()) NutrientFacts(otherFacts)
            }
            food.evidence?.let { Text("依据 · $it",style = MaterialTheme.typography.bodySmall) }
            actions?.invoke()
        }
    }
}
