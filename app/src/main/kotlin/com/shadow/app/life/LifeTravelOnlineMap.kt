package com.shadow.app.life

import com.shadow.app.ShadowFilterChip

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.Dp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.amap.api.maps.AMap
import com.amap.api.maps.CoordinateConverter
import com.amap.api.maps.MapsInitializer
import com.amap.api.maps.TextureMapView
import com.amap.api.maps.CameraUpdateFactory as ACamera
import com.amap.api.maps.model.LatLng as APoint
import com.amap.api.maps.model.LatLngBounds as ABounds
import com.amap.api.maps.model.MarkerOptions as APin
import com.amap.api.maps.model.PolylineOptions as ALine
import com.google.android.gms.maps.CameraUpdateFactory as GCamera
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.MapView
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.LatLngBounds
import com.google.android.gms.maps.model.MarkerOptions
import com.google.android.gms.maps.model.PolylineOptions
import com.shadow.life.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

internal enum class TravelProvider(val label:String){Offline("离线地图"),Google("Google 地图"),Amap("高德地图")}
internal fun travelProviders(online:Boolean,google:String,amap:String)=buildList{
    add(TravelProvider.Offline)
    if(online&&google.isNotBlank())add(TravelProvider.Google)
    if(online&&amap.isNotBlank())add(TravelProvider.Amap)
}
internal fun travelFilter(layer:TravelLayer,places:Boolean,visits:Boolean,tracks:Boolean,stops:Boolean)=TravelLayer(
    layer.pins.filter{if(it.kind=="visit")visits else places},if(tracks)layer.tracks else emptyList(),if(stops)layer.plans else emptyList()
)
private data class TravelViewport(val day: String?, val focusSequence: Int)
private data class SavedTravelCamera<T>(val viewport: TravelViewport, val camera: T)

private class TravelMapMemory {
    var roads by mutableStateOf(emptyList<TravelRoad>())
    var roadIndex by mutableIntStateOf(0)
    var section by mutableIntStateOf(0)
    var request by mutableIntStateOf(0)
    var cached: Pair<List<TravelPoint>, Int>? = null
    var googleCamera: SavedTravelCamera<com.google.android.gms.maps.model.CameraPosition>? = null
    var amapCamera: SavedTravelCamera<com.amap.api.maps.model.CameraPosition>? = null
}

