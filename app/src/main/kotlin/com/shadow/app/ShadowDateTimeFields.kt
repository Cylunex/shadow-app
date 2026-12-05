package com.shadow.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.semantics.Role

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

private val dateLabel = DateTimeFormatter.ofPattern("uuuu年M月d日")
private val timeLabel = DateTimeFormatter.ofPattern("HH:mm")

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ShadowDatePicker(initial: LocalDate, dismiss: () -> Unit, today: (() -> LocalDate)? = null, onDate: (LocalDate) -> Unit) {
    val state = rememberDatePickerState(
        initialSelectedDateMillis = initial.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        yearRange = minOf(1900, initial.year)..maxOf(2100, initial.year),
    )
    DatePickerDialog(onDismissRequest = dismiss, confirmButton = {
        TextButton(onClick = {
            state.selectedDateMillis?.let {
                onDate(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate())
            }
            dismiss()
        }, enabled = state.selectedDateMillis != null) { Text("确定") }
    }, dismissButton = { TextButton(onClick = dismiss) { Text("取消") } }) {
        if (today != null) TextButton(onClick = { onDate(today()); dismiss() }, modifier = Modifier.padding(start = 12.dp)) {
            Text("今天")
        }
        DatePicker(state, title = null, headline = null, showModeToggle = false)
    }
}

@Composable private fun PickerField(label: String, display: String, hint: String, enabled: Boolean,
    clear: (() -> Unit)? = null, icon: @Composable () -> Unit, open: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val labelColor = colors.onSurfaceVariant
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small, color = colors.surfaceContainer,
        border = BorderStroke(.7.dp, colors.outlineVariant)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 56.dp)
                .clickable(enabled = enabled, role = Role.Button, onClick = open)
                .padding(start = 16.dp, end = if (clear == null) 16.dp else 4.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(label, color = labelColor, style = MaterialTheme.typography.labelMedium)
                    Text(display.ifBlank { hint }, style = MaterialTheme.typography.bodyLarge,
                        color = if (enabled && display.isNotBlank()) colors.onSurface else labelColor)
                }
                icon()
            }
            if (clear != null) IconButton(onClick = clear, enabled = enabled) {
                Icon(Icons.Outlined.Close, "清除$label", modifier = Modifier.size(18.dp), tint = labelColor)
            }
        }
    }
}

@Composable internal fun ShadowDateField(value: String, label: String, enabled: Boolean = true,
    clearable: Boolean = true, initialDate: LocalDate = LocalDate.now(), change: (String) -> Unit,
) {
    val date = runCatching { LocalDate.parse(value) }.getOrNull()
    var open by rememberSaveable { mutableStateOf(false) }
    val clear: (() -> Unit)? = if (clearable && value.isNotBlank()) ({ change("") }) else null
    PickerField(label, date?.format(dateLabel) ?: value, "选择日期", enabled, clear,
        icon = { Icon(Icons.Outlined.DateRange, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }) { open = true }
    if (open) ShadowDatePicker(date ?: initialDate, { open = false }, today = { LocalDate.now() }) { change(it.toString()) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ShadowTimeField(value: String, label: String, enabled: Boolean = true,
    clearable: Boolean = true, change: (String) -> Unit,
) {
    val time = runCatching { LocalTime.parse(value) }.getOrNull()
    var open by rememberSaveable { mutableStateOf(false) }
    val clear: (() -> Unit)? = if (clearable && value.isNotBlank()) ({ change("") }) else null
    PickerField(label, time?.format(timeLabel) ?: value, "选择时间", enabled, clear,
        icon = { MarkIcon(Mark.Clock, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }) { open = true }
    if (open) {
        val initial = time ?: LocalTime.now()
        val state = rememberTimePickerState(initialHour = initial.hour, initialMinute = initial.minute, is24Hour = true)
        var dial by rememberSaveable { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { open = false }, title = { Text(label) }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                if (dial) TimePicker(state) else TimeInput(state)
                Row {
                    TextButton(onClick = { dial = !dial }) { Text(if (dial) "键盘输入" else "使用表盘") }
                    TextButton(onClick = { change(LocalTime.now().format(timeLabel)); open = false }) { Text("现在") }
                }
            }
        },
            confirmButton = {
                TextButton(onClick = { change(LocalTime.of(state.hour, state.minute).format(timeLabel)); open = false }) {
                    Text("确定")
                }
            }, dismissButton = { TextButton(onClick = { open = false }) { Text("取消") } })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ShadowLocalDateTimeField(value: String, label: String, enabled: Boolean = true,
    zone: ZoneId = ZoneId.systemDefault(), fallbackDate: LocalDate = LocalDate.now(zone),
    chooseOffset: Boolean = false, dateFieldLabel: String = "${label}日期", change: (String) -> Unit,
) {
    val savedOffset = runCatching { OffsetDateTime.parse(value) }.getOrNull()
    val stamp = runCatching { LocalDateTime.parse(value.replace(' ', 'T')) }.getOrNull()
        ?: savedOffset?.atZoneSameInstant(zone)?.toLocalDateTime()
    fun update(next: LocalDateTime) {
        if (next != stamp) change(next.toString())
    }
    val date = stamp?.toLocalDate()
    val time = stamp?.toLocalTime()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ShadowDateField(date?.toString() ?: value, dateFieldLabel, enabled, initialDate = fallbackDate) { picked ->
            if (picked.isEmpty()) change("")
            else update(LocalDate.parse(picked).atTime(time ?: LocalTime.now(zone).withSecond(0).withNano(0)))
        }
        ShadowTimeField(time?.toString().orEmpty(), "${label}时刻", enabled, clearable = false) { picked ->
            update((date ?: fallbackDate).atTime(LocalTime.parse(picked)))
        }
        val offsets = if (chooseOffset && stamp != null) zone.rules.getValidOffsets(stamp) else emptyList()
        if (offsets.size > 1 && stamp != null) {
            Text("该时刻因夏令时重复，请选择时区偏移", style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (offset in offsets) ShadowFilterChip(savedOffset?.offset == offset,
                    { change(stamp.atOffset(offset).toString()) }, label = { Text("UTC$offset") }, enabled = enabled)
            }
        }
    }
}
