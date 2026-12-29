package com.shadow.app.life

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowChipRow
import com.shadow.app.ShadowFilterChip
import com.shadow.app.ShadowSwitchRow
import com.shadow.app.ShadowTextField
import com.shadow.life.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.time.LocalDateTime
import java.time.LocalTime

private val platformNames = mapOf(TakeoutPlatform.Meituan to "美团", TakeoutPlatform.Eleme to "饿了么",
    TakeoutPlatform.Taobao to "淘宝闪购")
private val weekdays = listOf("一", "二", "三", "四", "五", "六", "日")
private fun minute(text: String) = runCatching { LocalTime.parse(text.replace('：', ':')).toSecondOfDay() / 60L }.getOrNull()
private fun <T> List<T>.toggle(value: T) = if (value !in this) this + value else if (size > 1) this - value else this

@Composable internal fun TakeoutReminderSettings(app: ShadowApp, owner: ProductSession) = key(owner.accountId, owner.subjectId, owner.generation) {
    val store = app.takeoutReminders
    var expanded by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(store.local(owner)) }
    var loading by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(expanded, refresh) {
        if (expanded) {
            loading = true
            try {
                settings = store.refresh(owner)
                issue = ""
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { issue = "未能读取规则，请检查当前生活账号。" }
            finally { loading = false }
        }
    }
    LaunchedEffect(settings.pending) {
        val id = settings.pending ?: return@LaunchedEffect
        app.database.commands().observeCommandState(owner.accountId, owner.subjectId, id)
            .first { it !in listOf("unknown", "pending", "uploading") }
        refresh++
    }
    ShadowCard(padding = 14.dp) {
        val rule = settings.rule
        val until = if (rule.endMinute > rule.startMinute) " 至 " else " 至次日 "
        val status = if (rule.enabled) rule.startMinute.takeoutTime() + until + rule.endMinute.takeoutTime() else "已关闭"
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Column {
                Text("外卖提醒", style = MaterialTheme.typography.titleMedium)
                DataCaption(if (settings.pending != null) "$status · 待同步" else status)
            }
            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起" else "设置") }
        }
        if (expanded) {
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (settings.message.isNotBlank()) DataCaption(settings.message)
            if (issue.isNotEmpty()) Text(issue, color = MaterialTheme.colorScheme.error)
            if (!loading) key(settings) {
                TakeoutEditor(app, owner, rule, settings.pending == null, { refresh++ }) { next ->
                    loading = true
                    issue = ""
                    app.launchLocalWrite {
                        try { settings = store.save(owner, settings, next) }
                        catch (cancel: CancellationException) { throw cancel }
                        catch (_: Exception) { issue = "保存失败，请刷新规则后重试。" }
                        finally { loading = false }
                    }
                }
            }
        }
    }
}