@Composable internal fun LifeTravelMap(
    layer: TravelLayer, onPin: (TravelPin) -> Unit, onPoint: ((TravelPoint) -> Unit)?, online: Boolean = true,
    day: String? = null, focus: TravelPin? = null, focusSequence: Int = 0,
) {
    val context = LocalContext.current
    val memory = remember { TravelMapMemory() }
    val viewport = TravelViewport(day, focusSequence)
    val providers = travelProviders(online, BuildConfig.GOOGLE_MAPS_API_KEY, BuildConfig.AMAP_MAPS_API_KEY)
    val mapPreferences = remember(context) { context.getSharedPreferences("shadow_travel", Context.MODE_PRIVATE) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var choice by rememberSaveable {
        mutableStateOf(mapPreferences.getString("preferred_map_provider", null) ?: TravelProvider.Offline.name)
    }
    val provider = providers.firstOrNull {
        it.name == choice && (it != TravelProvider.Amap || mapPreferences.getBoolean("amap_consent_v1", false))
    } ?: TravelProvider.Offline
    var satellite by rememberSaveable { mutableStateOf(false) }
    var places by rememberSaveable { mutableStateOf(true) }
    var visits by rememberSaveable { mutableStateOf(true) }
    var tracks by rememberSaveable { mutableStateOf(true) }
    var plans by rememberSaveable { mutableStateOf(true) }
    var split by rememberSaveable { mutableStateOf(false) }
    var issue by remember { mutableStateOf<String?>(null) }
    var consent by remember { mutableStateOf(false) }
    var loadingRoute by remember { mutableStateOf(false) }
    val filtered = remember(layer, places, visits, tracks, plans, focus) {
        val visible = travelFilter(layer, places, visits, tracks, plans)
        if (focus != null && focus !in visible.pins) visible.copy(pins = visible.pins + focus) else visible
    }
    val offlineState = rememberTravelOfflineMap(filtered, day, loadLand = provider == TravelProvider.Offline)
    LaunchedEffect(offlineState, focusSequence) {
        if (offlineState.focusSequence != focusSequence) {
            offlineState.camera = TravelCamera.fit(focus?.let { listOf(it.point) } ?: fittingPoints(filtered))
            offlineState.selectedKey = focus?.let { "${it.kind}/${it.id}" }
            offlineState.focusSequence = focusSequence
        }
    }
    val route = memory.roads.getOrNull(memory.roadIndex)
    val selectPin: (TravelPin) -> Unit = { pin -> offlineState.selectedKey = "${pin.kind}/${pin.id}" }
    var loaded by remember(provider) { mutableStateOf(false) }
    val unavailable = { issue = "${provider.label}暂时不可用，已返回离线地图。"; choice = TravelProvider.Offline.name }
    fun chooseProvider(name: String) {
        choice = name
        issue = null
        mapPreferences.edit { putString("preferred_map_provider", name) }
    }
    val onlineView = when (provider) {
        TravelProvider.Offline -> null
        TravelProvider.Google -> rememberGoogleTravelMap(memory, viewport, focus, filtered, satellite, route, selectPin, onPoint, { loaded = true }, unavailable)
        TravelProvider.Amap -> rememberAmapTravelMap(memory, viewport, focus, filtered, satellite, selectPin, onPoint, { loaded = true }, unavailable,
            onInvalidCoordinate = { issue = "无法核对这个坐标，请换一个位置长按。" })
    }
    LaunchedEffect(provider, loaded) {
        if (provider != TravelProvider.Offline && !loaded) {
            delay(12_000)
            unavailable()
        }
    }
    val sections = remember(filtered.plans, split) {
        if (split) filtered.plans.flatMap { it.zipWithNext { a, b -> listOf(a, b) } } else roadSections(filtered.plans)
    }
    fun selectSection(index: Int) {
        memory.section = index
        memory.request = 0
        memory.roads = emptyList()
    }
    LaunchedEffect(sections) {
        selectSection(0)
        memory.cached = null
    }
    val currentSection = sections.getOrNull(memory.section)
    LaunchedEffect(provider, loaded, currentSection, memory.request) {
        loadingRoute = false
        if (provider != TravelProvider.Google || !loaded || currentSection == null) return@LaunchedEffect
        val request = memory.request
        if (memory.cached == (currentSection to request) && memory.roads.isNotEmpty()) return@LaunchedEffect
        memory.roads = emptyList()
        memory.roadIndex = 0
        if (request > 0) {
            loadingRoute = true
            issue = null
            try {
                memory.roads = requestTravelRoad(context, currentSection, BuildConfig.GOOGLE_MAPS_API_KEY)
                memory.cached = currentSection to request
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { issue = "未取得驾车路线，仍显示原计划连线。" }
            finally { loadingRoute = false }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable fun Content(height: Dp, fullScreen: Boolean) {
        Column {
            if (providers.size > 1) TravelTabs(providers.associate { it.name to it.label }, provider.name) { selected ->
                val needsConsent = selected == TravelProvider.Amap.name &&
                    !mapPreferences.getBoolean("amap_consent_v1", false)
                consent = needsConsent
                if (!needsConsent) chooseProvider(selected)
            }
            if (consent) {
                Text("开启高德底图会启动高德地图 SDK，加载当前视野的地图。")
                FlowRow {
                    TravelButton("高德隐私政策") {
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, "https://lbs.amap.com/pages/privacy/".toUri()))
                        } catch (_: android.content.ActivityNotFoundException) {
                            issue = "未找到可打开隐私政策的浏览器。"
                        } catch (_: SecurityException) {
                            issue = "系统不允许打开浏览器。"
                        }
                    }
                    TravelButton("同意并打开") {
                        mapPreferences.edit { putBoolean("amap_consent_v1", true) }
                        consent = false
                        chooseProvider(TravelProvider.Amap.name)
                    }
                    TravelButton("取消") { consent = false }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (layer.pins.any { it.kind == "place" }) ShadowFilterChip(places, { places = !places }, { Text("收藏地点") })
                if (layer.pins.any { it.kind == "visit" }) ShadowFilterChip(visits, { visits = !visits }, { Text("实际到访") })
                if (layer.tracks.isNotEmpty()) ShadowFilterChip(tracks, { tracks = !tracks }, { Text("实测轨迹") })
                if (layer.plans.isNotEmpty()) ShadowFilterChip(plans, { plans = !plans }, { Text("计划路线") })
                if (provider != TravelProvider.Offline) ShadowFilterChip(satellite, { satellite = !satellite }, { Text("卫星影像") })
            }
            issue?.let { Text(it) }
            if (provider == TravelProvider.Offline) {
                TravelOfflineMap(offlineState, filtered, onPin, onPoint, height, fullScreen)
            } else {
                onlineView?.let { view ->
                    AndroidView(factory = { TravelMapFrame(it) }, modifier = Modifier.fillMaxWidth().height(height),
                        update = { it.mount(view, fullScreen) }, onRelease = { it.removeAllViews() })
                }
                if (!loaded) Text("正在加载${provider.label}")
                filtered.pins.firstOrNull { "${it.kind}/${it.id}" == offlineState.selectedKey }?.let { pin ->
                    TextButton(onClick = { onPin(pin) }) { Text("查看 · ${pin.title}") }
                }
                if (onPoint != null && loaded) Text("长按地图收藏该坐标。", style = MaterialTheme.typography.bodySmall)
                if (provider == TravelProvider.Google && loaded && sections.isNotEmpty()) {
                    if (filtered.plans.any { it.size > 2 }) ShadowFilterChip(split, { selectSection(0); split = !split },
                        label = { Text("逐站比较备选路线") })
                    if (sections.size > 1) Row {
                        TextButton(onClick = { selectSection(memory.section - 1) }, enabled = memory.section > 0) { Text("上一段") }
                        Text("${memory.section + 1} / ${sections.size}")
                        TextButton(onClick = { selectSection(memory.section + 1) }, enabled = memory.section < sections.lastIndex) { Text("下一段") }
                    }
                    Text("计划连线仅表示停留顺序。")
                    OutlinedButton(onClick = { memory.request++ }, enabled = !loadingRoute) {
                        Text(if (loadingRoute) "正在获取路线" else "用 Google 计算本段驾车路线")
                    }
                    if (memory.roads.size > 1) TravelTabs(memory.roads.indices.associate {
                        it.toString() to if (it == 0) "推荐路线" else "备选 $it"
                    }, memory.roadIndex.toString()) { memory.roadIndex = it.toInt() }
                    route?.let { Text("驾车 · %.1f 公里 · 约 %d 分钟".format(it.meters / 1000.0, (it.seconds + 30) / 60)) }
                }
            }
        }
    }

    if (expanded) Dialog(onDismissRequest = { expanded = false }, properties = DialogProperties(
        usePlatformDefaultWidth = false, securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn,
    )) {
        Surface(Modifier.fillMaxSize()) {
            BoxWithConstraints(Modifier.safeDrawingPadding()) {
                val height = (maxHeight * .73f).coerceAtLeast(180.dp)
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    TravelButton("收起地图") { expanded = false }
                    Content(height, fullScreen = true)
                }
            }
        }
    }
    Column {
        TravelButton("展开地图") { expanded = true }
        if (expanded) Spacer(Modifier.height(290.dp))
        else Content(290.dp, fullScreen = false)
    }
}

internal class TravelMapFrame(context: Context) : FrameLayout(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var expanded = false
    private var downX = 0f
    private var downY = 0f
    private var drag = TravelDrag.Undecided

    fun mount(view: View, fullScreen: Boolean) {
        expanded = fullScreen
        if (view.parent === this) return
        (view.parent as? ViewGroup)?.removeView(view)
        removeAllViews()
        addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        if (!disallowIntercept || drag == TravelDrag.Map) super.requestDisallowInterceptTouchEvent(disallowIntercept)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                drag = if (expanded) TravelDrag.Map else TravelDrag.Undecided
                parent?.requestDisallowInterceptTouchEvent(expanded)
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_MOVE -> if (drag == TravelDrag.Undecided) {
                drag = travelDrag(expanded, event.pointerCount, event.x - downX, event.y - downY, slop)
                if (drag == TravelDrag.Map) parent?.requestDisallowInterceptTouchEvent(true)
                if (drag == TravelDrag.Page) {
                    val cancel = MotionEvent.obtain(event)
                    try {
                        cancel.action = MotionEvent.ACTION_CANCEL
                        super.dispatchTouchEvent(cancel)
                    } finally { cancel.recycle() }
                }
            }
        }
        val handled = drag != TravelDrag.Page && super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            parent?.requestDisallowInterceptTouchEvent(false)
        }
        return handled
    }
}
@Composable private fun TravelMapLifecycle(view:View,resume:()->Unit,pause:()->Unit,destroy:()->Unit){
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle,view){
        var resumed=false
        val observer=LifecycleEventObserver{_,event->when(event){
            Lifecycle.Event.ON_RESUME->if(!resumed){resume();resumed=true}
            Lifecycle.Event.ON_PAUSE->if(resumed){pause();resumed=false}
            else->Unit
        }}
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer);if(resumed)pause();destroy()}
    }
}
private fun fittingPoints(layer:TravelLayer)=layer.pins.map{it.point}+layer.tracks.flatten()+layer.plans.flatten()
@Composable private fun rememberGoogleTravelMap(memory:TravelMapMemory,viewport:TravelViewport,focus:TravelPin?,layer:TravelLayer,satellite:Boolean,route:TravelRoad?,pin:(TravelPin)->Unit,point:((TravelPoint)->Unit)?,
    loaded:()->Unit,failed:()->Unit): View? {
    val ctx=LocalContext.current
    val view=remember { runCatching{MapView(ctx).apply{onCreate(Bundle())}}.getOrNull() }
    if(view==null){LaunchedEffect(Unit){failed()};return null}
    var map by remember { mutableStateOf<GoogleMap?>(null) }
    var fitted by remember(map) { mutableStateOf<TravelViewport?>(null) }
    val saveCamera by rememberUpdatedState<() -> Unit> {
        fitted?.let { scope ->
            runCatching { map?.cameraPosition }.getOrNull()?.let { memory.googleCamera = SavedTravelCamera(scope, it) }
        }
    }
    TravelMapLifecycle(view, view::onResume, view::onPause) { saveCamera(); view.onDestroy() }
    val onPin by rememberUpdatedState(pin);val onPoint by rememberUpdatedState(point)
    val onLoaded by rememberUpdatedState(loaded)
    DisposableEffect(view){var active=true
        view.getMapAsync{if(active){map=it;it.setOnMapLoadedCallback{if(active)onLoaded()}}}
        onDispose{active=false}
    }
    LaunchedEffect(map,layer,satellite,route,viewport){
        val m=map?:return@LaunchedEffect
        try{
            fun coord(p:TravelPoint)=LatLng(p.lat,p.lon)
            m.mapType=if(satellite)GoogleMap.MAP_TYPE_SATELLITE else GoogleMap.MAP_TYPE_NORMAL
            m.uiSettings.isZoomControlsEnabled=true;m.uiSettings.isScrollGesturesEnabled=true;m.uiSettings.isZoomGesturesEnabled=true
            m.clear()
            for (p in layer.pins) {
                m.addMarker(MarkerOptions().position(coord(p.point)).title(p.title))?.let { marker ->
                    marker.tag = p
                    if (p == focus && fitted != viewport) marker.showInfoWindow()
                }
            }
            fun draw(lines:List<List<TravelPoint>>,color:Int,width:Float){for(line in lines)if(line.size>1)m.addPolyline(PolylineOptions().addAll(line.map(::coord)).color(color).width(width))}
            draw(layer.plans,0xff906fa1.toInt(),4f);draw(layer.tracks,0xff00777e.toInt(),6f)
            if(route!=null)draw(listOf(route.points),0xff2a5bd5.toInt(),8f)
            m.setOnMarkerClickListener{marker->(marker.tag as? TravelPin)?.let(onPin);true}
            m.setOnMapLongClickListener{p->onPoint?.invoke(TravelPoint(p.latitude,p.longitude))}
            if (fitted != viewport) {
                val saved = memory.googleCamera?.takeIf { fitted == null && it.viewport == viewport }?.camera
                val points = focus?.let { listOf(it.point) } ?: fittingPoints(layer).distinct()
                val camera = when {
                    saved != null -> GCamera.newCameraPosition(saved)
                    points.isEmpty() -> null
                    points.size == 1 -> GCamera.newLatLngZoom(coord(points.first()), 14f)
                    else -> {
                        val bounds = LatLngBounds.builder()
                        points.forEach { bounds.include(coord(it)) }
                        GCamera.newLatLngBounds(bounds.build(), view.width.coerceAtLeast(240), view.height.coerceAtLeast(200), 32)
                    }
                }
                if (camera != null) {
                    m.moveCamera(camera)
                    fitted = viewport
                }
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: RuntimeException) { failed() }
    }
    return view
}

@Composable private fun rememberAmapTravelMap(
    memory: TravelMapMemory, viewport: TravelViewport, focus: TravelPin?, layer: TravelLayer, satellite: Boolean, onPin: (TravelPin) -> Unit,
    onPoint: ((TravelPoint) -> Unit)?, loaded: () -> Unit, failed: () -> Unit, onInvalidCoordinate: () -> Unit,
): View? {
    val ctx=LocalContext.current
    val view=remember{
        runCatching{
            MapsInitializer.updatePrivacyShow(ctx.applicationContext,true,true);MapsInitializer.updatePrivacyAgree(ctx.applicationContext,true)
            TextureMapView(ctx).apply{onCreate(Bundle())}
        }.getOrNull()
    }
    if(view==null){LaunchedEffect(Unit){failed()};return null}
    var fitted by remember(view) { mutableStateOf<TravelViewport?>(null) }
    TravelMapLifecycle(view, view::onResume, view::onPause) {
        fitted?.let { scope ->
            runCatching { view.map?.cameraPosition }.getOrNull()?.let { memory.amapCamera = SavedTravelCamera(scope, it) }
        }
        view.onDestroy()
    }
    val click by rememberUpdatedState(onPin)
    val pick by rememberUpdatedState(onPoint)
    val reportInvalid by rememberUpdatedState(onInvalidCoordinate)
    val onLoaded by rememberUpdatedState(loaded)
    DisposableEffect(view) {
        var active = true
        view.map?.setOnMapLoadedListener { if (active) onLoaded() }
        onDispose { active = false }
    }
    LaunchedEffect(view,layer,satellite,viewport){
        try{
            val m=requireNotNull(view.map)
            fun coord(p:TravelPoint):APoint=CoordinateConverter(ctx).from(CoordinateConverter.CoordType.GPS).coord(APoint(p.lat,p.lon)).convert()
            m.mapType=if(satellite)AMap.MAP_TYPE_SATELLITE else AMap.MAP_TYPE_NORMAL
            m.uiSettings.isScrollGesturesEnabled=true;m.uiSettings.isZoomGesturesEnabled=true;m.uiSettings.isZoomControlsEnabled=true
            m.clear()
            for (p in layer.pins) {
                m.addMarker(APin().position(coord(p.point)).title(p.title))?.let { marker ->
                    marker.setObject(p)
                    if (p == focus && fitted != viewport) marker.showInfoWindow()
                }
            }
            fun draw(lines:List<List<TravelPoint>>,color:Int){for(line in lines)if(line.size>1)m.addPolyline(ALine().addAll(line.map(::coord)).color(color).width(6f))}
            draw(layer.plans,0xff906fa1.toInt());draw(layer.tracks,0xff00777e.toInt())
            m.setOnMarkerClickListener{marker->(marker.getObject() as? TravelPin)?.let(click);true}
            m.setOnMapLongClickListener { point ->
                pick?.let { save ->
                    val projected = TravelPoint(point.latitude, point.longitude)
                    val gps = runCatching { travelGpsPoint(projected) { candidate ->
                        coord(candidate).let { TravelPoint(it.latitude, it.longitude) }
                    } }.getOrNull()
                    if (gps != null) save(gps) else reportInvalid()
                }
            }
            if (fitted != viewport) {
                val saved = memory.amapCamera?.takeIf { fitted == null && it.viewport == viewport }?.camera
                val points = focus?.let { listOf(it.point) } ?: fittingPoints(layer).distinct()
                val camera = when {
                    saved != null -> ACamera.newCameraPosition(saved)
                    points.isEmpty() -> null
                    points.size == 1 -> ACamera.newLatLngZoom(coord(points.first()), 14f)
                    else -> {
                        val bounds = ABounds.builder()
                        points.forEach { bounds.include(coord(it)) }
                        ACamera.newLatLngBoundsRect(bounds.build(), 32, 32, 32, 32)
                    }
                }
                if (camera != null) suspendCancellableCoroutine { pending ->
                    val move = Runnable {
                        if (pending.isActive) {
                            runCatching { m.moveCamera(camera) }.onSuccess { fitted = viewport }.onFailure { failed() }
                            pending.resume(Unit)
                        }
                    }
                    if (!view.post(move)) {
                        pending.resume(Unit)
                    }
                    pending.invokeOnCancellation { view.removeCallbacks(move) }
                }
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: RuntimeException) { failed() }
    }
    return view
}
