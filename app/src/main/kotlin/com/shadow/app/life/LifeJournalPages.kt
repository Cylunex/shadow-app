package com.shadow.app.life

import com.shadow.app.ShadowEmptyState

import com.shadow.app.ShadowCard
import com.shadow.app.ShadowRow
import com.shadow.app.ShadowRowDivider
import com.shadow.app.Mark
import com.shadow.app.MarkTile
import com.shadow.app.cardEdge

import android.app.DatePickerDialog
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.shadow.app.WeightTrendChart
import com.shadow.bot.ResourcePoint
import com.shadow.bot.ResourceRef
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val mealLabels = linkedMapOf(
    "breakfast" to "早餐", "lunch" to "午餐", "dinner" to "晚餐", "snack" to "加餐", "other" to "其他"
)

private val calendarDate = DateTimeFormatter.ofPattern("yyyy年M月d日 E", Locale.SIMPLIFIED_CHINESE)
private fun Double.weightText() = NumberFormat.getNumberInstance().apply {
    maximumFractionDigits = 2
    isGroupingUsed = false
}.format(this)

@Composable internal fun JournalDateSelector(date: LocalDate, onDate: (LocalDate) -> Unit, step: Boolean = true, monthOnly: Boolean = false) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val onSelect by rememberUpdatedState(onDate)
    if (choosing) DisposableEffect(context, date, step) {
        val picker = DatePickerDialog(context, { _, year, month, day ->
            choosing = false
            onSelect(LocalDate.of(year, month + 1, day))
        }, date.year, date.monthValue - 1, date.dayOfMonth)
        if (step) picker.setButton(android.content.DialogInterface.BUTTON_NEUTRAL, "今天") { _, _ -> onSelect(LocalDate.now()) }
        picker.setOnDismissListener { choosing = false }
        picker.show()
        onDispose { picker.setOnDismissListener(null); picker.dismiss() }
    }
    if (step) {
        val format = if (date.year == LocalDate.now().year) DateTimeFormatter.ofPattern("M月d日 E", Locale.CHINA) else calendarDate
        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, border = cardEdge()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { onDate(date.minusDays(1)) }) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "前一天") }
                TextButton(onClick = { choosing = true }, modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)) {
                    Icon(Icons.Outlined.DateRange, null, Modifier.size(18.dp), tint = Mark.Life.ink)
                    Spacer(Modifier.width(7.dp))
                    Text(date.format(format), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
                IconButton(onClick = { onDate(date.plusDays(1)) }) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "后一天") }
            }
        }
    } else if (monthOnly) {
        TextButton(onClick = { choosing = true }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)) {
            Icon(Icons.Outlined.DateRange, null, Modifier.size(18.dp), tint = Mark.Money.ink)
            Spacer(Modifier.width(7.dp))
            Text("${date.year}年${date.monthValue}月", textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    } else OutlinedButton(onClick = { choosing = true }) {
        Text(date.format(calendarDate))
    }
}

@Composable internal fun JournalDaySummary(state: LifeJournalState, onMeals: () -> Unit, onWeight: () -> Unit) {
    val mealCount = when {
        state.mealError != null -> "读取失败"
        state.loading && state.meals.isEmpty() -> "读取中"
        else -> "${state.meals.size} 餐"
    }
    val weight = state.weights.lastOrNull()
    val lastWeight = when {
        state.weightError != null -> "读取失败"
        weight != null -> "${weight.kilograms.weightText()} kg"
        state.loading -> "读取中"
        state.weightOtherUnits > 0 -> "其他单位"
        else -> "暂无数据"
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 310.dp || LocalDensity.current.fontScale > 1.4f) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SummaryLink(Mark.Meal, "当日饮食", mealCount, onMeals, Modifier.fillMaxWidth())
                SummaryLink(Mark.Scale, "近 30 天体重", lastWeight, onWeight, Modifier.fillMaxWidth())
            }
        } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SummaryLink(Mark.Meal, "当日饮食", mealCount, onMeals, Modifier.weight(1f))
            SummaryLink(Mark.Scale, "近 30 天体重", lastWeight, onWeight, Modifier.weight(1f))
        }
    }
}

@Composable private fun SummaryLink(mark: Mark, label: String, value: String, onOpen: () -> Unit, modifier: Modifier) {
    Surface(onClick = onOpen, modifier = modifier, shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surface, border = cardEdge()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MarkTile(mark, 28.dp)
                Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(value, style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"), fontWeight = FontWeight.Medium)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun MealDayOverview(state: LifeJournalState, record: () -> Unit, onQuick: ((LifeQuickAction) -> Unit)?) {
    val energy = remember(state.meals) { mealEnergy(state.meals.flatMap(JournalMeal::foods)) }
    ShadowCard(padding = 16.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MarkTile(Mark.Meal)
            Text("饮食概览", style = MaterialTheme.typography.titleMedium)
        }
        if (state.mealError == null && !state.loading && state.meals.isNotEmpty()) {
            val metrics = listOfNotNull("已记餐次" to "${state.meals.size} 餐", energy?.let { "已知摄入能量" to it.first })
            ValueFacts(metrics)
            if (energy != null) DataCaption(energy.second)
            else DataCaption("已记录的菜品缺少能量数据。")
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = record) { Text("记一餐") }
            if (onQuick != null) {
                OutlinedButton(onClick = { onQuick(LifeQuickAction.Kitchen) }) { Text("厨房") }
                TextButton(onClick = { onQuick(LifeQuickAction.Dining) }) { Text("食堂与饮食偏好") }
            }
        }
    }
}

