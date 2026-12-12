package com.shadow.app.life

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

internal enum class TravelEdit(val cap: String,val resource: String,val key: String,val title: String) {
    Ticket("travel.add_reservation","reservation","reservation_id","登记铁路预订"),
    Trip("travel.create_trip","trip","trip_id","创建旅程"),
    CorrectTrip("travel.correct_trip","trip","trip_id","调整旅程"),
    Place("travel.save_place","place","place_id","收藏地点"),
    Map("travel.save_map","travel_map","travel_map_id","保存主题地图"),
    Day("travel.set_day_plan","trip_day_plan","trip_day_plan_id","安排停留"),
    Check("travel.set_checklist","trip_checklist","trip_checklist_id","行李清单"),
    Segment("travel.record_segment","trip_segment","trip_segment_id","添加交通路段"),
    Diary("travel.save_diary_entry","trip_diary_entry","entry_id","写旅记"),
    Publish("travel.publish_plan","trip_plan_version","plan_version_id","保存计划版本"),
    Run("travel.start_run","trip_run","run_id","按此版本开始行程"),
    Outcome("travel.set_stop_outcome","trip_stop_outcome","stop_id","记录停留状态"),
    Connection("travel.save_connection","trip_connection","connection_id","保存衔接估时"),
    Destination("travel.save_destination","destination_card","card_id","设置当日目的地")
}
internal val tripModes = linkedMapOf("walk" to "步行","bike" to "骑行","taxi" to "出租车","car" to "开车","bus" to "公交",
    "metro" to "地铁","rail" to "铁路","flight" to "航班","ferry" to "渡轮","other" to "其他")
