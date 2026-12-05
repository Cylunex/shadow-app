package com.shadow.app.life

import com.shadow.app.ShadowFilterChip

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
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

internal enum class TravelProvider(val label:String){Offline("离线地图"),Google("Google 地图"),Amap("高德地图")}
internal fun travelProviders(online:Boolean,google:String,amap:String)=buildList{
    add(TravelProvider.Offline)
    if(online&&google.isNotBlank())add(TravelProvider.Google)
    if(online&&amap.isNotBlank())add(TravelProvider.Amap)
}
internal fun travelFilter(layer:TravelLayer,places:Boolean,visits:Boolean,tracks:Boolean,stops:Boolean)=TravelLayer(
    layer.pins.filter{if(it.kind=="visit")visits else places},if(tracks)layer.tracks else emptyList(),if(stops)layer.plans else emptyList()
)
private class TravelMapMemory {
    var roads by mutableStateOf(emptyList<TravelRoad>())
    var roadIndex by mutableIntStateOf(0)
    var section by mutableIntStateOf(0)
    var request by mutableIntStateOf(0)
    var cached: Pair<List<TravelPoint>, Int>? = null
    var googleCamera: com.google.android.gms.maps.model.CameraPosition? = null
    var amapCamera: com.amap.api.maps.model.CameraPosition? = null
}

@Composable internal fun LifeTravelMap(layer:TravelLayer,onPin:(TravelPin)->Unit,onPoint:((TravelPoint)->Unit)?,online:Boolean=true){
    val memory = remember(layer) { TravelMapMemory() }
    var expanded by rememberSaveable{mutableStateOf(false)}
    val state=androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    if(expanded)Dialog(onDismissRequest={expanded=false},properties=DialogProperties(usePlatformDefaultWidth=false,
        securePolicy=androidx.compose.ui.window.SecureFlagPolicy.SecureOn)){
        Surface(Modifier.fillMaxSize()){BoxWithConstraints(Modifier.safeDrawingPadding()){
            val height=(maxHeight*0.73f).coerceAtLeast(180.dp)
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())){
                TravelButton("收起地图"){expanded=false}
                state.SaveableStateProvider("map"){TravelMapContent(memory,layer,onPin,onPoint,online,height)}
            }
        }}
    }else Column{
        TravelButton("展开地图"){expanded=true}
        state.SaveableStateProvider("map"){TravelMapContent(memory,layer,onPin,onPoint,online,290.dp)}
    }
}
@Composable private fun TravelMapContent(memory:TravelMapMemory,layer:TravelLayer,onPin:(TravelPin)->Unit,onPoint:((TravelPoint)->Unit)?,online:Boolean,height:Dp){
    val ctx=LocalContext.current
    val providers=travelProviders(online,BuildConfig.GOOGLE_MAPS_API_KEY,BuildConfig.AMAP_MAPS_API_KEY)
    var choice by rememberSaveable{mutableStateOf(TravelProvider.Offline.name)}
    val provider=providers.firstOrNull{it.name==choice}?:TravelProvider.Offline
    var satellite by rememberSaveable{mutableStateOf(false)}
    var places by rememberSaveable{mutableStateOf(true)};var visits by rememberSaveable{mutableStateOf(true)}
    var tracks by rememberSaveable{mutableStateOf(true)};var plans by rememberSaveable{mutableStateOf(true)}
    var issue by remember{mutableStateOf<String?>(null)}
    var consent by remember{mutableStateOf(false)}
    val filtered=remember(layer,places,visits,tracks,plans){travelFilter(layer,places,visits,tracks,plans)}
    Column{
        if(providers.size>1)TravelTabs(providers.associate{it.name to it.label},provider.name){selected->
            if(selected==TravelProvider.Amap.name && !ctx.getSharedPreferences("shadow_travel",0).getBoolean("amap_consent_v1",false))consent=true
            else {choice=selected;issue=null;consent=false}
        }
        if(consent){
            Text("开启高德底图会启动高德地图 SDK，加载当前视野的地图。")
            Row{TravelButton("高德隐私政策"){runCatching{ctx.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://lbs.amap.com/pages/privacy/")))}}
                TravelButton("同意并打开"){ctx.getSharedPreferences("shadow_travel",0).edit().putBoolean("amap_consent_v1",true).apply()
                    consent=false;issue=null;choice=TravelProvider.Amap.name};TravelButton("取消"){consent=false}}
        }
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp)){
            if(layer.pins.any{it.kind=="place"})ShadowFilterChip(places,{places=!places},{Text("收藏地点")})
            if(layer.pins.any{it.kind=="visit"})ShadowFilterChip(visits,{visits=!visits},{Text("实际到访")})
            if(layer.tracks.isNotEmpty())ShadowFilterChip(tracks,{tracks=!tracks},{Text("实测轨迹")})
            if(layer.plans.isNotEmpty())ShadowFilterChip(plans,{plans=!plans},{Text("计划路线")})
            if(provider!=TravelProvider.Offline)ShadowFilterChip(satellite,{satellite=!satellite},{Text("卫星影像")})
        }
        issue?.let{Text(it)}
        if(provider==TravelProvider.Offline)TravelOfflineMap(filtered,onPin,onPoint,height)
        else key(provider){
            var loaded by remember{mutableStateOf(false)}
            val route=memory.roads.getOrNull(memory.roadIndex)
            var loading by remember{mutableStateOf(false)}
            var split by rememberSaveable{mutableStateOf(false)}
            val sections=remember(filtered.plans,split){if(split)filtered.plans.flatMap{it.zipWithNext{a,b->listOf(a,b)}} else roadSections(filtered.plans)}
            if(memory.section !in sections.indices && sections.isNotEmpty())LaunchedEffect(sections){memory.section=0;memory.request=0;memory.roads=emptyList()}
            val unavailable={issue="${provider.label}暂时不可用，已返回离线地图。";choice=TravelProvider.Offline.name}
            LaunchedEffect(loaded){if(!loaded){delay(12000);unavailable()}}
            if(provider==TravelProvider.Google)GoogleTravelMap(memory,filtered,satellite,route,height,onPin,onPoint,{loaded=true},unavailable)
            else AmapTravelMap(memory,filtered,satellite,height,onPin,{loaded=true},unavailable)
            if(!loaded)Text("正在加载${provider.label}")
            if(provider==TravelProvider.Google && loaded && sections.isNotEmpty()){
                if(filtered.plans.any{it.size>2})ShadowFilterChip(split,{memory.section=0;memory.request=0;memory.roads=emptyList();split=!split},label={Text("逐站比较备选路线")})
                if(sections.size>1)Row{TextButton(onClick={if(memory.section>0)memory.section--;memory.request=0;memory.roads=emptyList()},enabled=memory.section>0){Text("上一段")}
                    Text("${memory.section+1} / ${sections.size}");TextButton(onClick={if(memory.section<sections.lastIndex)memory.section++;memory.request=0;memory.roads=emptyList()},enabled=memory.section<sections.lastIndex){Text("下一段")}}
                Text("计划连线仅表示停留顺序。")
                OutlinedButton(onClick={memory.request++},enabled=!loading){Text(if(loading)"正在获取路线" else "用 Google 计算本段驾车路线")}
                val current=sections.getOrNull(memory.section)?:sections.first()
                LaunchedEffect(current,memory.request){if(memory.cached == (current to memory.request) && memory.roads.isNotEmpty()) return@LaunchedEffect
                    loading=false;memory.roads=emptyList();memory.roadIndex=0
                    if(memory.request>0){
                        loading=true;issue=null
                        try{memory.roads=requestTravelRoad(ctx,current,BuildConfig.GOOGLE_MAPS_API_KEY);memory.cached=current to memory.request}
                        catch(e:CancellationException){throw e}catch(_:Exception){issue="未取得驾车路线，仍显示原计划连线。"}finally{loading=false}
                    }}
                if(memory.roads.size>1)TravelTabs(memory.roads.indices.associate{it.toString() to if(it==0)"推荐路线" else "备选 $it"},memory.roadIndex.toString()){memory.roadIndex=it.toInt()}
                route?.let{Text("驾车 · %.1f 公里 · 约 %d 分钟".format(it.meters/1000.0,(it.seconds+30)/60))}
            }
        }
    }
}

