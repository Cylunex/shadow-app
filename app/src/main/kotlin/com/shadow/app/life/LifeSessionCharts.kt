package com.shadow.app.life

import androidx.compose.foundation.gestures.detectHorizontalDragGestures

import com.shadow.app.ShadowFilterChip
import com.shadow.app.TREND_ZOOM_THRESHOLD
import com.shadow.app.TrendNavigator
import com.shadow.app.TrendZoomControl
import com.shadow.app.trendWindow
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import com.shadow.life.HealthRecordResultDtoWorkoutSessionFactRoutePointsEntry
import com.shadow.life.HealthRecordResultDtoWorkoutSessionFactExerciseSamplesEntry
import com.shadow.life.HealthRecordResultDtoSleepSessionFactStageIntervalsEntry
import com.shadow.life.HealthRecordResultDtoSleepSessionFactStageIntervalsEntryStage
import com.shadow.life.SleepRecording
import com.shadow.life.WorkoutRecording
import org.json.JSONObject
import java.time.ZoneId
import java.time.format.DateTimeFormatter

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowTone
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.text.NumberFormat
import kotlin.math.*

private fun isInstant(value:String) = runCatching { Instant.parse(value) }.isSuccess
private fun JSONObject.recordingZone() = reviewText("time_zone")?.takeIf { runCatching { ZoneId.of(it) }.isSuccess }

internal fun workoutRecording(fact:JSONObject):WorkoutRecording {
    val route = fact.reviewRows("route_points").mapNotNull { row ->
        val time = row.optString("at").takeIf(::isInstant) ?: return@mapNotNull null
        val lat = row.optDouble("latitude")
        val lon = row.optDouble("longitude")
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) null
        else HealthRecordResultDtoWorkoutSessionFactRoutePointsEntry(time, lat, lon)
    }.sortedBy { Instant.parse(it.at) }
    val samples = fact.reviewRows("exercise_samples").mapNotNull { row ->
        val time = row.optString("at").takeIf(::isInstant) ?: return@mapNotNull null
        val heart = row.optDouble("heart_rate").takeIf { it.isFinite() && it > 0 }
        val speed = row.optDouble("speed_mps").takeIf { it.isFinite() && it >= 0 }
        if (heart == null && speed == null) null else HealthRecordResultDtoWorkoutSessionFactExerciseSamplesEntry(time, heart, speed)
    }.sortedBy { Instant.parse(it.at) }
    return WorkoutRecording(fact.recordingZone() ?: ZoneId.systemDefault().id, route, samples, fact.recordingZone() == null)
}

internal fun sleepRecording(fact:JSONObject):SleepRecording {
    val stages = fact.reviewRows("stage_intervals").mapNotNull { row ->
        val stage = HealthRecordResultDtoSleepSessionFactStageIntervalsEntryStage.entries.find { it.wireValue == row.optString("stage") }
            ?: return@mapNotNull null
        val start = row.optString("start").takeIf(::isInstant) ?: return@mapNotNull null
        val end = row.optString("end").takeIf(::isInstant) ?: return@mapNotNull null
        if (Instant.parse(end) <= Instant.parse(start)) null else HealthRecordResultDtoSleepSessionFactStageIntervalsEntry(start, end, stage)
    }.sortedBy { Instant.parse(it.start) }
    return SleepRecording(fact.recordingZone() ?: ZoneId.systemDefault().id, fact.reviewText("started_at")?.takeIf(::isInstant),
        fact.reviewText("ended_at")?.takeIf(::isInstant), fact.reviewText("provider_sleep_score")?.toLongOrNull(), stages, fact.recordingZone() == null)
}

@Composable private fun RecordingCard(content:@Composable ColumnScope.()->Unit) {
    ShadowCard(padding = 16.dp, content = content)
}

