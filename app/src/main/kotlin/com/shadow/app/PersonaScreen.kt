package com.shadow.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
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
    if (draft == null) { Text("正在读取人设…", Modifier.padding(24.dp)); return }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), vm::importPersona)
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json"), vm::exportPersona)
    PersonaForm(draft, state.bot.busy, vm::editPersona, vm::savePersona,
        onImport = { vm.preparePersonaImport(); importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
        onExport = { card -> vm.preparePersonaExport(card); exporter.launch("shadow-persona.json") },
        onReload = { vm.navigate(Destination.Persona) })
}

@Composable internal fun PersonaForm(draft: PersonaSettings, busy: Boolean, onChange: (PersonaSettings) -> Unit,
    onSave: (PersonaSettings) -> Unit, onImport: () -> Unit, onExport: (PersonaCard) -> Unit, onReload: () -> Unit) {
    val card = draft.cards.first { it.id == draft.active }
    val validation = PersonaFiles.validation(draft)
    fun update(change: (PersonaCard) -> PersonaCard) = onChange(draft.copy(cards = draft.cards.map { if (it.id == card.id) change(it) else it }))
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { Text("人设可以切换，当前会话与已有关系继续保留。修改在保存后生效。", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        item { FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onImport, enabled = !busy && draft.cards.size < 20) { Text("导入人设") }
            OutlinedButton(onClick = { onExport(card) }, enabled = !busy && validation == null) { Text("导出当前卡") }
        } }
        items(draft.cards, key = { it.id }) { choice ->
            val selected = draft.active == choice.id
            Surface(shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(if (selected) 1.5.dp else .5.dp,
                    if (selected) Mark.Assistant.ink else MaterialTheme.colorScheme.outlineVariant)) {
                Row(Modifier.fillMaxWidth().selectable(selected, enabled = !busy, role = Role.RadioButton,
                    onClick = { onChange(draft.copy(active = choice.id)) }).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(choice.name, style = MaterialTheme.typography.titleMedium)
                        if (choice.displayName.isNotBlank() && choice.displayName != choice.name)
                            Text(choice.displayName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (selected) Box(Modifier.size(24.dp).background(Mark.Assistant.ink, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.Check, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onTertiary)
                    }
                }
            }
        }
        item { FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            AssistantAction("新增", { onChange(PersonaFiles.add(draft, PersonaCard("new", "自定义", card.displayName, "", false))) }, enabled = !busy && draft.cards.size < 20)
            AssistantAction("复制当前卡", { onChange(PersonaFiles.add(draft, card)) }, enabled = !busy && draft.cards.size < 20)
            AssistantAction("移除", { onChange(PersonaFiles.remove(draft, card.id)) }, enabled = !busy && card.id != "default", destructive = true)
        } }
        item { ShadowTextField(card.name, { value -> update { it.copy(name = value.take(60)) } }, enabled = !busy, label = { Text("人设卡名称") }, modifier = Modifier.fillMaxWidth()) }
        item { ShadowTextField(card.displayName, { value -> update { it.copy(displayName = value.take(100)) } }, enabled = !busy, label = { Text("显示名字") }, modifier = Modifier.fillMaxWidth()) }
        item { ShadowTextField(card.instructions, { value -> update { it.copy(instructions = value.take(12000)) } }, enabled = !busy, label = { Text("性格、表达与轻量角色设定") }, supportingText = { Text("${card.instructions.length} / 12000") }, minLines = 6, modifier = Modifier.fillMaxWidth()) }
        item { PersonaSwitch("沿用原身份设定", card.inheritIdentity, !busy) { value -> update { it.copy(inheritIdentity = value) } } }
        item { PersonaSwitch("允许主动聊天", draft.contactEnabled, !busy) { onChange(draft.copy(contactEnabled = it)) } }
        if (validation != null) item { Text(validation, color = MaterialTheme.colorScheme.error) }
        item { Button(onClick = { onSave(draft) }, enabled = !busy && validation == null, modifier = Modifier.fillMaxWidth()) { Text("保存人设") } }
        item { TextButton(onClick = onReload, enabled = !busy) { Text("放弃修改并重新读取") } }
    }
}

@Composable private fun PersonaSwitch(label: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, enabled, role = Role.Switch, onValueChange = change)
        .heightIn(min = 52.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}
