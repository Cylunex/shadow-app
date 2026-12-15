package com.shadow.app.life

import com.shadow.app.ShadowDatePicker
import com.shadow.app.ShadowFilterChip

import com.shadow.app.ShadowEmptyState

import com.shadow.app.ShadowCard
import com.shadow.app.ShadowRow
import com.shadow.app.ShadowRowDivider
import com.shadow.app.Mark
import com.shadow.app.MarkTile
import com.shadow.app.MarkIcon
import com.shadow.app.shadowCardBorder

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.shadow.app.WeightTrendChart
import com.shadow.bot.ResourcePoint
import com.shadow.bot.ResourceRef
import java.time.Instant
import java.time.ZoneId
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val mealLabels = linkedMapOf(
    "breakfast" to "早餐", "lunch" to "午餐", "dinner" to "晚餐", "snack" to "加餐", "other" to "其他"
)

private val calendarDate = DateTimeFormatter.ofPattern("yyyy年M月d日 E", Locale.SIMPLIFIED_CHINESE)
private fun Double.weightText(settings: HomeHealthSettings?) = toString().healthNumberText("weight", settings, "kg")

@Composable internal fun JournalDateSelector(date: LocalDate, onDate: (LocalDate) -> Unit, step: Boolean = true,
    monthOnly: Boolean = false, compact: Boolean = false, showToday: Boolean = true) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val onSelect by rememberUpdatedState<(LocalDate) -> Unit>({ next ->
        if (next != date) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        onDate(next)
    })
    if (choosing) ShadowDatePicker(date, { choosing = false }, today = if (step) ({ LocalDate.now() }) else null, onDate = onSelect)
    if (step) {
        val format = if (date.year == LocalDate.now().year) DateTimeFormatter.ofPattern("M月d日 E", Locale.CHINA) else calendarDate
        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, border = shadowCardBorder()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { onSelect(date.minusDays(1)) }) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "前一天") }
                TextButton(onClick = { choosing = true }, modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)) {
                    MarkIcon(Mark.Calendar, Modifier.size(18.dp), tint = Mark.Life.ink)
                    Spacer(Modifier.width(7.dp))
                    Text(date.format(format), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
                if (showToday && date != LocalDate.now()) TextButton(onClick = { onSelect(LocalDate.now()) }) { Text("今天") }
                IconButton(onClick = { onSelect(date.plusDays(1)) }) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "后一天") }
            }
        }
    } else if (monthOnly) {
        TextButton(onClick = { choosing = true }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)) {
            MarkIcon(Mark.Calendar, Modifier.size(18.dp), tint = Mark.Money.ink)
            Spacer(Modifier.width(7.dp))
            Text("${date.year}年${date.monthValue}月", textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    } else OutlinedButton(onClick = { choosing = true }) {
        MarkIcon(Mark.Calendar, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(6.dp))
        val format = if (compact) DateTimeFormatter.ofPattern(
            if (date.year == LocalDate.now().year) "M月d日 E" else "yyyy.M.d E", Locale.CHINA) else calendarDate
        Text(date.format(format))
    }
}

@Composable internal fun JournalDaySummary(state: LifeJournalState, onMeals: () -> Unit, onWeight: () -> Unit, onRefresh: () -> Unit,
    showMeals: Boolean = true, settings: HomeHealthSettings? = null) {
    @Composable fun meals(modifier: Modifier) {
        val value = state.meals.size.takeIf { it > 0 && state.mealError == null }?.let { "$it 餐" }
        val status = when {
            state.mealError != null -> "餐食暂未读到"
            state.loading -> "正在读取餐食"
            else -> "当天还没有记录"
        }
        SummaryLink(Mark.Meal, "当日饮食", value, status, onMeals, modifier, onRefresh.takeIf { state.mealError != null })
    }
    @Composable fun weight(modifier: Modifier) {
        val hidden = settings != null && "weight" in settings.hidden
        val weight = state.weights.lastOrNull()?.takeIf { settings != null && !hidden && state.weightError == null }?.kilograms
        val value = weight?.let { "${it.weightText(settings)} kg" }
        val status = when {
            settings == null -> "体重显示设置暂未就绪"
            hidden -> "已隐藏体重"
            state.weightError != null -> "体重暂未读到"
            state.loading -> "正在读取体重"
            state.weightOtherUnits > 0 -> "有其他单位的测量"
            else -> "暂无体重测量"
        }
        SummaryLink(Mark.Scale, "近 ${state.weightDays} 天体重", value, status, onWeight, modifier, onRefresh.takeIf { state.weightError != null },
            settings?.status("weight", weight, "kg"))
    }
    if (!showMeals) weight(Modifier.fillMaxWidth())
    else BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 310.dp || LocalDensity.current.fontScale > 1.4f) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                meals(Modifier.fillMaxWidth())
                weight(Modifier.fillMaxWidth())
            }
        } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            meals(Modifier.weight(1f))
            weight(Modifier.weight(1f))
        }
    }
}

