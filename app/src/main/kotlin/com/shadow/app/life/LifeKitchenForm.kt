package com.shadow.app.life

import androidx.compose.ui.text.input.ImeAction
import com.shadow.app.ShadowCheckRow
import com.shadow.app.ShadowDateField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType

import com.shadow.app.ShadowTextField
import com.shadow.app.ShadowFilterChip

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.LocalDate

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun KitchenForm(model: LifeKitchenModel, draft: KitchenDraft) {
    val change = { key: String, value: String -> model.change(draft.field(key,value)) }
    @Composable fun field(key: String, label: String, next: Boolean = false) {
        ShadowTextField(value = draft.value(key),onValueChange = { change(key,it) },modifier = Modifier.fillMaxWidth(),
            label = { Text(label) }, singleLine = key != "instructions" && key != "note",
            maxLines = if (key == "instructions") 7 else if (key == "note") 3 else 1,
            keyboardOptions = KeyboardOptions(keyboardType = when (key) {
                "portions", "qty", "servings", "ingredientQty" -> KeyboardType.Decimal
                "url" -> KeyboardType.Uri
                else -> KeyboardType.Text
            }), imeAction = if (next) ImeAction.Next else ImeAction.Unspecified)
    }
    val adding = draft.action == KitchenAction.Build || draft.action == KitchenAction.Recipe
    var choices by remember { mutableStateOf(false) }
    LazyColumn(Modifier.imePadding(), contentPadding = PaddingValues(16.dp),verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Text(draft.action.label,style = MaterialTheme.typography.headlineSmall) }
        when (draft.action) {
            KitchenAction.Plan -> {
                item { field("title","餐单名称") }
                itemsIndexed(draft.entries) { index,entry -> Row {
                    Text("${entry.date} · ${mealLabels[entry.meal]} · ${entry.title} · ${entry.servings} 份",Modifier.weight(1f))
                    TextButton(onClick = { model.change(draft.copy(entries = draft.entries.filterIndexed { i,_ -> i != index })) }) { Text("移除") }
                } }
                item { Text("安排餐次",style = MaterialTheme.typography.titleMedium)
                    JournalDateSelector(LocalDate.parse(draft.value("entryDate")),{ change("entryDate",it.toString()) },false) }
                item { FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) { for ((type,label) in mealLabels)
                    ShadowFilterChip(selected = draft.value("meal") == type,onClick = { change("meal",type) },label = { Text(label) }) } }
                val options = model.rows[KitchenKind.Recipe].orEmpty().filter { it.kText("state") == "active" }
                if (options.isNotEmpty()) item {
                    Box {
                        OutlinedButton(onClick = { choices = true }) { Text(if (draft.value("recipe").isNotEmpty()) "更换食谱" else "从食谱选择") }
                        DropdownMenu(expanded = choices,onDismissRequest = { choices = false }) {
                            for (recipe in options) DropdownMenuItem(text = { Text(recipe.getString("title") + " · v" + recipe.getInt("revision")) },onClick = {
                                choices = false
                                model.change(draft.field("recipe",recipe.getString("id")).field("recipeRevision",recipe.getInt("revision").toString())
                                    .field("entryTitle",recipe.getString("title")))
                            })
                        }
                    }
                }
                if (draft.value("recipe").isNotBlank()) item { TextButton(onClick = { model.change(draft.field("recipe","").field("recipeRevision","")) }) { Text("解除食谱关联") } }
                item { field("entryTitle","计划菜品",next=true) }
                item { field("portions","计划份数") }
                item { OutlinedButton(onClick = model::addEntry) { Text("加入餐单") } }
            }
            KitchenAction.Build -> {
                item { field("title","清单名称") }
                item { ShadowCheckRow("只采购库存缺项", draft.value("shortfall").isNotEmpty(), { change("shortfall", if (it) model.day.toString() else "") }) }
                if (draft.value("shortfall").isNotEmpty()) item { JournalDateSelector(LocalDate.parse(draft.value("shortfall")),{ change("shortfall",it.toString()) },false) }
                item { Text("额外购物项",style = MaterialTheme.typography.titleMedium) }
            }
            KitchenAction.Stock -> {
                if (draft.itemId != null) item { Text("按实际带回的数量新建批次，清单数量保持不变。") }
                item { field("title","食材名称",next=true) }; item { field("qty",if (draft.itemId != null) "实际入库数量" else "库存数量",next=true) }; item { field("unit","单位") }
                item { ShadowDateField(draft.value("expires"), "到期日（可选）") { change("expires", it) } }; item { field("note","批次备注（选填）") }
            }
            KitchenAction.Recipe -> {
                item { field("title","食谱名称",next=true) }; item { field("servings","基准份数") }
                if (draft.baseId == null) item { RecipeImportBox(draft,model::change) }
                else {
                    item { ImportChoice("食谱状态",draft.value("state"),mapOf("active" to "使用中","archived" to "归档")) { change("state",it) } }
                    item { field("reason","修订说明（选填）") }
                }
            }
            KitchenAction.Item -> item { Text("购物项 · ${shoppingStates[draft.value("state")]}") }
        }
        if (adding) {
            itemsIndexed(draft.ingredients) { index,ingredient ->
                if (draft.action == KitchenAction.Recipe) RecipeIngredientEditor(draft,index,ingredient,model::change)
                else Row {
                    Text(listOf(ingredient.name,ingredient.quantity,ingredient.unit).filter(String::isNotBlank).joinToString(" "),Modifier.weight(1f))
                    TextButton(onClick = { model.change(draft.copy(ingredients = draft.ingredients.filterIndexed { i,_ -> i != index })) }) { Text("移除") }
                }
            }
            item { field("ingredient",if (draft.action == KitchenAction.Build) "购买品名" else "食材名称",next=true) }
            item { field("ingredientQty","数量（选填）",next=true) }; item { field("ingredientUnit","单位（随数量填写）") }
            item { OutlinedButton(onClick = model::addIngredient) { Text(if (draft.action == KitchenAction.Build) "加入购物项" else "加入食材") } }
        }
        if (draft.action == KitchenAction.Recipe) { item { field("instructions","做法（选填）") }; item { field("url","来源链接（选填）") } }
        model.error?.let { item { Text(it,color = MaterialTheme.colorScheme.error) } }
        item { Button(onClick = model::submit,enabled = !model.busy && draft.action.capability in model.caps) {
            Text(if (draft.action == KitchenAction.Build) "生成清单" else "保存")
        } }
    }
}
