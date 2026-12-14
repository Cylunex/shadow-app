package com.shadow.app.life

import androidx.compose.foundation.gestures.detectHorizontalDragGestures

import com.shadow.app.ShadowTopAppBar

import com.shadow.app.ShadowEmptyState
import com.shadow.app.Mark
import com.shadow.app.MarkTile
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowTone
import com.shadow.app.shadowDark

import com.shadow.app.ShadowFilterChip
import com.shadow.app.ShadowTabs

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

class LifeHealthInsightsActivity:ComponentActivity() {
    companion object {
        internal fun intent(context:Context,owner:ProductSession,tab:String="body",day:LocalDate=LocalDate.now(),mealId:String?=null):Intent=
            destination(context,owner.accountId,owner.subjectId,owner.generation,tab,day,mealId)
        internal fun destination(context:Context,account:String,subject:String,generation:Long,tab:String,day:LocalDate,mealId:String?):Intent {
            require(tab in insightTabs && (mealId==null || tab=="diet"))
            return Intent(context,LifeHealthInsightsActivity::class.java).putExtra("owner",account).putExtra("subject",subject)
                .putExtra("generation",generation).putExtra("tab",tab).putExtra("date",day.toString()).putExtra("meal",mealId?.let(::reviewId))
        }
    }
    private var visible by mutableIntStateOf(0)
    override fun onResume(){super.onResume();visible++}
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState);enableEdgeToEdge();window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val app=application as ShadowApp
        setContent { BotTheme {
            val child=rememberLifeChildLauncher(this)
            val retained=rememberSaveableStateHolder()
            var owner by remember{mutableStateOf<ProductSession?>(null)}
            var failure by remember{mutableStateOf<String?>(null)}
            val jobs=rememberCoroutineScope()
            WatchLifeBrowseOwner(app) {
                owner=null
                visible++
            }
            val sync = rememberJournalChanges(app, owner)
            LaunchedEffect(sync.revision) { if (sync.revision > 0) visible++ }
            LaunchedEffect(visible) {
                if(visible<=0)return@LaunchedEffect
                try{
                    failure = null
                    val s=withContext(Dispatchers.IO){app.sessions.active()}
                    check(s!=null && s.accountId==intent.getStringExtra("owner") && s.subjectId==intent.getStringExtra("subject") &&
                        s.generation==intent.getLongExtra("generation",-1)){"生活账号已切换，请从当前账号重新打开。"}
                    owner=s
                }catch(c:CancellationException){throw c}catch(e:Exception){owner = null; failure=e.message ?: "无法读取生活账号。"}
            }
            val background = MaterialTheme.colorScheme.background
            Surface(Modifier.fillMaxSize(), color = background) { Column(Modifier.safeDrawingPadding().fillMaxSize()){
                val meal = intent.getStringExtra("meal")
                val s = owner
                fun open(i:Intent) {
                    if (s == null) return
                    jobs.launch {
                        try {
                            withContext(Dispatchers.IO) { app.checkLifeAccount(s) }
                            if (owner == s) child(i)
                        } catch(c:CancellationException) {
                            throw c
                        } catch(e:Exception) {
                            if(owner == s) {
                                owner=null
                                failure=e.message ?: "无法读取生活账号。"
                            }
                        }
                    }
                }
                ShadowTopAppBar(title = { Text(if (meal == null) "健康与饮食" else "单餐营养复盘") },
                    navigationIcon = { IconButton(onClick = ::finish) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") } },
                    actions = {
                        if (meal == null && s != null) TextButton(onClick = {
                            open(DeviceSettingsActivity.healthSyncIntent(this@LifeHealthInsightsActivity, s))
                        }) { Text("健康同步") }
                        LifeShellNavigation(this@LifeHealthInsightsActivity)
                    },
                    windowInsets = WindowInsets(0))
                if(s==null){if(failure==null)LinearProgressIndicator(Modifier.fillMaxWidth()) else Text(failure.orEmpty())}
                else retained.SaveableStateProvider(libraryOwnerKey(s,"insights")){
                    val store=remember(s){LifeInsightStore(app,s)}
                    var tab by rememberSaveable{mutableStateOf(intent.getStringExtra("tab")?.takeIf{it in insightTabs} ?: "body")}
                    var date by rememberSaveable{mutableStateOf(intent.getStringExtra("date") ?: LocalDate.now().toString())}
                    val day=LocalDate.parse(date)
                    if(meal==null){
                        ShadowTabs(insightTabs, tab, { tab = it }, Modifier.padding(horizontal = 20.dp))
                        if (tab != "labs") Box(Modifier.padding(horizontal = 20.dp)) {
                            JournalDateSelector(day, { date = it.toString() })
                        }
                    }
                    val record:(String,String)->Unit={kind,id->open(LifeDayDetailActivity.intent(this@LifeHealthInsightsActivity,s,DayRecordTarget("health",kind,id,null)))}
                    val settings = if (meal == null && tab in setOf("activity", "sleep", "diet"))
                        rememberHealthSettings(DeviceOwner(s.accountId, s.generation, s.subjectId), visible) else null
                    val tabs = rememberSaveableStateHolder()
                    val pending = remember(tab) { mutableIntStateOf(0) }
                    var pulled by remember(tab) { mutableStateOf(false) }
                    LaunchedEffect(pulled, visible, pending.intValue) {
                        if (pulled && pending.intValue == 0) {
                            withFrameNanos { }
                            if (pending.intValue == 0) pulled = false
                        }
                    }
                    com.shadow.app.ShadowRefresh(
                        refreshing = pulled,
                        refresh = { pulled = true; visible++ },
                        label = "刷新健康数据", modifier = Modifier.weight(1f).fillMaxWidth(),
                        enabled = meal == null,
                    ) {
                        CompositionLocalProvider(LocalInsightRequests provides pending) {
                            Column(Modifier.fillMaxSize()) {
                                tabs.SaveableStateProvider(tab) { when(tab){
                                    "body"->InsightRead(libraryOwnerKey(s, "health-preferences"),
                                        { withContext(Dispatchers.IO) { HomeHealthPreferences(app,s).read() } }, revision = visible) { prefs ->
                                        BodyTrends(store,prefs,day,revision=visible,record={record("weight_sample",it)},configure={k,u->
                                            open(LifeHomeHealthSettingsActivity.intent(this@LifeHealthInsightsActivity,s,k,u))
                                        })
                                    }
                                    "activity","sleep"->InsightDaily(store,day,tab=="sleep",record,training={
                                        open(LifeTrainingActivity.intent(this@LifeHealthInsightsActivity,s,date=it))
                                    },recovery={open(LifeReviewActivity.intent(this@LifeHealthInsightsActivity,s,LifeReviewSection.Recovery,date=it))}, revision=visible, settings=settings)
                                    "diet"->if(meal!=null)Column(Modifier.padding(horizontal = 20.dp)) { InsightRead(meal,{store.meal(meal)},visible){MealNutritionRead(it)} }
                                        else DietPeriodRead(store,day,ZoneId.systemDefault(),{base,refresh->DietDiaryActions(app,s,base,refresh)},revision=visible,settings=settings){id->
                                            open(intent(this@LifeHealthInsightsActivity,s,"diet",day,id))
                                        }
                                    "labs"->Column(Modifier.padding(horizontal = 20.dp)) { LabArchiveRead(store,{id->open(LifeReviewActivity.intent(this@LifeHealthInsightsActivity,s,LifeReviewSection.Labs,id))},
                                        {open(LifeReviewActivity.intent(this@LifeHealthInsightsActivity,s,LifeReviewSection.Labs))}, revision=visible) }
                                } }
                            }
                        }
                    }
                }
            }}
        }}
    }
}