internal fun LazyListScope.mealList(state: LifeJournalState, onRefresh: () -> Unit, onMeal: (String) -> Unit) {
    item {
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            LifeSectionTitle("当日餐食", Modifier.weight(1f))
            if (state.mealError == null) TextButton(onClick = onRefresh, enabled = !state.loading) { Text("刷新") }
        }
    }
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
                items(servings,key = { it.id }) { meal ->
                    val title = meal.foods.joinToString("、", limit = 3, truncated = "…") { it.name }.ifBlank {
                        meal.note?.takeIf(String::isNotBlank) ?: "查看餐食详情"
                    }
                    val info = listOfNotNull(meal.snapshot?.recordedTime(), "${meal.foods.size} 项食物".takeIf { meal.foods.isNotEmpty() },
                        mealEnergy(meal.foods)?.let { (value, coverage) -> "已知 $value · $coverage" }).joinToString(" · ")
                    ShadowCard(padding = 12.dp) {
                        ShadowRow(Mark.Meal, title, note = info, titleMaxLines = 3, open = { onMeal(meal.id) })
                    }
                }
            }
        }
    }
}

internal fun LazyListScope.mealDetail(meal: JournalMeal, date: LocalDate, onDiscuss: ((ResourceRef, String) -> Unit)?,
    onEdit: (() -> Unit)? = null, onManage: (() -> Unit)? = null, onVoid:(()->Unit)?=null, onDiet:(()->Unit)?=null) {
    val label = mealLabels[meal.mealType] ?: "餐食"
    item {
        val info = listOfNotNull(date.format(calendarDate),meal.snapshot?.recordedTime()).joinToString(" · ")
        Text(info,color = MaterialTheme.colorScheme.onSurfaceVariant)
        val energy = mealEnergy(meal.foods)
        if (energy == null) Text(label,style = MaterialTheme.typography.headlineLarge)
        else ValuePanel("$label · 已记录摄入",energy.first, Mark.Meal) { Text(energy.second,style = MaterialTheme.typography.bodySmall) }
    }
    if (meal.foods.isEmpty()) item { Text("这条记录没有食物明细。") }
    else {
        item { Text("菜品 · ${meal.foods.size} 项",style = MaterialTheme.typography.titleMedium) }
        items(meal.foods) { food -> MealFoodRow(food) }
    }
    meal.note?.takeIf(String::isNotBlank)?.let { note ->
        item { Text("备注", style = MaterialTheme.typography.titleMedium); SelectionContainer { Text(note) } }
    }
    val ref = runCatching { ResourceRef("life.meal", meal.id) }.getOrNull()
    if (onDiscuss != null && ref != null) item {
        Button(onClick = { onDiscuss(ref, "${date} ${label}") }) { Text("问助手") }
    }
    val actions = listOfNotNull(
        onEdit?.let { Triple(Mark.Quick, "更正餐别或备注", it) },
        onDiet?.let { Triple(Mark.Health, "这餐的营养复盘", it) },
        onManage?.let { Triple(Mark.Meal, "菜品、营养与付款", it) },
    )
    if (actions.isNotEmpty()) item {
        ShadowCard(padding = 12.dp) {
            actions.forEachIndexed { index, (mark, title, open) ->
                if (index > 0) ShadowRowDivider()
                ShadowRow(mark, title, titleMaxLines = 2, open = open)
            }
        }
    }
    if (onVoid!=null) item { TextButton(onClick=onVoid){Text("作废这条餐食记录")} }
}

internal fun LazyListScope.weightHistory(
    state: LifeJournalState, onRefresh: () -> Unit, onRecord: () -> Unit,
    onDiscuss: ((ResourceRef, String) -> Unit)?,
    onSample: ((JournalWeight) -> Unit)? = null,
    datedWeightTrend: Boolean = false,
) {
    item {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                LifeSectionTitle("近 30 天")
                DataCaption("${state.date.minusDays(29)} 至 ${state.date}")
            }
            FilledTonalButton(onClick = onRecord) { Text("记体重") }
        }
    }
    when {
        state.weightError != null -> item { JournalError(state.weightError, onRefresh) }
        state.loading && state.weights.isEmpty() -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        else -> {
            if (state.weights.isEmpty()) item { ShadowEmptyState(Mark.Scale, "这 30 天内暂无可显示的体重测量。") }
            else {
                item {
                    val last = state.weights.last()
                    WeightTrendChart(state.weights.map { ResourcePoint(it.date, it.kilograms) }) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            MarkTile(Mark.Scale)
                            Text("${last.kilograms.weightText()} kg", style = MaterialTheme.typography.headlineLarge.copy(fontFeatureSettings = "tnum"))
                        }
                        DataCaption("每日末次测量 · 最近 ${last.date} · ${state.weights.size} 天有记录")
                    }
                }
            }
            if (state.weightOtherUnits > 0) item { Text("另有 ${state.weightOtherUnits} 条测量使用了其他单位。") }
            if (state.weightsTruncated) item { Text("来源仅返回了部分测量。") }
            val ref=when {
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
                ShadowCard(padding = 12.dp) {
                    ShadowRow(Mark.Scale, "${sample.kilograms.weightText()} kg",
                        note = listOf(sample.timeLabel(ZoneId.systemDefault()), caption).filter(String::isNotBlank).joinToString(" · "),
                        open = onSample?.let { { it(sample) } })
                }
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
