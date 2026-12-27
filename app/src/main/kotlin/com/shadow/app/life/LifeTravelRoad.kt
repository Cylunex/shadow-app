package com.shadow.app.life

import android.content.Context
import android.content.pm.PackageManager
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.math.roundToInt

internal data class TravelRoad(val points:List<TravelPoint>,val meters:Int,val seconds:Int)
internal fun travelRoadBody(stops:List<TravelPoint>):JSONObject{
    require(stops.size in 2..27)
    fun waypoint(p:TravelPoint):JSONObject{
        require(travelPoint(p.lat.toString(),p.lon.toString())!=null)
        return JSONObject().put("location",JSONObject().put("latLng",JSONObject().put("latitude",p.lat).put("longitude",p.lon)))
    }
    return JSONObject().put("origin",waypoint(stops.first())).put("destination",waypoint(stops.last())).put("travelMode","DRIVE").also{
        if(stops.size>2)it.put("intermediates",JSONArray(stops.drop(1).dropLast(1).map(::waypoint)))
        else it.put("computeAlternativeRoutes",true)
    }
}
internal fun roadSections(plans:List<List<TravelPoint>>):List<List<TravelPoint>> = plans.flatMap { stops->
    // Up to 25 intermediate stops; split long lists at a shared endpoint.
    (0 until stops.lastIndex step 26).map { start->stops.subList(start,minOf(start+27,stops.size)) }
}
internal fun parseTravelRoads(response:JSONObject):List<TravelRoad>{
    val rows=response.travelRows("routes")
    require(rows.size in 1..4)
    if(rows.size==1)return listOf(decodeRoad(rows.first()))
    val sorted=rows.sortedBy{row->
        val labels=row.getJSONArray("routeLabels").let{list->List(list.length(),list::getString)}
        when{
            "DEFAULT_ROUTE" in labels->0
            "DEFAULT_ROUTE_ALTERNATE" in labels->1
            else->error("返回的路线没有类型。")
        }
    }
    require(sorted.first().getJSONArray("routeLabels").let{labels->(0 until labels.length()).any{labels.getString(it)=="DEFAULT_ROUTE"}})
    return sorted.map(::decodeRoad)
}
private fun decodeRoad(r:JSONObject):TravelRoad{
    val encoded=r.getJSONObject("polyline").getString("encodedPolyline")
    require(encoded.length in 2..500000)
    var cursor=0;var lat=0L;var lon=0L
    fun delta():Long{
        var value=0L;var shift=0
        while(cursor<encoded.length && shift<=30){
            val part=encoded[cursor++].code-63
            require(part in 0..63)
            value=value or ((part and 31).toLong() shl shift)
            if(part<32)return if(value and 1L==0L)value shr 1 else (value shr 1).inv()
            shift+=5
        }
        throw IllegalArgumentException("路线坐标不完整。")
    }
    val points=buildList{
        while(cursor<encoded.length){
            lat+=delta();lon+=delta();require(lat in -9000000L..9000000L && lon in -18000000L..18000000L && size<50000)
            add(TravelPoint(lat/100000.0,lon/100000.0))
        }
    }
    require(points.size>=2)
    val duration=r.getString("duration").also{require(it.endsWith("s"))}.dropLast(1).toDouble()
    require(duration in 0.0..Int.MAX_VALUE.toDouble())
    return TravelRoad(points,r.getInt("distanceMeters").also{require(it>=0)},duration.roundToInt())
}
internal suspend fun requestTravelRoad(context:Context,stops:List<TravelPoint>,key:String):List<TravelRoad> = withContext(Dispatchers.IO){
    require(key.isNotBlank())
    val body=travelRoadBody(stops)
    val connection=URL("https://routes.googleapis.com/directions/v2:computeRoutes").openConnection() as HttpURLConnection
    try{
        connection.instanceFollowRedirects=false;connection.connectTimeout=4000;connection.readTimeout=6000
        connection.requestMethod="POST";connection.doOutput=true;connection.useCaches=false
        connection.setRequestProperty("Content-Type","application/json")
        connection.setRequestProperty("X-Goog-Api-Key",key)
        connection.setRequestProperty("X-Goog-FieldMask","routes.duration,routes.distanceMeters,routes.routeLabels,routes.polyline.encodedPolyline")
        connection.setRequestProperty("X-Android-Package",context.packageName)
        @Suppress("DEPRECATION")
        val cert=context.packageManager.getPackageInfo(context.packageName,PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners?.firstOrNull()
        requireNotNull(cert)
        val fingerprint=MessageDigest.getInstance("SHA-1").digest(cert.toByteArray()).joinToString(""){"%02X".format(it)}
        connection.setRequestProperty("X-Android-Cert",fingerprint)
        connection.outputStream.use{it.write(body.toString().toByteArray(Charsets.UTF_8))}
        check(connection.responseCode in 200..299)
        connection.inputStream.use{parseTravelRoads(it.readLifeJson(1024*1024))}
    }finally{connection.disconnect()}
}

internal fun travelDirections(from:TravelPoint,to:TravelPoint):android.content.Intent{
    require(listOf(from,to).all{travelPoint(it.lat.toString(),it.lon.toString())!=null})
    fun pair(p:TravelPoint)=p.lat.toString()+","+p.lon.toString()
    val uri = "https://www.google.com/maps/dir/".toUri().buildUpon().appendQueryParameter("api", "1")
        .appendQueryParameter("origin",pair(from)).appendQueryParameter("destination",pair(to)).build()
    return android.content.Intent(android.content.Intent.ACTION_VIEW,uri).setPackage("com.google.android.apps.maps")
}