private val LocalInsightRequests = staticCompositionLocalOf<MutableIntState?> { null }

@Composable internal fun <T:Any> InsightRead(identity:Any,load:suspend ()->T,revision:Int = 0,ready:@Composable (T)->Unit){
    var retry by remember(identity){mutableIntStateOf(0)}
    var value by remember(identity){mutableStateOf<T?>(null)}
    var error by remember(identity){mutableStateOf<String?>(null)}
    val pending = LocalInsightRequests.current
    LaunchedEffect(identity,retry,revision){
        if (pending != null) pending.intValue++
        error = null
        try { value = load() }
        catch(c:CancellationException){throw c}
        catch(e:Exception) {
            if (e is LifeHttpFailure && e.status in setOf(401, 403, 404, 410)) value = null
            error = e.message ?: "读取失败，请重试。"
        } finally {
            if (pending != null) pending.intValue--
        }
    }
    val data=value
    error?.let { JournalError(it) { retry++ } }
    if(data!=null)ready(data)
    else if(error==null)LinearProgressIndicator(Modifier.fillMaxWidth())
}
@Composable internal fun InsightChoices(labels: Map<String, String>, selected: String,
    inset: androidx.compose.ui.unit.Dp = 20.dp, pick: (String) -> Unit) {
    val keys = labels.keys.toList()
    val selectedIndex = keys.indexOf(selected)
    val state = androidx.compose.foundation.lazy.rememberLazyListState(initialFirstVisibleItemIndex = if (selectedIndex <= 1) 0 else selectedIndex)
    // The picker can jump directly to a chip that is far outside the current viewport.
    LaunchedEffect(selectedIndex) {
        val layout = state.layoutInfo
        if (selectedIndex >= 0 && layout.visibleItemsInfo.none {
                it.index == selectedIndex && it.offset >= layout.viewportStartOffset &&
                    it.offset + it.size <= layout.viewportEndOffset
            }) {
            state.scrollToItem(selectedIndex)
        }
    }
    LazyRow(Modifier.fillMaxWidth(), state = state, contentPadding = PaddingValues(horizontal = inset),
        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        items(keys, key = { it }) { id ->
            ShadowFilterChip(selected == id, { pick(id) }, label = { Text(labels.getValue(id)) })
        }
    }
}
@Composable internal fun InsightWindow(days:Int,options:List<Int>, inset: androidx.compose.ui.unit.Dp = 20.dp, pick:(Int)->Unit){
    InsightChoices(options.associate{it.toString() to if(it==1)"当天" else "$it 天"},days.toString(), inset){pick(it.toInt())}
}
internal fun insightNumber(value:Double)=String.format(Locale.ROOT,"%.2f",value).trimEnd('0').trimEnd('.')
@Composable internal fun InsightChart(values: List<Pair<LocalDate, Double>>, daily: Boolean = false,
    ink: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.primary, selected: LocalDate? = null,
    dateRange: ClosedRange<LocalDate>? = null, valueUnit: String = "",
    settings: HomeHealthSettings? = null, metric: String = "",
    inspectedActions: (@Composable (sourceIndex: Int) -> Unit)? = null) {
    if (values.isEmpty()) return
    val low = remember(values) { values.minOf { it.second } }
    val high = remember(values) { values.maxOf { it.second } }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val surface = MaterialTheme.colorScheme.surface
    val rule = MaterialTheme.colorScheme.outlineVariant
    val haptics = LocalHapticFeedback.current
    // Keep the source index, including for two identical readings on the same date.
    val sourceIndices = remember(values) { values.indices.sortedBy { values[it].first } }
    val observed = remember(values) { sourceIndices.map { values[it] } }
    val first = dateRange?.start ?: observed.first().first
    val last = dateRange?.endInclusive ?: observed.last().first
    val limits = remember(metric, settings, valueUnit, low, high) {
        settings?.scale(metric)?.chartBoundaries(valueUnit, low, high).orEmpty()
    }
    val referenceInk = ShadowTone.Green.ink
    val statuses = remember(observed, metric, settings, valueUnit) {
        val scale = settings?.scale(metric)
        observed.map { scale?.status(it.second, valueUnit) }
    }
    val dark = shadowDark
    val colors = remember(statuses, dark, ink) { statuses.map { it?.tone?.inkFor(dark) ?: ink } }
    val positions = remember(observed, first, last, daily) {
        val counts = if (daily) emptyMap() else observed.groupingBy { it.first }.eachCount()
        val hasRepeatedDays = !daily && counts.size < observed.size
        val span = last.toEpochDay() - first.toEpochDay()
        var position = 0
        FloatArray(observed.size) { index ->
            val day = observed[index].first
            val elapsed = day.toEpochDay() - first.toEpochDay()
            if (hasRepeatedDays) {
                position = if (index > 0 && observed[index - 1].first == day) position + 1 else 0
                ((elapsed + (position + .5) / counts.getValue(day)) / (span + 1)).toFloat()
            } else if (span == 0L) .5f else elapsed.toFloat() / span
        }
    }
    var inspected by remember(values, selected, metric, valueUnit) { mutableStateOf<Int?>(null) }
    val focused = inspected
    val activeIndex = focused ?: if (selected == null) -1 else observed.indexOfLast { it.first == selected }
    val inspectedPoint = observed.getOrNull(activeIndex)?.takeIf { focused != null || statuses[activeIndex] != null }
    fun number(value: Double) = if (metric.isEmpty()) insightNumber(value)
        else value.toString().healthNumberText(metric, settings, valueUnit)
    val reading = inspectedPoint?.let { (day, value) ->
        val label = "${day.monthValue}月${day.dayOfMonth}日 · ${number(value)} $valueUnit".trimEnd()
        listOfNotNull(label, statuses[activeIndex]?.label).joinToString(" · ")
    }
    fun inspect(index: Int): Boolean {
        if (index == inspected) return false
        inspected = index
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        return true
    }
    fun nearest(x: Float, width: Int): Int {
        val fraction = (x / width.coerceAtLeast(1)).coerceIn(0f, 1f)
        val match = positions.binarySearch(fraction)
        if (match >= 0) return match
        val next = -match - 1
        return when {
            next == 0 -> 0
            next == positions.size -> positions.lastIndex
            fraction - positions[next - 1] <= positions[next] - fraction -> next - 1
            else -> next
        }
    }
    val input = Modifier.pointerInput(values, first, last, haptics, selected, metric, valueUnit, daily) {
        detectTapGestures { position ->
            val index = if (daily) {
                val span = last.toEpochDay() - first.toEpochDay()
                val candidate = first.plusDays((span * (position.x / size.width.coerceAtLeast(1)).toDouble()).roundToLong().coerceIn(0L, span))
                observed.indexOfLast { it.first == candidate }.takeIf { it >= 0 } ?: return@detectTapGestures
            } else nearest(position.x, size.width)
            if (index == inspected) inspected = null else inspect(index)
        }
    }.pointerInput(values, first, last, haptics, selected, metric, valueUnit, daily) {
        detectHorizontalDragGestures(onDragStart = { inspect(nearest(it.x, size.width)) }) { change, _ ->
            change.consume()
            inspect(nearest(change.position.x, size.width))
        }
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Column(Modifier.height(96.dp), verticalArrangement = if (low == high) Arrangement.Center else Arrangement.SpaceBetween) {
            Text(number(high), style = MaterialTheme.typography.labelSmall, color = muted)
            if (high != low) Text(number(low), style = MaterialTheme.typography.labelSmall, color = muted)
        }
        Column(Modifier.weight(1f)) {
            Canvas(Modifier.fillMaxWidth().height(96.dp).padding(horizontal = 3.dp, vertical = 7.dp).then(input)
                .semantics {
                    contentDescription = "趋势图，${values.size} 个观测值"
                    if (reading != null) stateDescription = reading
                    customActions = buildList {
                        val previous = if (activeIndex < 0) observed.lastIndex else activeIndex - 1
                        if (previous in observed.indices) add(CustomAccessibilityAction("上一个数据点") { inspect(previous) })
                        if (activeIndex < observed.lastIndex) add(CustomAccessibilityAction("下一个数据点") { inspect(activeIndex + 1) })
                    }
                }) {
                if (low == high) {
                    drawLine(rule, Offset(0f,center.y), Offset(size.width,center.y), 1.dp.toPx())
                } else {
                    drawLine(rule, Offset.Zero, Offset(size.width, 0f), 1.dp.toPx())
                    drawLine(rule, Offset(0f,size.height), Offset(size.width,size.height), 1.dp.toPx())
                }
                fun y(value: Double) = if (high == low) size.height / 2
                    else ((high - value) / (high - low) * size.height).toFloat()
                if (limits.isNotEmpty()) {
                    val dashes = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))
                    for (limit in limits) {
                        drawLine(referenceInk, Offset(0f, y(limit)), Offset(size.width, y(limit)),
                            strokeWidth = 1.dp.toPx(), pathEffect = dashes)
                    }
                }
                fun point(index: Int) = Offset(positions[index] * size.width, y(observed[index].second))
                if (focused != null) {
                    val x = positions[focused] * size.width
                    drawLine(rule, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                }
                var a = point(0)
                for (index in 1 until observed.size) {
                    val b = point(index)
                    if (!daily || observed[index].first.toEpochDay() - observed[index - 1].first.toEpochDay() == 1L) {
                        val line = if (colors[index - 1] == colors[index]) colors[index] else muted
                        drawLine(line, a, b, 2.dp.toPx())
                    }
                    a = b
                }
                for (i in observed.indices) {
                    val point = point(i)
                    val active = i == activeIndex
                    drawCircle(colors[i],if (active) 4.5.dp.toPx() else if (statuses[i] != null) 3.5.dp.toPx() else 2.5.dp.toPx(),point)
                    if (active) drawCircle(surface,2.dp.toPx(),point)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = if (first == last) Arrangement.Center else Arrangement.SpaceBetween) {
                Text(first.toString(), style = MaterialTheme.typography.labelSmall, color = muted)
                if (first != last) Text(last.toString(), style = MaterialTheme.typography.labelSmall, color = muted)
            }
            if (reading != null) Text(reading, style = MaterialTheme.typography.bodySmall, color = colors[activeIndex])
            else DataCaption("点按或滑动图表查看读数")
        }
    }
    if (limits.isNotEmpty()) {
        val bounds = limits.joinToString("、") {
            it.toBigDecimal().round(java.math.MathContext(12)).stripTrailingZeros().toPlainString()
        }
        Text("参考虚线 · $bounds $valueUnit", color = referenceInk, style = MaterialTheme.typography.labelMedium)
    }
    if (focused != null) inspectedActions?.invoke(sourceIndices[focused])
    HealthStatusLegend(statuses)
}
@Composable private fun BodyTrends(store:LifeInsightStore,prefs:HomeHealthSettings,day:LocalDate,revision:Int,record:(String)->Unit,configure:(String?,String?)->Unit){
    val visible=bodyMetrics.filterKeys{it !in prefs.hidden}
    var chosen by rememberSaveable{mutableStateOf("weight")}
    var days by rememberSaveable{mutableIntStateOf(30)}
    val metric=chosen.takeIf{it in visible} ?: visible.keys.firstOrNull()
    BodyMetricPicker(visible, metric, configure = { configure(null, null) }) { chosen = it }
    if(metric==null){Text("当前已隐藏全部身体指标。");return}
    InsightWindow(days, listOf(7,30,90)) { days = it }
    InsightRead(Triple(metric,day,days),{store.trend(metric,day,days)},revision){trend->
        val strips=trend.series.filter{it.key !in prefs.hidden && it.points.isNotEmpty()}
        LazyColumn(verticalArrangement=Arrangement.spacedBy(10.dp),contentPadding=PaddingValues(start=20.dp, end=20.dp, bottom=18.dp)){
            if(strips.isEmpty())item{ShadowEmptyState(Mark.Health, "本期没有可显示的${visible[metric]}记录。")}
            if(trend.truncated)item{Text("本期记录超过 1000 次，仅显示最近 1000 次。")}
            for(series in strips){
                val p=series.points
                fun reading(value: Double) = value.toString().healthNumberText(series.key, prefs, series.unit) + " " + series.unit
                fun measurement(point: InsightPoint) = if (series.key == "lab_value" || series.key == "fitness_value")
                    "${point.text} ${series.unit}" else reading(point.value)
                item {
                    val latest = p.last()
                    val status = prefs.status(series.key, latest.value, series.unit)
                    ShadowCard(padding = 16.dp) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            MarkTile(Mark.Health, 34.dp)
                            Box(Modifier.weight(1f)) { LifeSectionTitle(series.label) }
                            if (status != null) HealthStatusTag(status)
                        }
                        Text(measurement(latest), style = MaterialTheme.typography.headlineLarge.copy(fontFeatureSettings = "tnum"),
                            color = status?.ink ?: MaterialTheme.colorScheme.onSurface)
                        DataCaption("最近一次 · ${latest.day} · 本期 ${p.size} 次测量")
                        if (status != null) prefs.reference(series.key)?.let { DataCaption(it.description()) }
                        InsightChart(p.map { it.day to it.value }, ink = ShadowTone.Purple.ink, valueUnit = series.unit,
                            settings = prefs, metric = series.key) { index ->
                            val point = p[index]
                            DataCaption(measurementTime(point.day, point.time, ZoneId.systemDefault()))
                            TextButton(onClick = { record(point.id) }) { Text("查看原测量") }
                            point.otherId?.let { id ->
                                TextButton(onClick = { record(id) }) { Text("查看另一项原测量") }
                            }
                        }
                        val stats = listOf("平均" to p.map { it.value }.average(), "最低" to p.minOf { it.value }, "最高" to p.maxOf { it.value })
                        LifeMetricGrid(stats.map { (label, value) -> label to reading(value) },
                            itemColors = stats.map { (_, value) -> prefs.status(series.key, value, series.unit)?.ink })
                        TextButton(onClick = { configure(series.key, series.unit) }) { Text("调整此项参考范围") }
                    }
                }
                item { Text("测量明细", style = MaterialTheme.typography.titleMedium) }
                val dailyCounts = p.groupingBy { it.day }.eachCount()
                items(p.asReversed()){point->
                    val caption = listOfNotNull(measurementTime(point.day, point.time, ZoneId.systemDefault()), lifeRecordLabel(point.source),
                        "记录尾号 ${point.id.takeLast(8)}".takeIf { dailyCounts[point.day] != 1 }).joinToString(" · ")
                    HealthReadingRow(measurement(point), caption, prefs.status(series.key, point.value, series.unit)) { record(point.id) }
                    point.otherId?.let{id->TextButton(onClick={record(id)}){Text("查看另一项原测量")}}
                }
            }
        }
    }
}
