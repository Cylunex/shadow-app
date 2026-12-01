package com.shadow.app.life

import android.net.Uri
import android.os.ParcelFileDescriptor
import com.shadow.life.PendingAttachment
import com.shadow.life.ProductSession
import com.shadow.life.QueueCrypto
import com.shadow.life.ShadowApp
import com.shadow.life.SyncScheduler
import com.shadow.life.enqueueLifeCommand
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private const val maxArchive=4L*1024*1024*1024
private const val maxRows=10000
private const val maxText=128L*1024*1024
private const val maxOriginal=10_000_000
private val archiveIdPattern=Regex("[a-z0-9_]{8,80}")
private val digestPattern=Regex("[a-f0-9]{64}")
private val restoreLock=Mutex()
private fun digest()=MessageDigest.getInstance("SHA-256")
private fun ByteArray.hexArchive()=joinToString(""){"%02x".format(it)}
private fun keyHash(vararg parts:String)=digest().digest(JSONArray(parts.toList()).toString().toByteArray()).hexArchive()

/** Bounded authenticated chunks avoid retaining or decrypting a complete multi-GB ZIP in RAM. */
private class CaptureScratch(val app:ShadowApp,val owner:ProductSession):Closeable {
    private val crypto=QueueCrypto()
    private val nonce=UUID.randomUUID().toString()
    private val dir=File(app.cacheDir,"capture-stage-$nonce").also{check(it.mkdir())}
    private fun file(name:String,index:Int)=File(dir,keyHash(nonce,name,index.toString()))
    fun writer(name:String):OutputStream=object:OutputStream(){
        val buffer=ByteArray(512*1024);var used=0;var index=0
        private fun emit(){if(used==0)return;app.checkLifeAccount(owner)
            val f=file(name,index++);crypto.encryptAttachment(owner.accountId,owner.subjectId,f.name,ByteArrayInputStream(buffer,0,used),f.outputStream())
            used=0
        }
        override fun write(b:Int){buffer[used++]=b.toByte();if(used==buffer.size)emit()}
        override fun write(b:ByteArray,off:Int,len:Int){var pos=off;var left=len
            while(left>0){val n=minOf(buffer.size-used,left);b.copyInto(buffer,used,pos,pos+n);used+=n;left-=n;pos+=n;if(used==buffer.size)emit()}}
        override fun close(){emit()}
    }
    fun reader(name:String):InputStream=object:InputStream(){
        var current:InputStream?=null;var index=0
        override fun read():Int {val b=ByteArray(1);return if(read(b)<0)-1 else b[0].toInt() and 255}
        override fun read(b:ByteArray,off:Int,len:Int):Int{
            if(len==0)return 0
            while(true){if(current==null){val f=file(name,index);if(!f.exists())return -1
                app.checkLifeAccount(owner);index++
                val a=PendingAttachment(f.name,owner.accountId,owner.subjectId,"","", "",encryptionVersion=1)
                current=crypto.openAttachmentInput(a,f.inputStream())
            }
            val n=requireNotNull(current).read(b,off,len);if(n>=0)return n
            current?.close();current=null}
        }
        override fun close(){current?.close()}
    }
    override fun close(){dir.deleteRecursively()}
}
private fun copyArchive(input:InputStream,dest:OutputStream,limit:Long,hash:MessageDigest?=null):Long{
    var total=0L;val buffer=ByteArray(65536)
    while(true){val n=input.read(buffer);if(n<0)break;total+=n;check(total<=limit){"采集归档超出大小限制。"}
        hash?.update(buffer,0,n);dest.write(buffer,0,n)}
    return total
}
private fun archiveBytes(input:InputStream,max:Int)=ByteArrayOutputStream().use{out->copyArchive(input,out,max.toLong());out.toByteArray()}
private val discardArchive=object:OutputStream(){override fun write(b:Int){};override fun write(b:ByteArray,off:Int,len:Int){}}
private fun ShadowApp.archiveInput(uri:Uri):InputStream=ParcelFileDescriptor.AutoCloseInputStream(requireNotNull(contentResolver.openFileDescriptor(uri,"r")){"无法读取所选归档。"})
internal data class CaptureAsset(val id:String,val sha:String,val bytes:Long,val mime:String){
    val path get()="assets/$id.bin"
    fun json()=JSONObject().put("asset_version_id",id).put("sha256",sha).put("media_type",mime).put("bytes",bytes).put("path",path)
    companion object{fun read(j:JSONObject)=CaptureAsset(travelId(j.getString("asset_version_id")),j.getString("sha256"),j.getLong("bytes"),j.getString("media_type")).also{
        require(digestPattern.matches(it.sha)&&it.bytes>=0 && it.mime.length in 1..200)
        if(j.has("path"))require(j.getString("path")==it.path)
    }}
}
internal data class CaptureArchiveInfo(val id:String,val count:Int,val from:LocalDate,val until:LocalDate,val fingerprint:String,
    val originals:List<CaptureAsset>,val labels:Map<String,String>,val bound:Boolean)