@Composable private fun SummaryLink(mark: Mark, label: String, value: String?, status: String, onOpen: () -> Unit,
    modifier: Modifier, retry: (() -> Unit)?, grade: HealthStatus? = null) {
    ShadowCard(modifier, onClick = onOpen, padding = 14.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MarkTile(mark, 28.dp)
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (value != null) Text(value, style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.Medium, color = grade?.ink ?: if (mark == Mark.Meal) mark.ink else MaterialTheme.colorScheme.onSurface)
        else Text(status, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (grade != null) HealthStatusTag(grade)
        if (retry != null) TextButton(onClick = retry) { Text("重试") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun MealDayOverview(state: LifeJournalState, record: () -> Unit, onQuick: ((LifeQuickAction) -> Unit)?) {
    val foods = remember(state.meals) { state.meals.flatMap(JournalMeal::foods) }
    val energy = remember(foods) { mealEnergy(foods) }
    ShadowCard(padding = 16.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MarkTile(Mark.Meal)
            Text("饮食概览", style = MaterialTheme.typography.titleMedium)
        }
        if (state.mealError == null && !state.loading && state.meals.isNotEmpty()) {
            val metrics = listOfNotNull("已记餐次" to "${state.meals.size} 餐", energy?.let { "已知摄入能量" to it.first })
            ValueFacts(metrics) { if (it == "已知摄入能量") Mark.Meal.ink else null }
            if (energy != null) DataCaption(energy.second)
            else DataCaption("已记录的菜品缺少能量数据。")
            MealMacros(foods)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onQuick?.invoke(LifeQuickAction.Meal) ?: record() }) { Text(LifeQuickAction.Meal.title) }
            if (onQuick != null) {
                TextButton(onClick = record) { Text(JournalForm.Meal.title) }
                FilledTonalButton(onClick = { onQuick(LifeQuickAction.MealTemplates) }) { Text("按模板记录") }
                var expanded by remember { mutableStateOf(false) }
                Box {
                    TextButton(onClick = { expanded = true }) { Text("更多饮食功能") }
                    DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                        for (action in listOf(LifeQuickAction.Kitchen, LifeQuickAction.Dining)) {
                            DropdownMenuItem(text = { Text(action.title) }, onClick = { expanded = false; onQuick(action) })
                        }
                    }
                }
            }
        }
    }
}

internal fun LazyListScope.mealList(state: LifeJournalState, onRefresh: () -> Unit, onMeal: (String) -> Unit,
    showCoverage: Boolean = true, showHeading: Boolean = true, showEnergy: Boolean = true,
    photoPreview: (suspend (String, String, Int) -> android.graphics.Bitmap)? = null) {
    if (showHeading) item { LifeSectionTitle("当日餐食") }
    when {
        state.mealError != null -> item { JournalError(state.mealError, onRefresh) }
        state.loading && state.meals.isEmpty() -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        state.meals.isEmpty() -> item { ShadowEmptyState(Mark.Meal, "这一天还没有餐食记录。") }
        else -> {
            val grouped = state.meals.groupBy { it.mealType }
            for (type in mealLabels.keys + grouped.keys) {
                val servings = grouped[type] ?: continue
                val label = mealLabels[type] ?: type
                item("meal-type:$type") {
                    Text(label + if (servings.size > 1) " · ${servings.size} 餐" else "", style = MaterialTheme.typography.labelLarge, color = Mark.Meal.ink)
                }
                items(servings, key = { "meal:${state.sessionGeneration}:${it.id}" }) { meal ->
                    val title = meal.foods.joinToString("、", limit = 3, truncated = "…") { it.name }.ifBlank {
                        meal.note?.takeIf(String::isNotBlank) ?: if (meal.photos.isNotEmpty()) "仅保存了图片" else "查看餐食详情"
                    }
                    val info = listOfNotNull(meal.snapshot?.recordedTime(), "${meal.foods.size} 项食物".takeIf { meal.foods.isNotEmpty() },
                        "${meal.photos.size} 张图片".takeIf { meal.photos.isNotEmpty() },
                        meal.foods.takeIf { showEnergy }?.let(::mealEnergy)?.let { (value, coverage) ->
                            if (showCoverage) "已知 $value · $coverage" else "已知 $value"
                        }).joinToString(" · ")
                    ShadowCard(padding = 12.dp) {
                        val cover = meal.photos.firstOrNull()
                        val leading: (@Composable () -> Unit)? = if (cover != null && state.mealsCachedAt == null && photoPreview != null) {
                            { MealListPhoto(cover) { id, size -> photoPreview(meal.id, id, size) } }
                        } else null
                        ShadowRow(Mark.Meal, title, note = info, titleMaxLines = 3, leading = leading, open = { onMeal(meal.id) })
                    }
                }
            }
        }
    }
}

