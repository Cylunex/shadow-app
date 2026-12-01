package com.shadow.life

import android.content.Context
import android.content.pm.PackageManager
import androidx.room.withTransaction
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.io.*
import java.security.MessageDigest
import java.security.SecureRandom
import org.json.JSONArray
import java.time.Instant
import java.time.ZoneOffset
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.crypto.spec.IvParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

const val LIFE_SOURCE_PACKAGE="com.shadow.life"
const val LIFE_TARGET_PACKAGE="com.shadow.app"
private val handoffStates=setOf("pending","uploading","unknown","blocked","failed")
private const val header="shadow.life.local/1"
private const val maxText=8*1024*1024

fun handoffTrusted(context:Context,peer:String):Boolean = runCatching {
    require(peer in setOf(LIFE_TARGET_PACKAGE,LIFE_SOURCE_PACKAGE) && context.packageName!=peer)
    val pm=context.packageManager
    pm.getPackageInfo(peer,0)
    if(pm.checkSignatures(context.packageName,peer)==PackageManager.SIGNATURE_MATCH) return@runCatching true
    val key=context.resources.getIdentifier("life_handoff_peer_sha256","string",context.packageName)
    val allowed=if(key==0) emptyList() else context.getString(key).split(',').map(String::trim).filter{it.matches(Regex("[a-fA-F0-9]{64}"))}
    allowed.any { digest -> pm.hasSigningCertificate(peer,digest.chunked(2).map{it.toInt(16).toByte()}.toByteArray(),PackageManager.CERT_INPUT_SHA256) }
}.getOrDefault(false)

fun handoffOwner(s:ProductSession)=JSONObject().put("account",s.accountId).put("subject",s.subjectId).put("oidc",s.oidcSub)
    .put("issuer",s.issuer.trimEnd('/')).put("api",s.apiBase.trimEnd('/')).put("environment",s.environmentId)