private fun archivePeriod(from:LocalDate,until:LocalDate)=require(until>from && until<=from.plusDays(31)){"采集归档范围需要在 1 至 31 天内。"}
private fun assetSummary(row:JSONObject)=row.travelRows("originals").map(CaptureAsset::read)
private fun recording(row:JSONObject)=row.travelText("recording")?.let(::JSONObject)
private val archiveKinds=setOf("manual","app_usage","screen_text","stay","recording")
private fun validateArchiveRow(row:JSONObject){
    val identity=Regex("[A-Za-z][A-Za-z0-9_-]{0,119}")
    require(identity.matches(row.getString("id")));val kind=row.getString("kind");require(kind in archiveKinds)
    require(row.getString("title").trim().length in 1..200);ZoneId.of(row.getString("time_zone"))
    val start=Instant.parse(row.getString("started_at"));val end=Instant.parse(row.getString("ended_at"))
    val duration=java.time.Duration.between(start,end).toMillis()
    require(if(kind=="screen_text")duration==0L else duration in 1..86400000)
    require(row.travelText("text").orEmpty().length<=12000)
    if(kind=="app_usage")require(!row.travelText("app_package").isNullOrBlank()&&row.isNull("text"))
    if(kind=="stay")require(travelPoint(row.travelText("latitude"),row.travelText("longitude"))!=null&&row.getDouble("accuracy_m") in 0.0..10000.0)
    if(kind!="stay")require(listOf("latitude","longitude","accuracy_m").all(row::isNull))
    row.travelText("app_package")?.let{require(it.trim().length in 1..300)}
    require(row.getString("behavior") in behaviors && row.getString("life_domain") in domains && row.get("protected") is Boolean)
    row.travelText("project_id")?.let{require(identity.matches(it))}
    if(!row.isNull("payment_context")){
        val payment=row.getJSONObject("payment_context");require(kind=="screen_text" && payment.length()==3)
        require(payment.getString("platform") in setOf("wechat","alipay") && payment.getString("trigger")=="payment_success" && payment.getString("source_account").trim().length in 1..200)
    }
    require(row.getString("sha256").matches(digestPattern))
    val rec=recording(row);if(rec!=null){require(kind=="recording");recordingDuration(rec);travelId(rec.getString("asset_version_id"))
        travelId(rec.getString("session_id"));require(rec.getInt("segment_index") in 0..100000)
        require(rec.getString("title").trim().length in 1..200);ZoneId.of(rec.getString("time_zone"))
        val spans=rec.travelRows("spans");require(spans.size<=500)
        for(span in spans)require(span.getString("text").trim().length in 1..4000 && span.travelText("speaker").orEmpty().length<=80)}
    val originals=assetSummary(row);require(originals.size<=10 && originals.distinctBy{it.id}.size==originals.size)
}
private suspend fun eachArchiveRow(input:InputStream,visit:suspend (JSONObject)->Unit){
    val buffer=ByteArray(32768);val line=ByteArrayOutputStream()
    while(true){val n=input.read(buffer);if(n<0)break;var start=0
        for(i in 0 until n)if(buffer[i]==10.toByte()){
            line.write(buffer,start,i-start);check(line.size() in 1..4000000);visit(JSONObject(line.toString("UTF-8")));line.reset();start=i+1
        }
        line.write(buffer,start,n-start);check(line.size()<=4000000)
    };check(line.size()==0){"归档材料不完整。"}
}
private suspend fun readArchive(stage:CaptureScratch,input:InputStream):CaptureArchiveInfo{
    val observed=mutableMapOf<String,Pair<String,Long>>();val names=mutableSetOf<String>()
    val itemsHash=digest();var manifest:JSONObject?=null;var total=0L
    ZipInputStream(input.buffered()).use{zip->while(true){val entry=zip.nextEntry?:break
        check(names.size<=10001&&names.add(entry.name)&&!entry.isDirectory){"归档有重复或无效条目。"}
        when(entry.name){
            "items.jsonl"->stage.writer("rows").use{total+=copyArchive(zip,it,maxText,itemsHash)}
            "manifest.json"->manifest=JSONObject(archiveBytes(zip,2_000_000).toString(Charsets.UTF_8))
            else->{require(entry.name.matches(Regex("assets/[a-z][a-z0-9_]{7,127}\\.bin")))
                val id=entry.name.removePrefix("assets/").removeSuffix(".bin");val hash=digest()
                val bytes=stage.writer(id).use{copyArchive(zip,it,minOf(maxArchive-total,maxOriginal.toLong()),hash)}
                total+=bytes;observed[id]=hash.digest().hexArchive() to bytes}
        };check(total<=maxArchive);zip.closeEntry()
    }}
    val m=requireNotNull(manifest){"归档缺少完成清单。"}
    require(m.getBoolean("complete")&&m.getInt("schema_version")==1&&"items.jsonl" in names)
    require(m.getString("archive_id").matches(archiveIdPattern))
    val hash=itemsHash.digest().hexArchive();check(hash==m.getString("items_sha256")){"归档材料摘要不一致。"}
    val assets=m.travelRows("originals").map(CaptureAsset::read).associateBy{it.id};check(assets.size==m.getJSONArray("originals").length() && assets.size==observed.size)
    for(a in assets.values)check(observed[a.id]==(a.sha to a.bytes)){"归档原件校验失败。"}
    val labels=linkedMapOf<String,String>();val ids=mutableSetOf<String>()
    stage.reader("rows").use{eachArchiveRow(it){r->validateArchiveRow(r);check(ids.add(r.getString("id")) && ids.size<=maxRows)
        for(a in assetSummary(r))if(a.id in assets){check(a==assets[a.id]);labels.putIfAbsent(a.id,r.getString("title"))}
    }}
    check(ids.size==m.getInt("items_count") && labels.keys==assets.keys)
    val source=m.travelText("source_scope");check(source==null||source==stage.owner.cardScope()){"归档属于另一个生活来源。"}
    val from=LocalDate.parse(m.getString("from_on"));val until=LocalDate.parse(m.getString("to_on_exclusive"));archivePeriod(from,until)
    val fingerprint=keyHash(m.getString("archive_id"),hash,from.toString(),until.toString(),assets.values.sortedBy{it.id}.joinToString{it.json().toString()})
    return CaptureArchiveInfo(m.getString("archive_id"),ids.size,from,until,fingerprint,assets.values.toList(),labels,source!=null)
}
internal suspend fun inspectCaptureArchive(app:ShadowApp,owner:ProductSession,uri:Uri):CaptureArchiveInfo=withContext(Dispatchers.IO){
    CaptureScratch(app,owner).use{s->app.checkLifeAccount(owner)
        app.archiveInput(uri).use{readArchive(s,it)}.also{app.checkLifeAccount(owner)}}
}
internal suspend fun exportCaptureZip(app:ShadowApp,owner:ProductSession,uri:Uri,from:LocalDate,until:LocalDate,zone:ZoneId,withOriginals:Boolean,
    page:suspend(String?)->JSONObject={cursor->captureRead(app,owner,"/api/life/capture/export?from_on=$from&to_on_exclusive=$until&time_zone=${Uri.encode(zone.id)}"+cursor?.let{"&before_id=${travelId(it)}"}.orEmpty())},
    asset:suspend(CaptureAsset,OutputStream)->Unit={a,out->readLifeApi(app,owner,"/api/assets/${a.id}"){source->
        val hash=digest();val size=copyArchive(source,out,a.bytes,hash);check(size==a.bytes && hash.digest().hexArchive()==a.sha){"原件内容与归档记录不符。"};Unit}}
):String=withContext(Dispatchers.IO){
    archivePeriod(from,until);val ids=mutableSetOf<String>();val assets=linkedMapOf<String,CaptureAsset>();val cursors=mutableSetOf<String>()
    val id="archive_"+UUID.randomUUID().toString().replace("-","")
    CaptureScratch(app,owner).use{stage->
        ZipOutputStream(stage.writer("out")).use{zip->
            zip.putNextEntry(ZipEntry("items.jsonl"));val hash=digest();var textSize=0L;var cursor:String?=null
            do{app.checkLifeAccount(owner);val result=page(cursor);check(result.getInt("schema_version")==1)
                val rows=result.travelRows("items");check(rows.size<=100)
                for(row in rows){validateArchiveRow(row);check(ids.add(row.getString("id"))&&ids.size<=maxRows)
                    val line=(row.toString()+"\n").toByteArray();textSize+=line.size;check(textSize<=maxText&&line.size<=4000000);zip.write(line);hash.update(line)
                    if(withOriginals)for(a in assetSummary(row)){check(a.bytes<=maxOriginal);check(assets.putIfAbsent(a.id,a)?.let{it==a}?:true)}
                }
                cursor=result.travelText("next_before_id");check(cursor==null || rows.isNotEmpty()&&cursors.add(cursor))
            }while(cursor!=null)
            zip.closeEntry();check(assets.values.sumOf{it.bytes}+textSize<=maxArchive)
            for(a in assets.values){app.checkLifeAccount(owner);zip.putNextEntry(ZipEntry(a.path));asset(a,zip);zip.closeEntry()}
            val manifest=JSONObject().put("complete",true).put("schema_version",1).put("archive_id",id).put("from_on",from.toString()).put("to_on_exclusive",until.toString())
                .put("items_count",ids.size).put("items_sha256",hash.digest().hexArchive()).put("originals",JSONArray(assets.values.map{it.json()})).put("source_scope",owner.cardScope())
            zip.putNextEntry(ZipEntry("manifest.json"));zip.write(manifest.toString().toByteArray());zip.closeEntry()
        }
        app.checkLifeAccount(owner)
        val written=digest()
        val destination=requireNotNull(app.contentResolver.openFileDescriptor(uri,"rwt")){"无法写入所选文件。"}
        val length=ParcelFileDescriptor.AutoCloseOutputStream(destination).use{out->stage.reader("out").use{copyArchive(it,out,maxArchive+32*1024*1024,written)}}
        app.checkLifeAccount(owner);val actual=digest()
        val size=app.archiveInput(uri).use{copyArchive(it,discardArchive,length,actual)}
        check(size==length && written.digest().contentEquals(actual.digest())){"文件提供方返回的归档与已校验内容不一致。"}
        app.checkLifeAccount(owner)
    };"已导出 ${ids.size} 条活动和 ${assets.size} 份原件"
}
private fun classification(row:JSONObject)=JSONObject().put("behavior",row.getString("behavior")).put("life_domain",row.getString("life_domain"))
    .put("project_id",row.opt("project_id")?:JSONObject.NULL).put("protected",row.getBoolean("protected"))