private class TravelMapFrame(context:Context,view:View):FrameLayout(context){
    init{addView(view,LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT))}
    override fun dispatchTouchEvent(event:MotionEvent):Boolean{
        if(event.actionMasked==MotionEvent.ACTION_DOWN)parent?.requestDisallowInterceptTouchEvent(true)
        val result=super.dispatchTouchEvent(event)
        if(event.actionMasked==MotionEvent.ACTION_UP||event.actionMasked==MotionEvent.ACTION_CANCEL)parent?.requestDisallowInterceptTouchEvent(false)
        return result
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
@Composable private fun GoogleTravelMap(memory:TravelMapMemory,layer:TravelLayer,satellite:Boolean,route:TravelRoad?,height:Dp,pin:(TravelPin)->Unit,point:((TravelPoint)->Unit)?,
    loaded:()->Unit,failed:()->Unit){
    val ctx=LocalContext.current
    val view=remember { runCatching{MapView(ctx).apply{onCreate(Bundle())}}.getOrNull() }
    if(view==null){LaunchedEffect(Unit){failed()};return}
    TravelMapLifecycle(view,view::onResume,view::onPause,view::onDestroy)
    AndroidView(factory={TravelMapFrame(ctx,view)},modifier=Modifier.fillMaxWidth().height(height))
    var map by remember{mutableStateOf<GoogleMap?>(null)}
    val onPin by rememberUpdatedState(pin);val onPoint by rememberUpdatedState(point)
    DisposableEffect(view){var active=true
        view.getMapAsync{if(active){map=it;it.setOnMapLoadedCallback{if(active)loaded()}}}
        onDispose{active=false}
    }
    DisposableEffect(map) { val active = map; onDispose { active?.cameraPosition?.let { memory.googleCamera = it } } }
    var fit by remember{mutableStateOf(true)}
    LaunchedEffect(map,layer,satellite,route){
        val m=map?:return@LaunchedEffect
        try{
            fun coord(p:TravelPoint)=LatLng(p.lat,p.lon)
            m.mapType=if(satellite)GoogleMap.MAP_TYPE_SATELLITE else GoogleMap.MAP_TYPE_NORMAL
            m.uiSettings.isZoomControlsEnabled=true;m.uiSettings.isScrollGesturesEnabled=true;m.uiSettings.isZoomGesturesEnabled=true
            m.clear()
            for(p in layer.pins)m.addMarker(MarkerOptions().position(coord(p.point)).title(p.title))?.tag=p
            fun draw(lines:List<List<TravelPoint>>,color:Int,width:Float){for(line in lines)if(line.size>1)m.addPolyline(PolylineOptions().addAll(line.map(::coord)).color(color).width(width))}
            draw(layer.plans,0xff906fa1.toInt(),4f);draw(layer.tracks,0xff00777e.toInt(),6f)
            if(route!=null)draw(listOf(route.points),0xff2a5bd5.toInt(),8f)
            m.setOnMarkerClickListener{marker->(marker.tag as? TravelPin)?.let(onPin);true}
            m.setOnMapLongClickListener{p->onPoint?.invoke(TravelPoint(p.latitude,p.longitude))}
            val points=fittingPoints(layer).distinct()
            if(fit&&points.isNotEmpty()){
                // Use the dimensioned overload before the first layout.
                val bounds=LatLngBounds.builder();points.forEach{bounds.include(coord(it))}
                val update=if(points.size==1)GCamera.newLatLngZoom(coord(points.first()),14f) else
                    GCamera.newLatLngBounds(bounds.build(),view.width.coerceAtLeast(240),view.height.coerceAtLeast(200),32)
                m.moveCamera(memory.googleCamera?.let(GCamera::newCameraPosition) ?: update);fit=false
            }
        }catch(_:RuntimeException){failed()}
    }
}
@Composable private fun AmapTravelMap(memory:TravelMapMemory,layer:TravelLayer,satellite:Boolean,height:Dp,onPin:(TravelPin)->Unit,loaded:()->Unit,failed:()->Unit){
    val ctx=LocalContext.current
    val view=remember{
        runCatching{
            MapsInitializer.updatePrivacyShow(ctx.applicationContext,true,true);MapsInitializer.updatePrivacyAgree(ctx.applicationContext,true)
            TextureMapView(ctx).apply{onCreate(Bundle())}
        }.getOrNull()
    }
    if(view==null){LaunchedEffect(Unit){failed()};return}
    TravelMapLifecycle(view,view::onResume,view::onPause,view::onDestroy)
    AndroidView(factory={TravelMapFrame(ctx,view)},modifier=Modifier.fillMaxWidth().height(height))
    val click by rememberUpdatedState(onPin)
    var fit by remember{mutableStateOf(true)}
    DisposableEffect(view){var active=true;view.map?.setOnMapLoadedListener{if(active)loaded()};onDispose{active=false;view.map?.cameraPosition?.let { memory.amapCamera = it }}}
    LaunchedEffect(view,layer,satellite){
        try{
            val m=requireNotNull(view.map)
            fun coord(p:TravelPoint):APoint=CoordinateConverter(ctx).from(CoordinateConverter.CoordType.GPS).coord(APoint(p.lat,p.lon)).convert()
            m.mapType=if(satellite)AMap.MAP_TYPE_SATELLITE else AMap.MAP_TYPE_NORMAL
            m.uiSettings.isScrollGesturesEnabled=true;m.uiSettings.isZoomGesturesEnabled=true;m.uiSettings.isZoomControlsEnabled=true
            m.clear();for(p in layer.pins)m.addMarker(APin().position(coord(p.point)).title(p.title))?.setObject(p)
            fun draw(lines:List<List<TravelPoint>>,color:Int){for(line in lines)if(line.size>1)m.addPolyline(ALine().addAll(line.map(::coord)).color(color).width(6f))}
            draw(layer.plans,0xff906fa1.toInt());draw(layer.tracks,0xff00777e.toInt())
            m.setOnMarkerClickListener{marker->(marker.getObject() as? TravelPin)?.let(click);true}
            val points=fittingPoints(layer).distinct()
            if(fit&&points.isNotEmpty()){
                val bounds=ABounds.builder();points.forEach{bounds.include(coord(it))}
                val camera=if(points.size==1)ACamera.newLatLngZoom(coord(points.first()),14f) else ACamera.newLatLngBoundsRect(bounds.build(),32,32,32,32)
                view.post{runCatching{m.moveCamera(memory.amapCamera?.let(ACamera::newCameraPosition) ?: camera)}};fit=false
            }
        }catch(_:RuntimeException){failed()}
    }
}
