package com.shadow.app.life

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.time.LocalDate

internal const val kitchenStockPageSize = 15

internal data class KitchenStockMatch(val recipe: KitchenTarget, val title: String, val servings: String,
    val short: Int, val unknown: Int, val gaps: List<String>)
internal data class KitchenStockPage(val matches: List<KitchenStockMatch>, val nextOffset: Int?)

internal fun kitchenStockPage(json: JSONObject, lot: KitchenTarget, revision: Int, offset: Int): KitchenStockPage {
    val actual = json.getJSONObject("lot")
    check(lot.kind == KitchenKind.Lot && actual.getString("id") == lot.id && actual.getInt("revision") == revision) {
        "库存批次已变化，请重新打开。"
    }
    val matches = json.kRows("items").map { row ->
        val gaps = row.kRows("ingredients").mapNotNull { ingredient ->
            val name = ingredient.getString("name")
            val missing = ingredient.kText("missing")?.toBigDecimalOrNull()
            when {
                missing == null -> "$name · 库存缺口未知"
                missing.signum() > 0 -> "$name · 缺 " + listOfNotNull(missing.stripTrailingZeros().toPlainString(),ingredient.kText("unit")).joinToString(" ")
                else -> null
            }
        }
        val short = row.getInt("short_count")
        val unknown = row.getInt("unknown_count")
        check(short >= 0 && unknown >= 0 && short + unknown == gaps.size)
        KitchenStockMatch(row.kTarget(KitchenKind.Recipe),row.getString("title"),row.getString("servings").kitchenQuantity(),short,unknown,gaps)
    }
    check(matches.size <= kitchenStockPageSize && matches.distinctBy { it.recipe }.size == matches.size)
    val next = if (json.isNull("next_offset")) null else json.getInt("next_offset").also {
        check(matches.size == kitchenStockPageSize && it.toLong() == offset.toLong() + kitchenStockPageSize)
    }
    return KitchenStockPage(matches,next)
}

@Composable internal fun KitchenStockRecipes(model: LifeKitchenModel, lot: KitchenTarget, revision: Int, open: (KitchenTarget) -> Unit) {
    var expanded by rememberSaveable(lot.id) { mutableStateOf(false) }
    var day by rememberSaveable(lot.id) { mutableStateOf(model.day.toString()) }
    var offset by rememberSaveable(lot.id) { mutableIntStateOf(0) }
    var retry by remember { mutableIntStateOf(0) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起匹配食谱" else "用这批食材找食谱") }
        if (expanded) {
            JournalDateSelector(LocalDate.parse(day),{ day = it.toString(); offset = 0 },false)
            key(lot,revision,day,offset,retry) {
                var page by remember { mutableStateOf<KitchenStockPage?>(null) }
                var error by remember { mutableStateOf<String?>(null) }
                LaunchedEffect(Unit) {
                    try { page = model.stockRecipes(lot,revision,LocalDate.parse(day),offset) }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (e: Exception) { error = e.message?.takeIf { it.any { c -> c.code > 127 } } ?: "匹配食谱暂时不可用。" }
                }
                val result = page
                when {
                    error != null -> { Text(error.orEmpty()); TextButton(onClick = { retry++ }) { Text("重新匹配") } }
                    result == null -> LinearProgressIndicator()
                    else -> {
                        if (result.matches.isEmpty()) Text("这天没有可匹配的食谱。")
                        for (match in result.matches) {
                            Column {
                                TextButton(onClick = { open(match.recipe) }) { Text(match.title) }
                                Text(buildList {
                                    add("按 ${match.servings} 份")
                                    if (match.short == 0 && match.unknown == 0) add("食材齐备")
                                    if (match.short > 0) add("${match.short} 项短缺")
                                    if (match.unknown > 0) add("${match.unknown} 项待核对")
                                }.joinToString(" · "),style = MaterialTheme.typography.bodySmall)
                                for (gap in match.gaps) Text(gap,style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        if (offset > 0 || result.nextOffset != null) Row {
                            TextButton(onClick = { offset = (offset-kitchenStockPageSize).coerceAtLeast(0) },enabled = offset > 0) { Text("上一组食谱") }
                            TextButton(onClick = { result.nextOffset?.let { offset = it } },enabled = result.nextOffset != null) { Text("下一组食谱") }
                        }
                    }
                }
            }
        }
    }
}