@Composable private fun TakeoutEditor(
    app: ShadowApp, owner: ProductSession, rule: TakeoutRule, editable: Boolean,
    refresh: () -> Unit, save: (TakeoutRule) -> Unit
) {
    var draft by remember { mutableStateOf(rule) }
    var start by remember { mutableStateOf(rule.startMinute.takeoutTime()) }
    var end by remember { mutableStateOf(rule.endMinute.takeoutTime()) }
    val startMinute = minute(start)?.takeIf { it in 1020L..1439L }
    val endMinute = minute(end)?.takeIf { it in 0L..360L || (startMinute != null && it > startMinute) }
    val night = remember { takeoutNight(LocalDateTime.now()) }
    var day by remember { mutableStateOf(night) }
    val date = day.toString()
    val permissions = remember(owner, rule) {
        takeoutApps.keys.associateWith { CaptureAppPermissions.screen(app, owner, it) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ShadowSwitchRow("晚间点餐时提醒", draft.enabled, { draft = draft.copy(enabled = it) }, enabled = editable)
        DataCaption("选规格停留 8 秒、购物车有餐品或确认订单时提醒。三个平台共用一次决定，15 分钟没有新动作才开始下一轮，每晚最多两次。")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ShadowTextField(start, { start = it }, Modifier.weight(1f), label = { Text("开始") },
                singleLine = true, enabled = editable, isError = startMinute == null)
            ShadowTextField(end, { end = it }, Modifier.weight(1f), label = { Text("结束") },
                singleLine = true, enabled = editable, isError = endMinute == null)
        }
        DataCaption("按手机当地时间，开始可设 17:00–23:59。结束可选当晚更晚的时间，或次日 00:00–06:00。")
        ShadowChipRow {
            for ((platform, name) in platformNames) ShadowFilterChip(platform in draft.platforms,
                { draft = draft.copy(platforms = draft.platforms.toggle(platform)) }, label = { Text(name) }, enabled = editable)
        }
        Text("每周提醒日", style = MaterialTheme.typography.labelLarge)
        ShadowChipRow {
            weekdays.forEachIndexed { index, name ->
                val value = index + 1L
                ShadowFilterChip(value in draft.weekdays, { draft = draft.copy(weekdays = draft.weekdays.toggle(value)) },
                    label = { Text(name) }, enabled = editable, compact = true)
            }
        }
        ShadowSwitchRow("跟随中国大陆节假日和补班", draft.chinaHolidays,
            { draft = draft.copy(chinaHolidays = it) }, enabled = editable)
        if (draft.chinaHolidays) DataCaption("已内置 2026、2027 年日历，其他年份按每周提醒日执行。跨午夜沿用前一晚。")
        Text("单日调整 · 优先于日历", style = MaterialTheme.typography.labelLarge)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { day = day.minusDays(1) }) { Text("前一天") }
            TextButton(onClick = { day = night }) { Text(date + if (draft.isWorkNight(day)) " · 提醒日" else " · 休息日") }
            TextButton(onClick = { day = day.plusDays(1) }) { Text("后一天") }
        }
        ShadowChipRow {
            val choice = when (date) { in draft.workDates -> 1; in draft.restDates -> 2; else -> 0 }
            listOf("按日历", "上班", "休息").forEachIndexed { index, name ->
                ShadowFilterChip(choice == index, {
                    draft = draft.copy(
                        workDates = if (index == 1) (draft.workDates - date) + date else draft.workDates - date,
                        restDates = if (index == 2) (draft.restDates - date) + date else draft.restDates - date)
                }, label = { Text(name) }, enabled = editable && (index == 0 ||
                    (if (index == 1) draft.workDates else draft.restDates).size < 90))
            }
        }
        val next = if (startMinute != null && endMinute != null)
            draft.copy(startMinute = startMinute, endMinute = endMinute) else null
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { next?.let(save) }, enabled = editable && next != null && next != rule) { Text("保存提醒") }
            TextButton(onClick = refresh) { Text("重新读取") }
        }
        DataCaption("在饿了么和淘宝的部分页面会短暂开启触摸探索，保持单击和滑动。已有读屏服务时保留原设置。")
        if (rule.enabled) {
            var remaining by remember { mutableLongStateOf(app.takeoutReminders.previewRemaining(owner)) }
            LaunchedEffect(remaining) {
                if (remaining > 0) {
                    kotlinx.coroutines.delay(remaining)
                    remaining = app.takeoutReminders.previewRemaining(owner)
                }
            }
            TextButton(onClick = {
                app.takeoutReminders.preview(owner, remaining <= 0)
                remaining = app.takeoutReminders.previewRemaining(owner)
            }) { Text(if (remaining > 0) "结束试提醒" else "试提醒 5 分钟") }
            DataCaption("试用期间打开已授权的平台，每个平台各阶段只提示一次，不改提醒时间、不占用正式次数。")
        }
        HorizontalDivider()
        Text("本机识别情况", style = MaterialTheme.typography.titleSmall)
        if (LifeScreenCaptureService.active == null) Text("屏幕采集服务未连接，请检查系统无障碍设置。")
        DataCaption("仅使用已经授权的屏幕文字。请在订单的「应用采集规则」中分别开启，只开摇一摇无效。保存提醒不会更改权限。")
        for ((platform, name) in platformNames) {
            val apps = takeoutApps.filterValues { it == platform }.keys
            val allowed = apps.filter { permissions[it] == true }
            val state = when {
                platform !in rule.platforms -> "平台未启用"
                allowed.isEmpty() -> "未授权屏幕文字"
                else -> allowed.map { lifeApplicationName(it) }.joinToString("、") + " 已授权"
            }
            Text("$name · $state", style = MaterialTheme.typography.labelLarge)
            DataCaption(remember(platform, rule) { app.takeoutReminders.diagnostics(owner, platform) })
        }
    }
}