private fun activityInput(row:JSONObject)=JSONObject().put("source_id",row.getString("id")).also{v->
    for(k in listOf("kind","title","started_at","ended_at","time_zone","app_package","text","payment_context","latitude","longitude","accuracy_m"))if(!row.isNull(k))v.put(k,row.get(k))
}
internal suspend fun restoreCaptureZip(app:ShadowApp,owner:ProductSession,uri:Uri,preview:CaptureArchiveInfo,selected:Set<String>,caps:Set<String>):String=withContext(Dispatchers.IO){
    restoreLock.withLock{CaptureScratch(app,owner).use{stage->
        app.checkLifeAccount(owner);val info=app.archiveInput(uri).use{readArchive(stage,it)}
        check(info.fingerprint==preview.fingerprint){"文件在选取后发生变化，请重新打开。"}
        val assets=info.originals.associateBy{it.id};check(selected.all{it in assets});val batch=JSONArray();val classes=JSONArray()
        // Check all capabilities and row shapes before queuing the first restore.
        val required=mutableSetOf<String>();stage.reader("rows").use{eachArchiveRow(it){r->
            val audio=recording(r);classification(r)
            if(audio==null||audio.getString("asset_version_id") !in selected)required+="life.restore_activities"
            for(a in assetSummary(r).filter{it.id in selected}){
                if(audio?.getString("asset_version_id")==a.id){check(a.mime.startsWith("audio/"));required+="life.restore_recording"}
                else{check(a.mime.startsWith("image/"));required+="life.restore_screenshot"}
            }
        }};check(caps.containsAll(required)){"当前生活账号无权恢复所选材料。"}
        var commands=0;var originals=0
        fun key(vararg parts:String)=keyHash(owner.accountId,owner.subjectId,owner.apiBase,info.id,*parts).take(40)
        suspend fun flush(){
            if(batch.length()==0)return
            val cmd="cmd_restore_"+key("rows",batch.toString(),classes.toString())
            val input=JSONObject().put("archive_id",info.id).put("items",JSONArray(batch.toString())).put("classifications",JSONArray(classes.toString()))
            app.enqueueLifeCommand(app,"life.restore_activities",input,cmd,owner.accountId,owner);commands++
            while(batch.length()>0){batch.remove(batch.length()-1);classes.remove(classes.length()-1)}
        }
        stage.reader("rows").use{eachArchiveRow(it){r->
            val audio=recording(r);val id=r.getString("id");val c=classification(r)
            if(audio==null||audio.getString("asset_version_id") !in selected){
                batch.put(activityInput(r));classes.put(JSONObject(c.toString()).put("source_id",id));if(batch.length()==100)flush()
            }
            for(a in assetSummary(r).filter{it.id in selected}){
                app.checkLifeAccount(owner)
                val h=key("file",id,a.id);val attachmentId="restore_$h";val capability:String;val input:JSONObject
                if(audio?.getString("asset_version_id")==a.id){
                    capability="life.restore_recording"
                    input=JSONObject().put("segment_id","audio_restore_$h").put("session_id","recording_restore_"+key("session",audio.getString("session_id")))
                        .put("classification",c);for(k in listOf("segment_index","title","started_at","ended_at","time_zone","spans"))input.put(k,audio.get(k))
                }else{
                    capability="life.restore_screenshot";input=JSONObject().put("archive_id",info.id).put("source_id",id).put("captured_at",r.getString("started_at"))
                        .put("title",r.getString("title")).put("time_zone",r.getString("time_zone"))
                }
                val metadata=JSONObject().put("capability",capability).put("input",input)
                stage.reader(a.id).use{bytes->app.queue.enqueueAttachment(owner,attachmentId,"cmd_$attachmentId",a.mime,r.getString("started_at").take(10),
                    r.getString("title"),bytes,File(app.filesDir,"attachments/$attachmentId.enc"),metadata.toString())};originals++
            }
        }};flush();app.checkLifeAccount(owner);SyncScheduler.schedule(app,owner.accountId)
        "已核对 ${info.count} 条材料，${commands} 批活动和 ${originals} 份原件的恢复请求已进入本账号队列。"
    }}
}