internal fun LazyListScope.mealDetail(meal: JournalMeal, date: LocalDate, onDiscuss: ((ResourceRef, String) -> Unit)?,
    onEdit: (() -> Unit)? = null, onManage: (() -> Unit)? = null, onVoid:(()->Unit)?=null, onDiet:(()->Unit)?=null,
    photoScope: Long? = null, photoPreview: (suspend (String, Int) -> android.graphics.Bitmap)? = null,
    onTemplate: (() -> Unit)? = null, onRepeat: (() -> Unit)? = null) {
    val label = mealLabels[meal.mealType] ?: "餐食"
    item {
        val info = listOfNotNull(date.format(calendarDate),meal.snapshot?.recordedTime()).joinToString(" · ")
        Text(info,color = MaterialTheme.colorScheme.onSurfaceVariant)
        val energy = mealEnergy(meal.foods)
        if (energy == null) Text(label,style = MaterialTheme.typography.headlineLarge)
        else ValuePanel("$label · 已记录摄入",energy.first, Mark.Meal) { Text(energy.second,style = MaterialTheme.typography.bodySmall) }
    }
    if (onRepeat != null) item {
        FilledTonalButton(onClick = onRepeat) { Text("再吃一次") }
    }
    if (meal.photos.isNotEmpty()) item(key = "meal-photos:${meal.id}:$photoScope") {
        if (photoPreview != null) MealPhotoGallery(meal.photos, preview = photoPreview)
        else Text("${meal.photos.size} 张关联图片，联网后可查看。", style = MaterialTheme.typography.bodySmall)
    }
    if (meal.foods.isEmpty()) item { Text("这条记录没有食物明细。") }
    else {
        item { Text("菜品 · ${meal.foods.size} 项",style = MaterialTheme.typography.titleMedium) }
        items(meal.foods) { food -> MealFoodRow(food) }
    }
    meal.note?.takeIf(String::isNotBlank)?.let { note ->
        item { ShadowCard(padding = 14.dp) { DataCaption("备注"); SelectionContainer { Text(note) } } }
    }
    val ref = runCatching { ResourceRef("life.meal", meal.id) }.getOrNull()
    if (onDiscuss != null && ref != null) item {
        Button(onClick = { onDiscuss(ref, "${date} ${label}") }) { Text("问助手") }
    }
    val actions = listOfNotNull(
        onEdit?.let { Triple(Mark.Quick, "更正餐别或备注", it) },
        onDiet?.let { Triple(Mark.Health, "这餐的营养复盘", it) },
        onManage?.let { Triple(Mark.Meal, "菜品、营养与付款", it) },
        onTemplate?.let { Triple(Mark.Meal, "存为餐食模板", it) },
    )
    if (actions.isNotEmpty()) item {
        ShadowCard(padding = 12.dp) {
            actions.forEachIndexed { index, (mark, title, open) ->
                if (index > 0) ShadowRowDivider()
                ShadowRow(mark, title, titleMaxLines = 2, open = open)
            }
        }
    }
    if (onVoid!=null) item { TextButton(onClick=onVoid){Text("作废这条餐食记录", color = MaterialTheme.colorScheme.error)} }
}

