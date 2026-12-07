package com.shadow.app

import androidx.compose.ui.text.input.ImeAction
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.bot.*

@Composable internal fun PersonaEditor(state: ScreenState, vm: BotViewModel) {
    val draft = state.personaDraft ?: state.persona
    if (draft == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (state.notice == null && state.bot.error == null) BusyMark(Mark.Assistant, 28.dp)
            else TextButton(onClick = { vm.navigate(Destination.Persona) }) { Text("重新读取人设") }
        }
        return
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), vm::importPersona)
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json"), vm::exportPersona)
    PersonaForm(draft, state.bot.busy, vm::editPersona, vm::savePersona,
        onImport = { vm.preparePersonaImport(); importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
        onExport = { card -> vm.preparePersonaExport(card); exporter.launch("shadow-persona.json") },
        onReload = { vm.navigate(Destination.Persona) })
}

@Composable internal fun PersonaForm(draft: PersonaSettings, busy: Boolean, onChange: (PersonaSettings) -> Unit,
    onSave: (PersonaSettings) -> Unit, onImport: () -> Unit, onExport: (PersonaCard) -> Unit, onReload: () -> Unit) {
    val card = draft.cards.firstOrNull { it.id == draft.active }
    val validation = PersonaFiles.validation(draft)
    fun update(change: (PersonaCard) -> PersonaCard) =
        onChange(draft.copy(cards = draft.cards.map { if (it.id == card?.id) change(it) else it }))
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { Text("人设可以切换，当前会话与已有关系继续保留。修改在保存后生效。", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("人设卡", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                var manage by remember { mutableStateOf(false) }
                val canAdd = !busy && draft.cards.size < 20
                Box {
                    IconButton(onClick = { manage = true }, enabled = !busy) {
                        Icon(Icons.Outlined.MoreVert, "管理人设卡")
                    }
                    DropdownMenu(manage, onDismissRequest = { manage = false }) {
                        DropdownMenuItem(text = { Text("新增") }, enabled = canAdd, onClick = {
                            manage = false
                            onChange(PersonaFiles.add(draft, PersonaCard("new", "自定义", card?.displayName.orEmpty(), "", false)))
                        })
                        DropdownMenuItem(text = { Text("导入人设") }, enabled = canAdd, onClick = {
                            manage = false
                            onImport()
                        })
                        if (card != null) {
                            DropdownMenuItem(text = { Text("复制当前卡") }, enabled = canAdd, onClick = {
                                manage = false
                                onChange(PersonaFiles.add(draft, card))
                            })
                            DropdownMenuItem(text = { Text("导出当前卡") }, enabled = validation == null, onClick = {
                                manage = false
                                onExport(card)
                            })
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text("移除") }, enabled = card.id != "default", onClick = {
                                manage = false
                                onChange(PersonaFiles.remove(draft, card.id))
                            }, colors = MenuDefaults.itemColors(textColor = MaterialTheme.colorScheme.error))
                        }
                    }
                }
            }
        }
        items(draft.cards, key = { it.id }) { choice ->
            val selected = draft.active == choice.id
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, border = shadowCardBorder(),
                color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface) {
                Row(Modifier.fillMaxWidth().selectable(selected, enabled = !busy, role = Role.RadioButton,
                    onClick = { onChange(draft.copy(active = choice.id)) }).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(choice.name, style = MaterialTheme.typography.titleMedium)
                        if (choice.displayName.isNotBlank() && choice.displayName != choice.name)
                            Text(choice.displayName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (selected) Box(Modifier.size(24.dp).background(MaterialTheme.colorScheme.primary, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.Check, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onPrimary)
                    }
                }
            }
        }
        if (card != null) item {
            ShadowCard(padding = 16.dp) {
                Text("人设设定", style = MaterialTheme.typography.titleMedium)
                ShadowTextField(card.name, { value -> update { it.copy(name = value.take(60)) } }, enabled = !busy,
                    label = { Text("人设卡名称") }, singleLine = true, imeAction = ImeAction.Next, modifier = Modifier.fillMaxWidth())
                ShadowTextField(card.displayName, { value -> update { it.copy(displayName = value.take(100)) } }, enabled = !busy,
                    label = { Text("显示名字") }, singleLine = true, imeAction = ImeAction.Next, modifier = Modifier.fillMaxWidth())
                ShadowTextField(card.instructions, { value -> update { it.copy(instructions = value.take(12000)) } }, enabled = !busy,
                    label = { Text("性格、表达与轻量角色设定") }, supportingText = { Text("${card.instructions.length} / 12000") },
                    minLines = 4, maxLines = 8, modifier = Modifier.fillMaxWidth())
                ShadowSwitchRow("沿用原身份设定", card.inheritIdentity, { value -> update { it.copy(inheritIdentity = value) } }, enabled = !busy)
                ShadowSwitchRow("允许主动聊天", draft.contactEnabled, { onChange(draft.copy(contactEnabled = it)) }, enabled = !busy)
            }
        }
        if (validation != null) item { Text(validation, color = MaterialTheme.colorScheme.error) }
        item { Button(onClick = { onSave(draft) }, enabled = !busy && validation == null, modifier = Modifier.fillMaxWidth()) { Text("保存人设") } }
        item { InlineConfirmation("放弃修改并重新读取", "确认放弃修改", enabled = !busy, run = onReload) }
    }
}
