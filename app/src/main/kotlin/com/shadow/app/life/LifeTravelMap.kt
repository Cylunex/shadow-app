package com.shadow.app.life

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.*

internal data class TravelPoint(val lat: Double,val lon: Double)
internal fun travelPoint(lat: String?,lon: String?): TravelPoint? {
    val y = lat?.toDoubleOrNull() ?: return null; val x = lon?.toDoubleOrNull() ?: return null
    return if (y in -90.0..90.0 && x in -180.0..180.0) TravelPoint(y,x) else null
}
private fun JSONObject.point() = travelPoint(travelText("latitude"),travelText("longitude"))
internal data class TravelPin(val kind: String,val id: String,val title: String,val point: TravelPoint,val parent: String?)
internal data class TravelLayer(val pins: List<TravelPin>,val tracks: List<List<TravelPoint>>,val plans: List<List<TravelPoint>>)
private val optionalStop=Regex("备选|可选|候选|弹性|视情况|如果有时间|自由活动")
internal fun travelLayer(data: TravelData): TravelLayer {
    val selected = data.target
    val row = selected.kind?.let { data.exact(it,requireNotNull(selected.id)) }
    val dayPlans = if (selected.kind == "day_plan") listOf(requireNotNull(row)) else data.rows("day_plans")
    val places = data.rows("places").associateBy { it.getString("id") }.toMutableMap()
    if (selected.kind == "place") places[requireNotNull(selected.id)] = requireNotNull(row)
    val needed = when (selected.kind) {
        "travel_map" -> requireNotNull(row).travelRows("items").map { it.getString("place_id") }.toSet()
        "place" -> setOf(requireNotNull(selected.id))
        "day_plan" -> dayPlans.flatMap { it.travelRows("items") }.mapNotNull { it.travelText("place_id") }.toSet()
        else -> if (selected.tripId == null) places.keys else dayPlans.flatMap { it.travelRows("items") }.mapNotNull { it.travelText("place_id") }.toSet()
    }
    val showVisits = selected.kind == null || selected.kind == "visit"
    val pins = needed.mapNotNull { id -> places[id]?.let { p -> p.point()?.let { TravelPin("place",p.getString("id"),p.getString("name"),it,null) } } } +
        (if (showVisits) data.rows("visits").filter { selected.kind == null || selected.id == it.getString("id") } else emptyList()).mapNotNull { p ->
            p.point()?.let { TravelPin("visit",p.getString("id"),p.getString("place_name"),it,p.travelText("trip_id")) }
        }
    val tracks = when (selected.kind) {
        "track" -> listOf(requireNotNull(row))
        null -> data.rows("tracks")
        else -> emptyList()
    }.flatMap { track ->
        val points = track.getJSONArray("points")
        val stride = ((points.length()+1999)/2000).coerceAtLeast(1)
        val parts = mutableListOf<MutableList<TravelPoint>>()
        for (i in 0 until points.length()) {
            val point = points.getJSONObject(i)
            if (parts.isEmpty() || point.optBoolean("segment_start")) parts.add(mutableListOf())
            if (parts.last().isEmpty() || i % stride == 0 || i == points.length()-1 || points.optJSONObject(i+1)?.optBoolean("segment_start")==true)
                point.point()?.let { parts.last().add(it) }
        }
        parts
    }
    // Leave a gap at unlocated stops. A planned connection is not a measured or routed road.
    val plans = mutableListOf<List<TravelPoint>>()
    if (selected.kind == null || selected.kind == "day_plan") for (day in dayPlans) {
        var segment=mutableListOf<TravelPoint>()
        for (stop in day.travelRows("items")) {
            val optional=optionalStop.containsMatchIn(stop.getString("title")+" "+stop.travelText("note").orEmpty())
            val point = stop.travelText("place_id")?.let { places[it] }?.point()
            if (point==null || optional) { if(segment.size>1) plans+=segment;segment=mutableListOf() } else segment+=point
        }
        if(segment.size>1)plans+=segment
    }
    return TravelLayer(pins,tracks,plans)
}
private fun worldX(lon: Double) = (lon+180.0)/360.0
private fun worldY(lat: Double) = (1.0-asinh(tan(Math.toRadians(lat.coerceIn(-85.05112878,85.05112878))))/Math.PI)/2.0
private fun wrap(value: Double) = value-floor(value)