internal fun LazyListScope.weightHistory(
    state: LifeJournalState, onRefresh: () -> Unit, onRecord: () -> Unit,
    onDiscuss: ((ResourceRef, String) -> Unit)?,
    onSample: ((JournalWeight) -> Unit)? = null,
    datedWeightTrend: Boolean = false,
    settings: HomeHealthSettings? = null,
    onWeightDays: (Int) -> Unit,
    fullEntry: (() -> Unit)? = null,
) {
    val period = state.weightDays
    item(key = "weight-period") {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (days in bodyTrendPeriods) {
                ShadowFilterChip(period == days, { onWeightDays(days) }, label = { Text("$days 天") })
            }
        }
        DataCaption("${state.date.minusDays(period - 1L)} 至 ${state.date}")
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = fullEntry ?: onRecord) { Text(LifeQuickAction.Weight.title) }
            if (fullEntry != null) TextButton(onClick = onRecord) { Text(JournalForm.Weight.title) }
        }
    }
    when {
        state.weightError != null -> item { JournalError(state.weightError, onRefresh) }
        state.loading && state.weights.isEmpty() -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        else -> {
            if (state.weights.isEmpty()) item { ShadowEmptyState(Mark.Scale, "这 $period 天内暂无可显示的体重测量。") }
            else {
                item {
                    val last = state.weights.last()
                    val status = settings?.status("weight", last.kilograms, "kg")
                    WeightTrendChart(state.weights.map { ResourcePoint(it.date, it.kilograms) }, settings) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            MarkTile(Mark.Scale)
                            Text("${last.kilograms.weightText(settings)} kg", Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge.copy(fontFeatureSettings = "tnum"),
                                color = status?.ink ?: MaterialTheme.colorScheme.onSurface)
                            if (status != null) HealthStatusTag(status)
                        }
                        DataCaption("每日末次测量 · 最近 ${last.date} · ${state.weights.size} 天有记录")
                        if (status != null) settings?.reference("weight")?.let { DataCaption(it.description()) }
                    }
                }
            }
            if (state.weightOtherUnits > 0) item { Text("另有 ${state.weightOtherUnits} 条测量使用了其他单位。") }
            if (state.weightsTruncated) item { Text("来源仅返回了部分测量。") }
            // The assistant's weight resource currently supports only 30-day windows.
            val ref=when {
                period != DEFAULT_WEIGHT_DAYS -> null
                datedWeightTrend -> runCatching { ResourceRef.weightTrendEnding(state.date) }.getOrNull()
                state.date==LocalDate.now() -> ResourceRef.weightTrend
                else -> null
            }
            if (onDiscuss != null && ref!=null && state.weights.isNotEmpty()) item {
                val title=if(datedWeightTrend) "截至 ${state.date} 的 30 天体重趋势" else "近 30 天体重趋势"
                Button(onClick = { onDiscuss(ref, title) }) { Text("问助手") }
            }
            item { TextButton(onClick = onRefresh, enabled = !state.loading) { Text("刷新测量") } }
            if (state.measurements.isNotEmpty()) item { LifeSectionTitle("测量明细") }
            val sameDay = state.measurements.groupingBy { it.date }.eachCount()
            items(state.measurements.asReversed(), key = { it.id }) { sample ->
                val caption = listOfNotNull(lifeRecordLabel(sample.source),
                    "记录尾号 ${sample.id.takeLast(8)}".takeIf { sameDay[sample.date] != 1 }).joinToString(" · ")
                HealthReadingRow("${sample.kilograms.weightText(settings)} kg",
                    listOf(sample.timeLabel(ZoneId.systemDefault()), caption).filter(String::isNotBlank).joinToString(" · "),
                    settings?.status("weight", sample.kilograms, "kg"), onSample?.let { { it(sample) } })
            }
        }
    }
}

internal fun JournalWeight.timeLabel(zone: ZoneId) = measurementTime(date, occurredAt, zone)

internal fun measurementTime(date: LocalDate, occurredAt: String?, zone: ZoneId): String {
    val local = occurredAt?.let { runCatching { Instant.parse(it).atZone(zone) }.getOrNull() } ?: return date.toString()
    val stamp = local.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
    return if (local.toLocalDate() == date) stamp else "$date · 本机时间 $stamp"
}