internal fun JSONObject.travelCopy(keys: List<String>) = JSONObject().also { result -> for (key in keys) if (!isNull(key)) result.put(key,get(key)) }
internal fun travelBuild(data: TravelData,edit: TravelEdit,form: JSONObject,subject: String): JournalCommand {
    require(edit.cap in data.caps) { "当前权限不足。" }
    fun field(key: String, max: Int=200) = form.travelText(key)?.trim()?.takeIf { it.length in 1..max } ?: error("请填写有效的内容。")
    val out = JSONObject()
    val trip = data.target.tripId
    val day = form.travelText("date")?.let { if (edit in setOf(TravelEdit.Trip,TravelEdit.CorrectTrip)) LocalDate.parse(it).toString() else data.tripDate(it) }
    if (edit !in setOf(TravelEdit.Trip,TravelEdit.Place,TravelEdit.Map,TravelEdit.Outcome)) out.put("trip_id",travelId(requireNotNull(trip)))
    if (edit in setOf(TravelEdit.CorrectTrip,TravelEdit.Day,TravelEdit.Check,TravelEdit.Segment,TravelEdit.Publish,TravelEdit.Connection,TravelEdit.Destination))
        check(data.role(subject) in setOf("owner","editor")) { "这个旅程是只读的。" }
    fun base(kind: String): JSONObject? = form.travelText("base")?.let { data.exact(kind,it).also { row ->
        check(row.getInt("revision") == form.getInt("revision")) { "记录已变化，请重新打开。" }
    } }
    when (edit) {
        TravelEdit.Ticket -> {
            check(data.role(subject) in setOf("owner","editor")) { "这个旅程是只读的。" }
            val source=form.getJSONObject("ticket")
            check(source.travelRows("matched").isEmpty() && !source.isNull("service_number"))
            val title=listOfNotNull(source.travelText("service_number"),source.travelText("origin"),source.travelText("destination")).joinToString(" ")
            out.put("reservation_type","rail").put("title",title).put("state","confirmed").put("visibility","private")
            for(key in listOf("starts_at","origin","destination","service_number","confirmation_code"))source.travelText(key)?.let { out.put(key,it) }
            val item=travelId(source.getString("library_item_id"));val revision=source.getInt("library_revision");require(revision>0)
            out.put("source",JSONObject().put("kind","text").put("external_id","library:$item:r$revision").put("captured_on",LocalDate.now(data.zone).toString()).put("original_text",source.getString("quote")))
        }
        TravelEdit.Trip,TravelEdit.CorrectTrip -> {
            if(edit==TravelEdit.CorrectTrip){
                val current=requireNotNull(data.trip);check(current.getString("id")==trip && current.getInt("revision")==form.getInt("revision")){"旅程已变化，请重新载入。"}
                out.put("expected_revision",current.getInt("revision")).put("reason",field("reason",500))
            }
            form.travelText("note")?.let { out.put("note",field("note",2000)) }
            val start = LocalDate.parse(requireNotNull(day));val end = LocalDate.parse(field("end"))
            require(!end.isBefore(start)) { "结束日期早于开始日期。" }
            out.put("title",field("title")).put("starts_on",start.toString()).put("ends_on",end.toString()).put("time_zone",ZoneId.of(field("zone")).id)
        }
        TravelEdit.Place -> {
            base("place")?.let{out.put("place_id",it.getString("id")).put("expected_revision",it.getInt("revision"))}
            val tags=form.optString("tags").lineSequence().map(String::trim).filter(String::isNotEmpty).distinct().toList()
            require(tags.size<=30 && tags.all{it.length<=64}){"最多 30 个标签，每个最多 64 字。"}
            out.put("name",field("title")).put("favorite",form.optBoolean("favorite")).put("tags",JSONArray(tags))
            form.travelText("address")?.let { out.put("address",field("address",500)) }
            val lat = form.travelText("lat");val lon = form.travelText("lon")
            if (lat != null || lon != null) {
                val coordinate = travelPoint(lat,lon) ?: error("请填写完整、有效的经纬度。")
                out.put("latitude",coordinate.lat).put("longitude",coordinate.lon)
            }
        }
        TravelEdit.Map -> {
            val old = base("travel_map")
            val entries = old?.travelRows("items").orEmpty().sortedBy { it.getInt("position") }
                .map { it.travelCopy(listOf("place_id","status","note")) }.toMutableList()
            old?.let { out.put("map_id",it.getString("id")).put("expected_revision",it.getInt("revision")).put("reason","调整候选地点")
                .put("description",it.travelText("description")).put("state",it.getString("state")) }
            out.put("title",old?.getString("title") ?: field("title"))
            val place = form.travelText("place")
            if (place != null) {
                travelId(place); val status = field("state")
                require(status in setOf("candidate","anchor","planned","visited"))
                val index = entries.indexOfFirst { it.getString("place_id") == place }
                if (index < 0) entries += JSONObject().put("place_id",place).put("status",status)
                else entries[index].put("status",status)
            }
            out.put("items",JSONArray(entries))
        }
        TravelEdit.Day -> {
            val date = requireNotNull(day)
            val current = data.day(date)
            check(current?.getString("id") == form.travelText("base") && current?.getInt("revision") == form.travelText("revision")?.toInt())
                { "当天安排已变化，请重新打开。" }
            val entries = current?.travelRows("items").orEmpty().map { JSONObject(it.toString()) }.toMutableList()
            if (current != null) out.put("expected_revision",current.getInt("revision"))
            if (form.has("move")) {
                val index = entries.indexOfFirst { it.getString("stop_id") == form.getString("move") }
                val to = index + form.getInt("step")
                require(index in entries.indices && to in entries.indices)
                entries.add(to,entries.removeAt(index))
            } else if (form.has("removeStop")) {
                val remove=entries.single { it.getString("stop_id")==form.getString("removeStop") }
                entries.remove(remove)
            } else {
                val stop=form.travelText("editStop")
                val original=stop?.let{ id->entries.single { it.getString("stop_id")==id } }
                val changed=JSONObject().put("stop_id",stop).put("title",field("title")).put("place_id",form.travelText("place")?.let(::travelId))
                    .put("note",form.travelText("note")?.let { field("note",1000) })
                form.travelText("time")?.let { time->
                    val old=original?.travelText("starts_at")
                    val instant=if(old!=null && java.time.Instant.parse(old).atZone(data.zone).toLocalTime().toString()==time)old else tripLocalInstant(date,time,data.zone)
                    changed.put("starts_at",instant)
                }
                if(original!=null)entries[entries.indexOf(original)]=changed else {require(entries.size<100);entries+=changed}
            }
            out.put("plan_date",date).put("items",JSONArray(entries))
        }
        TravelEdit.Check -> {
            val old = data.bagList
            check(old?.getString("id") == form.travelText("base") && old?.getInt("revision") == form.travelText("revision")?.toInt()) { "行李清单已变化。" }
            val items = old?.travelRows("items").orEmpty().map { it.travelCopy(listOf("id","title","state","note")) }.toMutableList()
            if (old != null) out.put("expected_revision",old.getInt("revision"))
            val item = form.travelText("item")
            if (item == null) {
                val additions = bagAdditions(items, form.optString("title"))
                require(additions.error == null) { additions.error.orEmpty() }
                require(additions.titles.isNotEmpty()) { "请填写还没有加入清单的物品。" }
                additions.titles.forEach { title -> items += JSONObject().put("title", title).put("state", "needed") }
            } else {
                val row = items.single { it.getString("id") == item }
                when {
                    form.optBoolean("remove") -> items.remove(row)
                    form.has("state") -> {
                        val state = field("state")
                        require(state in bagStates)
                        row.put("state", state)
                    }
                    else -> {
                        row.put("title", field("title"))
                        row.put("note", form.travelText("note")?.let { field("note", 1000) })
                    }
                }
            }
            out.put("items",JSONArray(items)).put("reason","整理旅程行李")
        }
        TravelEdit.Segment -> {
            val mode = field("mode");require(mode in tripModes)
            out.put("origin",field("origin")).put("destination",field("destination")).put("mode",mode).put("visibility","private")
            form.travelText("time")?.let { out.put("starts_at",tripLocalInstant(requireNotNull(day),it,data.zone)) }
            form.travelText("note")?.let { out.put("note",field("note",2000)) }
        }
        TravelEdit.Diary -> {
            out.put("local_day",requireNotNull(day)).put("body",field("body",8000))
            val refs = JSONArray()
            form.travelText("visit")?.let { id -> val row=data.exact("visit",id);check(travelDayOf(row,data.zone) == day);refs.put(JSONObject().put("kind","visit").put("id",id)) }
            if(form.has("materials")){
                check("life.capture_workspace" in data.caps)
                val selected=form.travelRows("materials")
                require(selected.size+refs.length()<=30 && selected.distinctBy{it.getString("kind")+":"+it.getString("id")}.size==selected.size){"最多关联 30 份来源。"}
                for(item in selected){
                    val k=item.getString("kind");require(k in setOf("photo","audio"))
                    refs.put(JSONObject().put("kind",k).put("id",travelId(item.getString("id"))))
                }
            }
            out.put("refs",refs)
        }
        TravelEdit.Publish -> form.travelText("title")?.let { out.put("label",field("title")) }
        TravelEdit.Run -> out.put("plan_version_id",data.exact("version",field("version")).getString("id"))
        TravelEdit.Outcome -> {
            val active=requireNotNull(data.workspace.optJSONObject("active_run"));val stop=field("stop")
            check(active.getString("id")==form.getString("run") && active.getJSONObject("plan_snapshot").travelRows("days").flatMap { it.travelRows("items") }.any { it.getString("stop_id")==stop })
            check(active.travelRows("outcomes").none { it.getString("stop_id")==stop })
            val state=field("state");require(state in setOf("arrived","skipped"));out.put("run_id",active.getString("id")).put("stop_id",stop).put("state",state)
        }
        TravelEdit.Connection -> {
            val plan=requireNotNull(base("day_plan"));val stops=plan.travelRows("items");val from=field("from")
            val index=stops.indexOfFirst { it.getString("stop_id")==from };require(index>=0)
            val reservation=form.travelText("reservation")?.let{data.exact("reservation",it)}
            val to=if(reservation==null)stops.getOrNull(index+1)?.getString("stop_id")?:error("请选择下一站或当前可见的已确认预订。") else null
            if(reservation!=null)check(reservation.getString("trip_id")==trip && reservation.getString("state")=="confirmed"){"预订已变化，请重新选择。"}
            out.put("day_plan_id",plan.getString("id")).put("plan_revision",plan.getInt("revision")).put("from_stop_id",from)
                .put("to_stop_id",to).put("reservation_id",reservation?.getString("id"))
            val date=plan.getString("plan_date");out.put("departure_at",tripLocalInstant(date,field("time"),data.zone))
            val mode=field("mode");require(mode in setOf("walk","metro","bus","rail","taxi","car","other"));out.put("mode",mode)
            val minutes=form.travelText("minutes")?.toIntOrNull();require(form.travelText("minutes")==null || minutes in 0..10080)
            val buffer=field("buffer").toInt();require(buffer in 0..10080)
            out.put("travel_minutes",minutes ?: JSONObject.NULL).put("buffer_minutes",buffer)
            data.rows("connections").singleOrNull { it.getString("day_plan_id")==plan.getString("id") && it.getString("from_stop_id")==from && it.travelText("to_stop_id")==to && it.travelText("reservation_id")==reservation?.getString("id") }
                ?.let { check(it.getInt("revision") == form.optInt("connectionRevision"));out.put("expected_revision",it.getInt("revision")) }
        }
        TravelEdit.Destination -> {
            out.put("on",requireNotNull(day)).put("place_id",travelId(field("place")))
            form.travelText("address")?.let { out.put("address",field("address",600)) }
            data.rows("destinations").singleOrNull { it.getString("on_date")==day }?.travelText("revision")?.toInt()?.let {
                check(form.optInt("revision")==it);out.put("expected_revision",it)
            }
        }
    }
    return JournalCommand(edit.cap,out)
}
internal fun tripLocalInstant(day: String,time: String,zone: ZoneId): String {
    val stamp = java.time.LocalDateTime.of(LocalDate.parse(day),java.time.LocalTime.parse(time))
    val offsets = zone.rules.getValidOffsets(stamp)
    require(offsets.size == 1) { "当地时刻不存在或有歧义，请选择其他时刻。" }
    return stamp.toInstant(offsets.first()).toString()
}

internal fun travelConnectionForm(data:TravelData,plan:JSONObject,stop:JSONObject,next:String?,reservation:String?):JSONObject{
    require((next==null)!=(reservation==null))
    val from=stop.getString("stop_id")
    val old=data.rows("connections").singleOrNull{it.getString("day_plan_id")==plan.getString("id") && it.getString("from_stop_id")==from &&
        it.travelText("to_stop_id")==next && it.travelText("reservation_id")==reservation}
    return travelForm(data,TravelEdit.Connection,plan.getString("plan_date")).put("base",plan.getString("id")).put("revision",plan.getInt("revision"))
        .put("from",from).put("reservation",reservation).put("buffer",old?.getInt("buffer_minutes")?.toString()?:"0").put("connectionRevision",old?.getInt("revision"))
        .put("minutes",old?.travelText("travel_minutes")).put("mode",old?.getString("mode")?:"walk")
        .put("time",(old?.travelText("departure_at")?:stop.travelText("starts_at"))?.let{java.time.Instant.parse(it).atZone(data.zone).toLocalTime().toString()})
}