private val stageNames=mapOf("awake" to "清醒","rem" to "REM","light" to "浅睡","deep" to "深睡")
internal fun sleepBandTone(label: String) = when (label) {
    "清醒" -> ShadowTone.Orange
    "REM", "快速眼动" -> ShadowTone.Pink
    "浅睡" -> ShadowTone.Cyan
    "深睡" -> ShadowTone.Purple
    else -> ShadowTone.Neutral
}
private fun epoch(value:String)=Instant.parse(value).toEpochMilli()
private fun stamp(value:String,zone:String)=DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.of(zone)).format(Instant.parse(value))
private fun sleepTimeRange(left: Long, right: Long, zone: String, full: Boolean): String {
  val from = Instant.ofEpochMilli(left).atZone(ZoneId.of(zone))
  val to = Instant.ofEpochMilli(right).atZone(ZoneId.of(zone))
  val pattern = if (full) "MM-dd HH:mm" else if (from.toLocalDate() == to.toLocalDate()) "HH:mm:ss" else "MM-dd HH:mm:ss"
  val formatter = DateTimeFormatter.ofPattern(pattern)
  return "${from.format(formatter)} — ${to.format(formatter)}"
}
private fun chartNumber(value:Double)=NumberFormat.getNumberInstance().apply{maximumFractionDigits=1}.format(value)
private fun fraction(value:Long,from:Long,to:Long)=if(to>from)((value-from).toDouble()/(to-from)).toFloat() else .5f

@Composable internal fun SleepRecordingChart(record:SleepRecording){
  val stages=record.intervals
  if(stages.isEmpty()){
    record.score?.let{Text("设备睡眠评分  $it / 100",style=MaterialTheme.typography.titleMedium,color=ShadowTone.Purple.ink)}
    return
  }
  val times = remember(stages) { stages.map { epoch(it.start) to epoch(it.end) } }
  var selected by rememberSaveable(record.start, stages.first().start) { mutableIntStateOf(0) }
  val index = selected.coerceIn(stages.indices)
  var zoomed by rememberSaveable(record.start, stages.first().start) { mutableStateOf(false) }
  val window = trendWindow(stages.size, index, zoomed)
  val full = window == stages.indices
  val left = if (full) minOf(record.start?.let(::epoch) ?: Long.MAX_VALUE, times.first().first) else times[window.first].first
  val right = remember(times, record.end, window) {
    maxOf(if (full) record.end?.let(::epoch) ?: Long.MIN_VALUE else Long.MIN_VALUE, window.maxOf { times[it].second })
  }
  val selectedStage=stages[index]
  val grid=MaterialTheme.colorScheme.outlineVariant
  val cursor=MaterialTheme.colorScheme.onSurface
  val labels=stageNames.values.toList()
  val colors = labels.associateWith { sleepBandTone(it).ink }
  val selectedLabel = stageNames.getValue(selectedStage.stage.wireValue)
  RecordingCard{
    if (record.localZoneFallback) DataCaption("记录时区缺失或无效，按设备时区 ${record.zone} 显示")
    Text(if (full) "整晚睡眠阶段" else "睡眠阶段详情",style=MaterialTheme.typography.titleLarge)
    record.score?.let{Text("设备睡眠评分  $it / 100",style=MaterialTheme.typography.labelLarge,color=ShadowTone.Purple.ink)}
    Text(sleepTimeRange(left, right, record.zone, full), style = MaterialTheme.typography.bodySmall)
    TrendZoomControl(window, stages.size, "时段") { zoomed = !zoomed }
    Row(Modifier.fillMaxWidth().height(158.dp),verticalAlignment=Alignment.CenterVertically){
      Column(Modifier.fillMaxHeight().padding(end=8.dp),verticalArrangement=Arrangement.SpaceAround){
        labels.forEach{Text(it,style=MaterialTheme.typography.labelSmall,color=colors.getValue(it))}
      }
      fun selectStage(x: Float, width: Int) {
        val time = left + ((right - left) * (x / width.coerceAtLeast(1)).coerceIn(0f, 1f)).toLong()
        val hit = window.firstOrNull { time >= times[it].first && (time < times[it].second || time == right && times[it].second == right) }
        if (hit != null) selected = hit
        else {
          val next = window.firstOrNull { times[it].first > time } ?: return
          if (next > window.first && times[next].first - times[next - 1].second <= 60_000L) {
            selected = if (time - times[next - 1].second <= times[next].first - time) next - 1 else next
          }
        }
      }
      Canvas(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 5.dp).semantics { contentDescription = "睡眠阶段时间图" }
        .pointerInput(times, left, right, window) {
          detectTapGestures { selectStage(it.x, size.width) }
        }.pointerInput(times, left, right, window) {
          detectHorizontalDragGestures(onDragStart = { selectStage(it.x, size.width) }) { change, _ ->
            change.consume()
            selectStage(change.position.x, size.width)
          }
        }){
        val band=size.height/4
        fun y(i:Int)=(labels.indexOf(stageNames[stages[i].stage.wireValue])+.5f)*band
        labels.indices.forEach{row->val y=(row+.5f)*band;drawLine(grid,Offset(0f,y),Offset(size.width,y))}
        val crowded = window.count() * 5.dp.toPx() > size.width
        for (i in window) {
          val (a, b) = times[i]
          val x=fraction(a,left,right)*size.width
          val end=fraction(b,left,right)*size.width
          val color=colors.getValue(stageNames.getValue(stages[i].stage.wireValue))
          if (!crowded && i > window.first && times[i - 1].second == a)
            drawLine(color.copy(alpha = .55f), Offset(x, y(i - 1)), Offset(x, y(i)), 1.dp.toPx())
          drawLine(color,Offset(x,y(i)),Offset(end,y(i)),7.dp.toPx())
        }
        val marker = fraction(times[index].first+(times[index].second-times[index].first)/2,left,right)*size.width
        drawLine(cursor.copy(alpha = .45f), Offset(marker, 0f), Offset(marker, size.height), 1.dp.toPx())
        drawCircle(cursor, 4.dp.toPx(), Offset(marker, y(index)))
      }
    }
    val from = stamp(selectedStage.start, record.zone)
    val to = stamp(selectedStage.end, record.zone)
    val reading = if (stages.size > TREND_ZOOM_THRESHOLD) "$selectedLabel\n$from\n至 $to" else "$selectedLabel  $from–$to"
    SampleSelector(index, stages.size, { selected = it }, reading, "时段", colors.getValue(selectedLabel))
  }
}