internal enum class TravelDrag { Undecided, Page, Map }

internal fun travelDrag(expanded: Boolean, fingers: Int, dx: Float, dy: Float, slop: Float): TravelDrag = when {
    fingers > 1 -> TravelDrag.Map
    hypot(dx, dy) <= slop -> TravelDrag.Undecided
    !expanded && abs(dy) > abs(dx) -> TravelDrag.Page
    else -> TravelDrag.Map
}

// The service stores GPS coordinates. Reverse the SDK's forward projection before saving a pin.
internal fun travelGpsPoint(projected: TravelPoint, project: (TravelPoint) -> TravelPoint): TravelPoint? {
    var guess = projected
    repeat(8) {
        val mapped = project(guess)
        val latError = projected.lat - mapped.lat
        val lonError = wrap((projected.lon - mapped.lon) / 360.0 + .5) * 360.0 - 180.0
        if (abs(latError) < .000001 && abs(lonError) < .000001) return guess
        guess = TravelPoint((guess.lat + latError).coerceIn(-90.0, 90.0), wrap(worldX(guess.lon + lonError)) * 360.0 - 180.0)
    }
    return null
}

internal data class TravelCamera(val x: Double,val y: Double,val span: Double) {
    fun delta(lon: Double) = wrap(worldX(lon)-x+0.5)-0.5
    fun coordinate(px: Double,py: Double,w: Double,h: Double): TravelPoint {
        val scale=min(w,h)/span
        return TravelPoint(Math.toDegrees(atan(sinh(Math.PI*(1-2*(y+(py-h/2)/scale).coerceIn(0.0,1.0))))),
            wrap(x+(px-w/2)/scale)*360.0-180.0)
    }
    fun moved(centroid: Offset, pan: Offset, zoom: Float, width: Int, height: Int): TravelCamera {
        val edge = min(width, height).coerceAtLeast(1)
        val scale = edge / span
        val nextSpan = (span / zoom).coerceIn(.000005, 1.5)
        val nextScale = edge / nextSpan
        val dx = centroid.x - width / 2.0
        val dy = centroid.y - height / 2.0
        return TravelCamera(
            wrap(x + dx / scale - (dx + pan.x) / nextScale),
            (y + dy / scale - (dy + pan.y) / nextScale).coerceIn(0.0, 1.0),
            nextSpan,
        )
    }
    companion object {
        fun fit(points: List<TravelPoint>): TravelCamera {
            if (points.isEmpty()) return TravelCamera(.5,.45,1.0)
            val xs=points.map { worldX(it.lon) }.sorted()
            val i=xs.indices.maxBy { (if(it==xs.lastIndex)xs[0]+1 else xs[it+1])-xs[it] }
            val start=xs[(i+1)%xs.size]
            val width=if(xs.size==1)0.0 else wrap(xs[i]-start)
            val lo=points.minOf { worldY(it.lat) };val hi=points.maxOf { worldY(it.lat) }
            return TravelCamera(wrap(start+width/2),(lo+hi)/2,(max(width,hi-lo)*1.35).coerceIn(.001,1.0))
        }
    }
}
internal class TravelOfflineMapState(fit: TravelCamera) {
    var fit = fit
    var camera by mutableStateOf(fit)
    var selectedKey by mutableStateOf<String?>(null)
    var focusSequence = 0
    var rings by mutableStateOf(emptyList<List<TravelPoint>>())
}