fun matchesHandoffOwner(s:ProductSession,owner:JSONObject):Boolean {
    val expected=handoffOwner(s)
    return expected.keys().asSequence().all{!owner.isNull(it) && owner.getString(it)==expected.getString(it)}
}
private fun DataOutputStream.text(value:String) { val bytes=value.toByteArray();require(bytes.size<=maxText);writeInt(bytes.size);write(bytes) }
private fun DataInputStream.text():String { val n=readInt();require(n in 0..maxText);return ByteArray(n).also(::readFully).toString(Charsets.UTF_8) }
private fun digest(value:String)=MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString(""){"%02x".format(it)}
private fun securePrefs(c:Context,name:String)=EncryptedSharedPreferences.create(c,name,MasterKey.Builder(c).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
private fun Mac.copy(input:InputStream,output:OutputStream){
    val buffer=ByteArray(64*1024)
    while(true){val n=input.read(buffer);if(n<0)break;update(buffer,0,n);output.write(buffer,0,n)}
}
private fun keys(secret:ByteArray,mode:Int,iv:ByteArray):Pair<Cipher,Mac>{
    require(secret.size==64 && iv.size==16)
    val cipher=Cipher.getInstance("AES/CTR/NoPadding").apply{init(mode,SecretKeySpec(secret.copyOfRange(0,32),"AES"),IvParameterSpec(iv))}
    val mac=Mac.getInstance("HmacSHA256").apply{init(SecretKeySpec(secret.copyOfRange(32,64),"HmacSHA256"));update(iv)}
    return cipher to mac
}
data class LocalHandoffParcel(val path:File,val key:ByteArray,val tag:ByteArray)
data class LocalHandoffCounts(val commands:Int,val files:Int,val drafts:Int,val preferences:Int)
class LocalHandoff(private val ctx:Context,private val db:ShadowDatabase,private val queue:OfflineQueue,private val active:()->ProductSession?){
    private fun verify(s:ProductSession){val cur=active();check(cur!=null && cur.generation==s.generation && matchesHandoffOwner(cur,handoffOwner(s))){"生活账号已切换，请重新开始交接。"}}
    private fun ids(table:String,column:String,s:ProductSession):List<String>{
        require(table in listOf("pending_commands","pending_attachments") && column in listOf("commandId","id"))
        val query="SELECT $column FROM $table WHERE accountId=? AND subjectId=? AND state IN ('pending','uploading','unknown','failed','blocked') ORDER BY createdAt,$column"
        return db.query(query,arrayOf(s.accountId,s.subjectId)).use{cursor->buildList{while(cursor.moveToNext())add(cursor.getString(0))}}
    }
    private fun legacyFields(s:ProductSession):Map<String,String>{
        val hash=digest(s.accountId);val out=linkedMapOf<String,String>()
        val old=securePrefs(ctx,"shadow-life-ui-drafts");old.all.forEach{(k,v)->if(k.startsWith("$hash/") && v is String)out["draft/"+k.removePrefix("$hash/")]=v}
        securePrefs(ctx,"shadow-life-training-drafts").getString(s.accountId,null)?.let{out["training/current"]=it}
        ctx.getSharedPreferences("life_today_cards",0).getString("cards:"+s.accountId,null)?.let{out["display/cards"]=it}
        ctx.getSharedPreferences("life_today_cards",0).getStringSet("compact:"+s.accountId,null)?.let{out["display/compact"]=it.sorted().joinToString(",")}
        ctx.getSharedPreferences("life_health_metric_visibility",0).getString("hidden:"+s.accountId,null)?.let{out["display/hidden"]=it}
        ctx.getSharedPreferences("health-display-$hash",0).getString("references",null)?.let{out["display/references"]=it}
        return out
    }
    private fun fieldStore()=securePrefs(ctx,"shadow-life-handoff-fields")
    private fun prefix(s:ProductSession)=digest(handoffOwner(s).toString())+"/"
    fun importedFields(s:ProductSession):Map<String,String>{
        verify(s);val p=prefix(s)
        return fieldStore().all.filterKeys{it.startsWith(p)}.mapNotNull{(k,v)->(v as? String)?.let{k.removePrefix(p) to it}}.toMap()
    }
    suspend fun inventory(s:ProductSession):LocalHandoffCounts=withContext(Dispatchers.IO){
        verify(s);val fields=legacyFields(s);LocalHandoffCounts(ids("pending_commands","commandId",s).size,ids("pending_attachments","id",s).size,
            fields.keys.count{!it.startsWith("display/")},fields.keys.count{it.startsWith("display/")})
    }
    suspend fun export(s:ProductSession,withLegacy:Boolean,dir:File):LocalHandoffParcel=withContext(Dispatchers.IO){
        verify(s);queue.secureLegacy(s)
        check(dir.isDirectory || dir.mkdirs());val file=File.createTempFile("life-", ".sealed",dir)
        val rnd=SecureRandom();val key=ByteArray(64).also(rnd::nextBytes);val iv=ByteArray(16).also(rnd::nextBytes);val (cipher,mac)=keys(key,Cipher.ENCRYPT_MODE,iv)
        try{
            file.outputStream().use { raw->
                raw.write(iv)
                val authenticated=object:FilterOutputStream(raw){
                    override fun write(b:Int){mac.update(b.toByte());out.write(b)}
                    override fun write(b:ByteArray,off:Int,len:Int){mac.update(b,off,len);out.write(b,off,len)}
                }
                DataOutputStream(BufferedOutputStream(CipherOutputStream(authenticated,cipher))).use{out->
                    out.text(header);out.text(handoffOwner(s).toString())
                    out.writeBoolean(ctx.getSharedPreferences("activity_capture",0).getBoolean("capture_sync_"+s.accountId,true))
                    db.withTransaction {
                        val commands=ids("pending_commands","commandId",s);out.writeInt(commands.size)
                        for(id in commands){
                            verify(s);val row=requireNotNull(db.commands().command(id));require(row.encryptionVersion==1)
                            out.text(JSONObject().put("id",id).put("cap",row.capability).put("state",row.state).put("tries",row.attempts).put("reason",row.failureReason).put("at",row.createdAt).toString())
                            out.text(queue.commandBody(row))
                        }
                        val attachments=ids("pending_attachments","id",s);out.writeInt(attachments.size)
                        for(id in attachments) {
                            verify(s);val row=requireNotNull(db.commands().attachment(id));require(row.encryptionVersion==1)
                            val original=File(row.localPath);check(original.isFile){"本机有附件原件缺失，请先在旧 Life 检查队列。"}
                            val metadata=JSONObject().put("id",id).put("cmd",row.commandId).put("mime",row.mediaType).put("state",row.state).put("tries",row.attempts).put("reason",row.failureReason)
                                .put("at",row.createdAt).put("captured",row.capturedOn).put("name",row.displayName).put("meta",queue.attachmentMetadata(row).orEmpty())
                            out.text(metadata.toString())
                            QueueCrypto().openAttachmentInput(row,original.inputStream()).use { plain->
                                val bytes=ByteArray(64*1024);while(true){val n=plain.read(bytes);if(n<0)break;out.writeInt(n);out.write(bytes,0,n)};out.writeInt(0)
                            }
                        }
                    }
                    val extras=if(withLegacy)legacyFields(s)else emptyMap()
                    out.writeInt(extras.size);extras.forEach{(k,v)->out.text(k);out.text(v)}
                    out.text("complete");verify(s)
                }
            }
            LocalHandoffParcel(file,key,mac.doFinal())
        }catch(t:Throwable){file.delete();throw t}
    }

    suspend fun receive(s:ProductSession,input:InputStream,key:ByteArray,tag:ByteArray):LocalHandoffCounts=withContext(Dispatchers.IO){
        verify(s);require(tag.size==32 && key.size==64)
        val sealed=File.createTempFile("handoff-", ".sealed",ctx.cacheDir);val staged=mutableListOf<File>()
        try{
            // Verify the entire, private copy before interpreting or publishing any imported row.
            val iv=ByteArray(16);val c=input.use{source->
                DataInputStream(source).readFully(iv);val (cipher,mac)=keys(key,Cipher.DECRYPT_MODE,iv)
                sealed.outputStream().use{mac.copy(source,it)}
                check(MessageDigest.isEqual(tag,mac.doFinal())){"交接数据不完整，请从旧 Life 重新交接。"};cipher
            }
            val crypto=QueueCrypto();val extra=linkedMapOf<String,String>()
            var nc=0;var na=0
            DataInputStream(BufferedInputStream(CipherInputStream(sealed.inputStream(),c))).use{data->
                check(data.text()==header && matchesHandoffOwner(s,JSONObject(data.text()))){"交接来源与当前 Life 账号不一致。"}
                val captureSyncAllowed=data.readBoolean()
                db.withTransaction {
                    val dao=db.commands()
                    // An interrupted process may have encrypted a new attachment before its Room transaction committed.
                    File(ctx.noBackupFilesDir,"life-handoff-attachments").listFiles().orEmpty().filter{it.name.startsWith("original-") && it.name.endsWith(".enc")}.forEach{file->
                        val referenced=db.query("SELECT 1 FROM pending_attachments WHERE localPath=? LIMIT 1",arrayOf(file.absolutePath)).use{it.moveToFirst()}
                        if(!referenced)file.delete()
                    }
                    repeat(data.readInt().also{require(it>=0)}) {
                        verify(s);val r=JSONObject(data.text());val id=r.getString("id");val cap=r.getString("cap");val state=r.getString("state")
                        val body=data.text();val parsed=JSONObject(body);check(parsed.getString("protocol")=="shadow.command" && parsed.getString("command_id")==id && parsed.getString("capability")==cap && state in handoffStates)
                        val before=dao.command(id)
                        if(before!=null)check(before.accountId==s.accountId && before.subjectId==s.subjectId && before.capability==cap && queue.commandBody(before)==body){"目标有同编号不同内容的命令，已停止交接。"}
                        else{
                            val inserted=dao.enqueue(PendingCommand(id,s.accountId,s.subjectId,cap,crypto.encryptCommand(s.accountId,s.subjectId,id,body),
                                state=if(state=="uploading")"unknown" else state,attempts=r.getInt("tries"),createdAt=r.getLong("at"),encryptionVersion=1,failureReason=r.getString("reason")))
                            check(inserted>=0);nc++
                        }
                    }
                    repeat(data.readInt().also{require(it>=0)}) {
                        verify(s);val r=JSONObject(data.text());val id=r.getString("id");val cmd=r.getString("cmd");val state=r.getString("state")
                        require(state in handoffStates)
                        val before=dao.attachment(id);val sent=dao.command(cmd)
                        if(before!=null)check(before.accountId==s.accountId && before.subjectId==s.subjectId && before.commandId==cmd &&
                            before.mediaType==r.getString("mime") && before.capturedOn==r.getString("captured") && before.displayName==r.getString("name") &&
                            queue.attachmentMetadata(before).orEmpty()==r.getString("meta")){"目标附件的编号或来源冲突。"}
                        if(sent!=null)check(sent.accountId==s.accountId && sent.subjectId==s.subjectId)
                        val dir=File(ctx.noBackupFilesDir,"life-handoff-attachments");check(dir.isDirectory || dir.mkdirs())
                        val file=File.createTempFile("original-", ".enc",dir);staged+=file
                        val digest=MessageDigest.getInstance("SHA-256")
                        crypto.encryptedAttachmentOutput(s.accountId,s.subjectId,id,file.outputStream()).use{out->
                            val buf=ByteArray(64*1024)
                            while(true){val n=data.readInt();if(n==0)break;require(n in 1..buf.size);data.readFully(buf,0,n);out.write(buf,0,n);digest.update(buf,0,n)}
                        }
                        if(before!=null || sent!=null) {
                            val incoming=digest.digest()
                            if(before!=null && File(before.localPath).isFile){
                                val old=MessageDigest.getInstance("SHA-256")
                                crypto.openAttachmentInput(before,File(before.localPath).inputStream()).use{stream->val b=ByteArray(64*1024);while(true){val n=stream.read(b);if(n<0)break;old.update(b,0,n)}}
                                check(MessageDigest.isEqual(incoming,old.digest())){"目标同编号附件的原件不同。"}
                            }
                            if(sent!=null) {
                                val body=JSONObject(queue.commandBody(sent))
                                val rawHash=incoming.joinToString(""){"%02x".format(it)}
                                val media=r.getString("mime")
                                val oldKey=s.subjectId+":"+rawHash
                                val mimeKey=JSONArray(listOf(s.subjectId,rawHash,media,"original")).toString().replace("\\/","/")
                                val matched=listOf(oldKey,mimeKey).any{ identity->
                                    val asset="assetv_"+digest(identity).take(24)
                                    val expected=attachmentSubmission(cmd,media,r.getString("name"),r.getString("captured"),r.getLong("at"),r.getString("meta"),asset)
                                    body.optString("protocol")=="shadow.command" && body.optString("command_id")==cmd &&
                                        sent.capability==expected.first && body.optString("capability")==expected.first && body.optJSONObject("input")?.toString()==expected.second.toString()
                                }
                                check(matched){"目标已处理的命令与这份原件或附件描述不一致。"}
                            }else check(before!=null && File(before.localPath).isFile){"目标同编号附件原件缺失，请先检查其队列。"}
                            check(file.delete());staged.remove(file)
                        } else {
                            val meta=r.getString("meta")
                            val inserted=dao.enqueueAttachment(PendingAttachment(id,s.accountId,s.subjectId,cmd,file.absolutePath,r.getString("mime"),state=if(state=="uploading")"unknown" else state,
                                attempts=r.getInt("tries"),createdAt=r.getLong("at"),encryptionVersion=1,capturedOn=r.getString("captured"),displayName=r.getString("name"),
                                captureMetadata=if(meta.isEmpty())"" else crypto.encryptLocal(s.accountId,s.subjectId,id,meta),failureReason=r.getString("reason")))
                            check(inserted>=0);na++
                        }
                    }
                    repeat(data.readInt().also{require(it>=0)}) {
                        val k=data.text();check(k.startsWith("draft/") || k in setOf("training/current","display/cards","display/compact","display/hidden","display/references"))
                        require(k.length<=1500 && k !in extra);extra[k]=data.text()
                    }
                    check(data.text()=="complete" && data.read()==-1);verify(s)
                    if(!captureSyncAllowed)check(ctx.getSharedPreferences("activity_capture",0).edit().putBoolean("capture_sync_"+s.accountId,false).commit())
                    verify(s)
                }
                staged.clear()
            }
            verify(s);val prefs=fieldStore();val editor=prefs.edit();val p=prefix(s);var nd=0;var np=0
            val groups=extra.entries.groupBy{if(it.key.startsWith("draft/"))it.key.substringBeforeLast('/') else it.key}
            groups.forEach{(group,entries)->
                val different=entries.any{(k,v)->prefs.getString(p+k,null)?.let{it!=v}==true}
                val version=if(different)"~"+digest(JSONArray(entries.sortedBy{it.key}.map{JSONArray(listOf(it.key,it.value))}).toString()) else ""
                entries.forEach{(k,v)->
                    val target=if(version.isEmpty())p+k else if(k.startsWith("draft/"))p+group+"/"+version+"/"+k.substringAfterLast('/') else p+k+version
                    if(!prefs.contains(target)){editor.putString(target,v);if(k.startsWith("display/"))np++ else nd++}
                }
            }
            check(editor.commit()){"队列已接收，草稿与偏好可按原交接重试。"}
            LocalHandoffCounts(nc,na,nd,np)
        } finally{sealed.delete();staged.forEach{it.delete()}}
    }
}

/** Generate the same submission for the queue worker and an already-processed handoff attachment. */
fun attachmentSubmission(commandId:String,media:String,title:String,date:String,createdAt:Long,metadata:String?,asset:String):Pair<String,JSONObject> {
    if(!metadata.isNullOrEmpty()){
        val recording=JSONObject(metadata)
        return recording.optString("capability","life.register_recording") to (recording.optJSONObject("input") ?: recording).put("asset_version_id",asset)
    }
    val captured=date.ifBlank { Instant.ofEpochMilli(createdAt).atZone(ZoneOffset.UTC).toLocalDate().toString() }
    val image=media.startsWith("image/")
    val tags=JSONArray()
    if(commandId.startsWith("cmd_android_share_")){
        tags.put("losna:process")
        tags.put("losna:batch:"+commandId.removePrefix("cmd_android_share_").substringBeforeLast("_"))
    }
    val source=JSONObject().put("kind",if(image)"image" else "import").put("captured_on",captured).put("asset_version_id",asset)
    return "library.capture" to JSONObject().put("title",title.ifBlank{if(image)"来自 Android 的图片" else "来自 Android 的文件"})
        .put("item_type",if(image)"image" else "document").put("tags",tags).put("source",source)
}

class HandoffReadGrants(private val now:()->Long=android.os.SystemClock::elapsedRealtime) {
    private data class Lease(val file:File,val owner:JSONObject,val generation:Long,val expires:Long)
    private val issued=mutableMapOf<String,Lease>()
    @Synchronized fun offer(file:File,session:ProductSession):String{
        val t=now()
        issued.entries.removeAll{if(it.value.expires<=t){it.value.file.delete();true}else false}
        val token=java.util.UUID.randomUUID().toString()
        issued[token]=Lease(file,handoffOwner(session),session.generation,t+300_000)
        return token
    }
    @Synchronized fun consume(token:String,active:ProductSession?):File{
        val lease=checkNotNull(issued.remove(token)){"交接凭证已过期。"}
        if(active==null || lease.expires<=now() || lease.generation!=active.generation || !matchesHandoffOwner(active,lease.owner)){
            lease.file.delete()
            error("交接账号或授权已变化。")
        }
        return lease.file
    }
}
