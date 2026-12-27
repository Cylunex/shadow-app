package com.shadow.app

import android.Manifest.permission.READ_CALENDAR
import android.Manifest.permission.WRITE_CALENDAR
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Reminders
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.shadow.bot.AgendaItem
import com.shadow.bot.AgendaPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.time.ZoneId
import java.time.ZoneOffset

private data class TargetCalendar(val id: Long, val label: String, val alerts: Boolean)
private val permissions = arrayOf(READ_CALENDAR, WRITE_CALENDAR)
private fun Context.canWriteAgenda() = permissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
private fun Context.targets(): List<TargetCalendar> = buildList {
    if (!canWriteAgenda()) return@buildList
    contentResolver.query(Calendars.CONTENT_URI, arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME,
        Calendars.ACCOUNT_NAME, Calendars.ALLOWED_REMINDERS, Calendars.MAX_REMINDERS),
        "visible=1 AND calendar_access_level>=?", arrayOf(Calendars.CAL_ACCESS_CONTRIBUTOR.toString()), null)?.use {
        while (it.moveToNext()) add(TargetCalendar(it.getLong(0), it.getString(1) + " · " + it.getString(2),
            it.getInt(4) > 0 && it.getString(3)?.split(",")?.contains(Reminders.METHOD_ALERT.toString()) == true))
    }
}

private data class CalendarCopy(val item: AgendaItem, val target: TargetCalendar, val allDay: Boolean, val alert: Boolean) {
    val zone = if (allDay) "UTC" else AgendaPage.zone.id
    val start = if (allDay) AgendaPage.day(item.nextAt).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() else item.nextAt
    val end = start + if (allDay) 86400000L else 1800000L
    fun key(entry: String): String {
        val value = listOf(entry, item.kind, item.id, item.nextAt, target.id).joinToString("\u0000")
        return MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    }
    fun matches(context: Context, id: Long): Boolean {
        val resolver = context.contentResolver
        val fields = arrayOf(Events.CALENDAR_ID, Events.TITLE, Events.DTSTART, Events.DTEND, Events.EVENT_TIMEZONE,
            Events.ALL_DAY, Events.DELETED, Events.RRULE)
        val ok = resolver.query(ContentUris.withAppendedId(Events.CONTENT_URI, id), fields, null, null, null)?.use {
            it.moveToFirst() && it.getLong(0) == target.id && it.getString(1) == item.title &&
                it.getLong(2) == start && it.getLong(3) == end && it.getString(4) == zone &&
                (it.getInt(5) != 0) == allDay && it.getInt(6) == 0 && it.isNull(7)
        } == true
        if (!ok) return false
        return resolver.query(Reminders.CONTENT_URI, arrayOf(Reminders.MINUTES, Reminders.METHOD),
            "event_id=?", arrayOf(id.toString()), null)?.use {
            if (alert) it.count == 1 && it.moveToFirst() && it.getInt(0) == 10 && it.getInt(1) == Reminders.METHOD_ALERT
            else it.count == 0
        } == true
    }
}

// A submitted occurrence can only be inspected again. No automatic reconstruction.
private val calendarLock = Any()
private fun copyAgenda(context: Context, page: AgendaPage, copies: List<CalendarCopy>, deviceZone: ZoneId): String =
    synchronized(calendarLock) {
        require(context.canWriteAgenda() && ZoneId.systemDefault() == deviceZone)
        val calendars = context.targets()
        val journal = context.getSharedPreferences("bot-calendar-receipts", Context.MODE_PRIVATE)
        val keys = copies.map { it.key(page.entryId) }
        require(copies.isNotEmpty() && keys.distinct().size == copies.size)
        val ops = arrayListOf<ContentProviderOperation>()
        val indices = mutableMapOf<String, Int>()
        copies.forEachIndexed { index, copy ->
            require(copy.item in page.items && copy.target in calendars && (!copy.alert || copy.target.alerts) &&
                copy.item.title.isNotBlank() && copy.end > copy.start)
            if (!journal.contains(keys[index])) {
                require(copy.item.nextAt > System.currentTimeMillis())
                val event = ops.size
                indices[keys[index]] = event
                ops.add(ContentProviderOperation.newInsert(Events.CONTENT_URI)
                    .withValue(Events.CALENDAR_ID, copy.target.id).withValue(Events.TITLE, copy.item.title)
                    .withValue(Events.DTSTART, copy.start).withValue(Events.DTEND, copy.end)
                    .withValue(Events.EVENT_TIMEZONE, copy.zone).withValue(Events.ALL_DAY, if (copy.allDay) 1 else 0)
                    .withValue(Events.HAS_ALARM, if (copy.alert) 1 else 0).build())
                if (copy.alert) ops.add(ContentProviderOperation.newInsert(Reminders.CONTENT_URI)
                    .withValueBackReference(Reminders.EVENT_ID, event).withValue(Reminders.MINUTES, 10)
                    .withValue(Reminders.METHOD, Reminders.METHOD_ALERT).build())
            }
        }
        if (ops.isNotEmpty()) {
            val before = journal.edit()
            indices.keys.forEach { before.putLong(it, -1L) }
            check(before.commit())
            val results = context.contentResolver.applyBatch(CalendarContract.AUTHORITY, ops)
            val after = journal.edit()
            indices.forEach { (key, i) -> results.getOrNull(i)?.uri?.lastPathSegment?.toLongOrNull()?.let { after.putLong(key, it) } }
            check(after.commit())
        }
        copies.mapIndexed { i, copy ->
            val id = journal.getLong(keys[i], -1L)
            val verified = id > 0 && runCatching { copy.matches(context, id) }.getOrDefault(false)
            "第" + (i + 1) + "项 · " + if (verified) "设备已核对（事件 $id）" else "待核对，请查看系统日历"
        }.joinToString("\n")
    }