@Composable internal fun rememberTravelOfflineMap(layer: TravelLayer, day: String? = null, loadLand: Boolean = true): TravelOfflineMapState {
    val context = LocalContext.current
    val fit = remember(layer) { TravelCamera.fit(layer.pins.map { it.point } + layer.plans.flatten() + layer.tracks.flatten()) }
    val saver = listSaver<TravelOfflineMapState, Any>(
        save = { listOf(it.camera.x, it.camera.y, it.camera.span, it.selectedKey.orEmpty(), it.focusSequence) },
        restore = {
            TravelOfflineMapState(fit).apply {
                camera = TravelCamera(it[0] as Double, it[1] as Double, it[2] as Double)
                selectedKey = (it[3] as String).ifEmpty { null }
                focusSequence = it.getOrNull(4) as? Int ?: 0
            }
        },
    )
    val state = rememberSaveable(day, saver = saver) { TravelOfflineMapState(fit) }
    val rings by produceState<List<List<TravelPoint>>>(emptyList(), context, loadLand) {
        if (!loadLand || value.isNotEmpty()) return@produceState
        value = withContext(Dispatchers.IO) {
            context.assets.open("life-travel-land.json").bufferedReader().use {
                val raw = JSONObject(it.readText()).getJSONArray("rings")
                List(raw.length()) { index ->
                    val ring = raw.getJSONArray(index)
                    List(ring.length()) { position ->
                        val point = ring.getJSONArray(position)
                        TravelPoint(point.getDouble(1), point.getDouble(0))
                    }
                }
            }
        }
    }
    SideEffect {
        state.fit = fit
        state.rings = rings
    }
    return state
}