private data class SessionPoint(val at:Long,val x:Double,val y:Double)
private data class WorkoutBand(val center: SessionPoint, val low: Double, val high: Double, val afterGap: Boolean)

// Bound the number of marks in long sensor recordings. Break before pooling across a missing interval.
private fun workoutBands(points: List<SessionPoint>): List<WorkoutBand> = buildList {
  val origin = points.first().at
  val width = (points.last().at - origin) / 48 + 1
  var start = 0
  for (i in points.indices) {
    if (i < points.lastIndex && points[i + 1].at - points[i].at <= 300_000L &&
        (points[i + 1].at - origin) / width == (points[i].at - origin) / width) continue
    val segment = points.subList(start, i + 1)
    val middle = segment.first().at + (segment.last().at - segment.first().at) / 2
    val average = segment.sumOf { it.y } / segment.size
    add(WorkoutBand(SessionPoint(middle, middle.toDouble(), average), segment.minOf { it.y }, segment.maxOf { it.y },
      start > 0 && points[start].at - points[start - 1].at > 300_000L))
    start = i + 1
  }
}

private enum class WorkoutView(val title:String){Route("轨迹"),Heart("心率"),Speed("速度")}

private fun routePlot(record:WorkoutRecording):List<SessionPoint>{
  val points=record.route
  if(points.isEmpty())return emptyList()
  val latitude=points.map{it.latitude}.average()
  val longitudeScale=cos(Math.toRadians(latitude))
  var previous=points.first().longitude
  var east=0.0
  return points.map{
    east+=((it.longitude-previous+540)%360-180)*longitudeScale
    previous=it.longitude
    SessionPoint(epoch(it.at),east,it.latitude-latitude)
  }
}