@Composable internal fun DeviceCalendar(page: AgendaPage, enabled: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by remember(page) { mutableStateOf(false) }
    var selected by remember(page) { mutableStateOf(emptySet<AgendaItem>()) }
    var targets by remember(page) { mutableStateOf(emptyList<TargetCalendar>()) }
    var target by remember(page) { mutableStateOf<TargetCalendar?>(null) }
    var alert by remember(page) { mutableStateOf(false) }
    var allDay by remember(page) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember(page) { mutableStateOf("") }
    val deviceZone = remember(open) { ZoneId.systemDefault() }
    fun reload() {
        scope.launch {
            targets = withContext(Dispatchers.IO) { runCatching { context.targets() }.getOrDefault(emptyList()) }
            target = targets.singleOrNull()
            if (targets.isEmpty()) status = "没有可写日历或权限未授予，可单条交给系统编辑。"
        }
    }
    val permissionsRequest = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { reload() }
    TextButton(enabled = enabled && !busy, onClick = { open = true; if (context.canWriteAgenda()) reload() }) { Text("复制到本机日历") }
    if (!open) return
    AlertDialog(onDismissRequest = { if (!busy) open = false }, title = { Text("仅复制所选单次安排") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("原提醒不变。目标账户可能同步到其他设备。设备时区 " + deviceZone.id)
                page.items.forEach { item ->
                    Row {
                        Checkbox(item in selected, enabled = !busy, onCheckedChange = {
                            selected = if (it) selected + item else selected - item
                        })
                        Text(item.time + " " + item.title)
                    }
                }
                if (targets.isEmpty()) TextButton(onClick = { permissionsRequest.launch(permissions) }) { Text("授权并选择可写日历") }
                targets.forEach { calendar ->
                    TextButton(enabled = !busy, onClick = { target = calendar; alert = false }) {
                        Text((if (calendar == target) "✓ " else "") + calendar.label)
                    }
                }
                Row {
                    Checkbox(allDay, enabled = !busy, onCheckedChange = { allDay = it; alert = false })
                    Text(if (allDay) "全天 " + page.date + " 至 " + page.date.plusDays(1) + "（不含）" else "北京时间开始，持续 30 分钟")
                }
                Row {
                    Checkbox(alert, enabled = !busy && !allDay && target?.alerts == true, onCheckedChange = { alert = it })
                    Text("提前 10 分钟提醒，实际通知取决于日历应用权限")
                }
                val single = selected.singleOrNull()
                if (single != null) TextButton(enabled = !busy, onClick = {
                    val copy = CalendarCopy(single, TargetCalendar(0, "", false), allDay, false)
                    status = try {
                        context.startActivity(Intent(Intent.ACTION_INSERT, Events.CONTENT_URI)
                            .putExtra(Events.TITLE, single.title).putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, copy.start)
                            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, copy.end).putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, allDay))
                        "已交给系统编辑，未核对是否保存。"
                    } catch (_: Exception) { "系统日历编辑器不可用。" }
                }) { Text("仅打开系统编辑器，自选日历与提醒") }
                if (status.isNotBlank()) Text(status)
            }
        }, dismissButton = { TextButton(enabled = !busy, onClick = { open = false }) { Text("关闭") } },
        confirmButton = {
            TextButton(enabled = enabled && !busy && target != null && selected.isNotEmpty(), onClick = {
                val calendar = target ?: return@TextButton
                val batch = page.items.filter { it in selected }.map { CalendarCopy(it, calendar, allDay, alert) }
                busy = true
                scope.launch {
                    try {
                        status = withContext(Dispatchers.IO) {
                            runCatching { copyAgenda(context.applicationContext, page, batch, deviceZone) }
                                .getOrElse { "未能完整核对，请检查权限、时区和目标日历。已提交的条目不会自动重建。" }
                        }
                    } finally { busy = false }
                }
            }) { Text(if (busy) "正在核对…" else "写入或回读 " + selected.size + " 项") }
        })
}