@Composable internal fun TravelOfflineMap(
    state: TravelOfflineMapState, layer: TravelLayer, onPin: (TravelPin) -> Unit,
    onPoint: ((TravelPoint) -> Unit)?, height: Dp, expanded: Boolean,
) {
    fun pinKey(pin: TravelPin) = "${pin.kind}/${pin.id}"
    val selected = layer.pins.firstOrNull { pinKey(it) == state.selectedKey }
    val latestLayer by rememberUpdatedState(layer)
    val latestPin by rememberUpdatedState(onPin)
    val latestPoint by rememberUpdatedState(onPoint)
    val dark = MaterialTheme.colorScheme.surface.luminance() < .4f
    val sea = Color(if (dark) 0xFF202F35 else 0xFFC1E1E6)
    val terrain = Color(if (dark) 0xFF33392F else 0xFFE5EBD9)
    val coast = Color(if (dark) 0xFF697C68 else 0xFF9DB6A5)
    val planned = Color(if (dark) 0xFFCDB0DF else 0xFF6A526E)
    val track = Color(if (dark) 0xFF86D4D7 else 0xFF00777E)
    val visited = Color(if (dark) 0xFF99D3B1 else 0xFF266E48)
    val saved = Color(if (dark) 0xFFF0AF92 else 0xFF8E472F)
    val pinEdge = if (dark) MaterialTheme.colorScheme.background else Color.White
    val highlight = MaterialTheme.colorScheme.primary
    Column {
        Canvas(Modifier.fillMaxWidth().height(height).clip(MaterialTheme.shapes.large).semantics {
            contentDescription = "旅行地图，可缩放、移动和选择地点"
            selected?.let { stateDescription = "已选中 ${it.title}" }
        }.pointerInput(state, expanded) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                var decision = TravelDrag.Undecided
                var movement = Offset.Zero
                do {
                    val event = awaitPointerEvent()
                    if (event.changes.any { it.isConsumed && it.position != it.previousPosition }) break
                    val pan = event.calculatePan()
                    if (decision == TravelDrag.Undecided) {
                        movement += pan
                        decision = travelDrag(expanded, event.changes.count { it.pressed }, movement.x, movement.y,
                            viewConfiguration.touchSlop)
                    }
                    if (decision == TravelDrag.Page) break
                    if (decision == TravelDrag.Map) {
                        val centroid = event.calculateCentroid(useCurrent = false)
                        val zoom = event.calculateZoom()
                        if (centroid != Offset.Unspecified && (pan != Offset.Zero || zoom != 1f)) {
                            state.camera = state.camera.moved(centroid, pan, zoom, size.width, size.height)
                        }
                        event.changes.filter { it.position != it.previousPosition || it.pressed && !it.previousPressed }
                            .forEach { it.consume() }
                    }
                } while (event.changes.any { it.pressed })
                }
            }.pointerInput(state) {
                detectTapGestures(onTap={tap ->
                    val c=state.camera;val scale=min(size.width,size.height)/c.span
                    fun distance(pin: TravelPin) = hypot(c.delta(pin.point.lon)*scale+size.width/2-tap.x,
                        (worldY(pin.point.lat)-c.y)*scale+size.height/2-tap.y)
                    state.selectedKey = latestLayer.pins.minByOrNull(::distance)?.takeIf { distance(it) < 26.dp.toPx() }?.let(::pinKey)
                },onLongPress={tap->latestPoint?.invoke(state.camera.coordinate(tap.x.toDouble(),tap.y.toDouble(),size.width.toDouble(),size.height.toDouble()))})
            }) {
            drawRect(sea)
            val camera = state.camera
            val scale=min(size.width,size.height)/camera.span
            fun point(p:TravelPoint)=Offset((size.width/2+camera.delta(p.lon)*scale).toFloat(),(size.height/2+(worldY(p.lat)-camera.y)*scale).toFloat())
            // Keep land rings continuous across the antimeridian; wrap copies into the viewport.
            val land=Path().apply { fillType=PathFillType.EvenOdd }
            for (ring in state.rings) {
                val minX=(worldX(ring.minOf { it.lon })-camera.x)*scale+size.width/2
                val maxX=(worldX(ring.maxOf { it.lon })-camera.x)*scale+size.width/2
                val worldCopies=ceil((size.width/scale+1)/2).toInt()
                for(copy in -worldCopies..worldCopies) {
                    val dx=copy*scale
                    if(minX+dx>size.width||maxX+dx<0)continue
                    ring.forEachIndexed { i,p ->
                        val x=((worldX(p.lon)-camera.x)*scale+size.width/2+dx).toFloat()
                        val y=((worldY(p.lat)-camera.y)*scale+size.height/2).toFloat()
                        if(i==0)land.moveTo(x,y) else land.lineTo(x,y)
                    };land.close()
                }
            }
            drawPath(land, terrain);drawPath(land, coast, style = Stroke(1.dp.toPx()))
            fun lines(lines:List<List<TravelPoint>>,color:Color,dashed:Boolean){
                for(line in lines) for(i in 1 until line.size) {
                    val a=point(line[i-1]);val b=point(line[i])
                    if(abs(a.x-b.x)<scale/2)drawLine(color,a,b,2.dp.toPx(),pathEffect=if(dashed)androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(8f,6f)) else null)
                }
            }
            lines(layer.plans, planned, true); lines(layer.tracks, track, false)
            for(pin in layer.pins){val p=point(pin.point);drawCircle(pinEdge,7.dp.toPx(),p);drawCircle(if(pin.kind=="visit") visited else saved,5.dp.toPx(),p)}
            selected?.let { pin ->
                val p = point(pin.point)
                drawCircle(highlight, 13.dp.toPx(), p)
                drawCircle(pinEdge, 9.dp.toPx(), p)
                drawCircle(if (pin.kind == "visit") visited else saved, 6.dp.toPx(), p)
            }
        }
        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
            TextButton(onClick={ state.camera = state.camera.copy(span = (state.camera.span / 2).coerceAtLeast(.000005)) }){Text("放大")}
            TextButton(onClick={ state.camera = state.camera.copy(span = (state.camera.span * 2).coerceAtMost(1.5)) }){Text("缩小")}
            TextButton(onClick={ state.camera = state.fit; state.selectedKey = null }){Text("全览")}
        }
        Text("Natural Earth 陆地轮廓 · 实线为轨迹，虚线为计划停留顺序",style=MaterialTheme.typography.bodySmall)
        if(onPoint!=null)Text("长按地图收藏该坐标。",style=MaterialTheme.typography.bodySmall)
        selected?.let { pin->TextButton(onClick={ latestPin(pin) }){Text("查看 · ${pin.title}")} }
    }
}