@Composable internal fun WorkoutRecordingChart(record:WorkoutRecording){
  val views=remember(record){buildList{
    if(record.route.isNotEmpty())add(WorkoutView.Route)
    if(record.samples.any{it.heartRate!=null})add(WorkoutView.Heart)
    if(record.samples.any{it.speedMps!=null})add(WorkoutView.Speed)
  }}
  if(views.isEmpty())return
  var choice by rememberSaveable{mutableStateOf(views.first().name)}
  val view=views.firstOrNull{it.name==choice}?:views.first()
  val route=view==WorkoutView.Route
  val allPoints=remember(record,view){
    if(route)routePlot(record) else record.samples.mapNotNull{sample->
      val value=if(view==WorkoutView.Heart)sample.heartRate else sample.speedMps?.times(3.6)
      value?.let{val time=epoch(sample.at);SessionPoint(time,time.toDouble(),it)}
    }
  }
  var picked by rememberSaveable(view.name, allPoints.first().at, allPoints.size) { mutableIntStateOf(0) }
  val index = picked.coerceIn(allPoints.indices)
  val current = allPoints[index]
  var zoomed by rememberSaveable(view.name, allPoints.first().at, allPoints.size) { mutableStateOf(false) }
  val window = trendWindow(allPoints.size, index, zoomed && !route)
  val points = remember(allPoints, window) { allPoints.subList(window.first, window.last + 1) }
  val bounds = remember(points) { listOf(points.minOf { it.x }, points.maxOf { it.x }, points.minOf { it.y }, points.maxOf { it.y }) }
  val summary = remember(points, route) { if (route || points.size <= 100) emptyList() else workoutBands(points) }
  fun plot(point: SessionPoint, canvasWidth: Float, canvasHeight: Float, padding: Float): Offset {
    val width = (canvasWidth - padding * 2).coerceAtLeast(1f)
    val height = (canvasHeight - padding * 2).coerceAtLeast(1f)
    val dx = bounds[1] - bounds[0]
    val dy = bounds[3] - bounds[2]
    val scale = min(if (dx > 0) width / dx else Double.POSITIVE_INFINITY,
      if (dy > 0) height / dy else Double.POSITIVE_INFINITY).takeIf { it.isFinite() } ?: 1.0
    val x = (point.x - (bounds[0] + dx / 2)) * if (route) scale else if (dx > 0) width / dx else 0.0
    val y = (point.y - (bounds[2] + dy / 2)) * if (route) scale else if (dy > 0) height / dy else 0.0
    return Offset(canvasWidth / 2 + x.toFloat(), canvasHeight / 2 - y.toFloat())
  }
  fun select(offset: Offset, width: Float, height: Float, padding: Float) {
    picked = window.first + if (route) {
      points.indices.minBy { (plot(points[it], width, height, padding) - offset).getDistanceSquared() }
    } else {
      val fraction = ((offset.x - padding) / (width - 2 * padding).coerceAtLeast(1f)).coerceIn(0f, 1f)
      val target = bounds[0] + (bounds[1] - bounds[0]) * fraction
      val index = points.binarySearchBy(target) { it.x }
      if (index >= 0) index else {
        val next = -index - 1
        when {
          next == 0 -> 0
          next == points.size -> points.lastIndex
          target - points[next - 1].x <= points[next].x - target -> next - 1
          else -> next
        }
      }
    }
  }
  val color=when (view) {
    WorkoutView.Route -> ShadowTone.Green.ink
    WorkoutView.Heart -> ShadowTone.Pink.ink
    WorkoutView.Speed -> ShadowTone.Blue.ink
  }
  val grid=MaterialTheme.colorScheme.outlineVariant
  val unit=if(view==WorkoutView.Heart)"次/分" else "km/h"
  RecordingCard{
    if (record.localZoneFallback) DataCaption("记录时区缺失或无效，按设备时区 ${record.zone} 显示")
    Text("运动过程",style=MaterialTheme.typography.titleLarge)
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
      views.forEach{option->ShadowFilterChip(view==option,{choice=option.name},{Text(option.title)})}
    }
    val subtitle=if(route)"GPS 轨迹 · 北向上" else "${chartNumber(bounds[2])}–${chartNumber(bounds[3])} $unit"
    if (!route) TrendZoomControl(window, allPoints.size) { zoomed = !zoomed }
    Text(subtitle,style=MaterialTheme.typography.labelMedium,color=color)
    if (summary.isNotEmpty()) DataCaption("实线为分段均值，浅色为测量范围")
    Row(Modifier.fillMaxWidth()) {
      if (!route && bounds[3] != bounds[2]) {
        Column(Modifier.height(170.dp).widthIn(max = 70.dp), verticalArrangement = Arrangement.SpaceBetween) {
          for (tick in listOf(bounds[3], (bounds[2] + bounds[3]) / 2, bounds[2])) {
            Text(chartNumber(tick), style = MaterialTheme.typography.labelSmall, maxLines = 1)
          }
        }
      }
      Canvas(Modifier.weight(1f).height(170.dp).semantics { contentDescription = subtitle }
      .pointerInput(points, route, window) {
        detectTapGestures { select(it, size.width.toFloat(), size.height.toFloat(), 9.dp.toPx()) }
      }
      .pointerInput(points, route, window) {
        detectHorizontalDragGestures(
          onDragStart = { select(it, size.width.toFloat(), size.height.toFloat(), 9.dp.toPx()) },
          onHorizontalDrag = { change, _ ->
            change.consume()
            select(change.position, size.width.toFloat(), size.height.toFloat(), 9.dp.toPx())
          },
        )
      }) {
      val pad = 9.dp.toPx()
      val height = (size.height - pad * 2).coerceAtLeast(1f)
      fun position(point: SessionPoint) = plot(point, size.width, size.height, pad)
      if(!route)repeat(3){val y=pad+height*it/2;drawLine(grid,Offset(pad,y),Offset(size.width-pad,y))}
      if (summary.isNotEmpty()) {
        var previous: Offset? = null
        for (band in summary) {
          val pos = position(band.center)
          val top = position(band.center.copy(y = band.high))
          val bottom = position(band.center.copy(y = band.low))
          drawLine(color.copy(alpha = .3f), top, bottom, 3.dp.toPx(), StrokeCap.Round)
          if (previous != null && !band.afterGap) drawLine(color, previous, pos, 1.8.dp.toPx(), StrokeCap.Round)
          else drawCircle(color, 1.5.dp.toPx(), pos)
          previous = pos
        }
      } else {
        val crowded = points.size * 6.dp.toPx() > size.width
        val stroke = if (crowded && !route) 1.35.dp.toPx() else 2.dp.toPx()
        var previous = position(points.first())
        points.forEachIndexed { i, point ->
          val pos = position(point)
          val connected = i > 0 && point.at - points[i - 1].at <= 300_000L
          if (connected) drawLine(color, previous, pos, stroke, StrokeCap.Round)
          val isolated = !connected && (i == points.lastIndex || points[i + 1].at - point.at > 300_000L)
          if (!crowded || isolated) drawCircle(color, 1.5.dp.toPx(), pos)
          previous = pos
        }
      }
      val pos=position(current)
      if(!route)drawLine(grid,Offset(pos.x,pad),Offset(pos.x,size.height-pad))
      drawCircle(color,5.dp.toPx(),pos)
      }
    }
    val value=if(route)"轨迹点" else "${chartNumber(current.y)} $unit"
    if (!route) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
      val first = points.first().at
      val last = points.last().at
      val ticks = if (last - first >= 120_000L) listOf(first, first + (last - first) / 2, last) else listOf(first, last)
      for (time in ticks.distinct()) DataCaption(stamp(Instant.ofEpochMilli(time).toString(), record.zone))
    }
    val time = stamp(Instant.ofEpochMilli(current.at).toString(), record.zone)
    SampleSelector(index, allPoints.size, { picked = it }, "$time · $value", "采样点", color,
      narrowLabel = "$time\n$value", widthHint = if (route) null else "00:00:00 · 100.0 $unit")
  }
}

@Composable private fun SampleSelector(
  index: Int, count: Int, onSelect: (Int) -> Unit, label: String, kind: String, color: Color,
  narrowLabel: String = label, widthHint: String? = null,
) {
  if (count > TREND_ZOOM_THRESHOLD) {
    TrendNavigator(kind, index > 0, index < count - 1, { onSelect(index + it) }) {
      val style = MaterialTheme.typography.bodyLarge
      val measurer = rememberTextMeasurer()
      BoxWithConstraints {
        // Keep the slider still when moving between whole numbers and fractional readings.
        val wrap = widthHint != null && measurer.measure(widthHint, style, softWrap = false).size.width > constraints.maxWidth
        Text(if (wrap) narrowLabel else label, style = style, color = color, textAlign = TextAlign.Center)
      }
    }
  } else Text(label, style = MaterialTheme.typography.titleMedium, color = color)
  if (count > 1) Slider(
    state = rememberLifeSlider(index.toFloat(), 0f..(count - 1).toFloat()),
    onValueChange = { onSelect(it.roundToInt().coerceIn(0, count - 1)) },
    colors = SliderDefaults.colors(thumbColor = color, activeTrackColor = color),
    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "查看$kind" },
  )
}
