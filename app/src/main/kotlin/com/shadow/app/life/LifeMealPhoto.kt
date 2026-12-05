package com.shadow.app.life

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.AtomicFile
import android.util.LruCache
import androidx.core.content.FileProvider
import androidx.work.*
import com.shadow.life.PendingAttachment
import com.shadow.life.ProductSession
import com.shadow.life.QueueCrypto
import com.shadow.life.ShadowApp
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

private const val PHOTO_MAX = 20*1024*1024
private val mealPhotoCommand = Regex("cmd_shadow_journal_[0-9a-f]{32}")

internal fun mealPhotoWorkName(id: String, generation: Long) = "meal-photo-$id-$generation"

private data class MealThumbnailKey(
    val accountId: String, val subjectId: String, val generation: Long, val apiBase: String, val imageId: String, val maxEdge: Int,
)

private val mealThumbnails = object : LruCache<MealThumbnailKey, Bitmap>(8 * 1024 * 1024) {
    override fun sizeOf(key: MealThumbnailKey, value: Bitmap): Int = value.allocationByteCount
}

internal suspend fun readMealPhoto(app: ShadowApp, owner: ProductSession, id: String, maxEdge: Int): Bitmap {
    val key = MealThumbnailKey(owner.accountId, owner.subjectId, owner.generation, owner.apiBase, mealIdValue(id), maxEdge)
    if (maxEdge <= 512) {
        withContext(Dispatchers.IO) { app.checkLifeAccount(owner) }
        mealThumbnails.get(key)?.let { return it }
    }
    val job = currentCoroutineContext()
    val byteLimit = 32L * 1024 * 1024
    return readLifeApi(app, owner, "/api/assets/${key.imageId}/preview", onHeaders = { length, _ ->
        check(length <= byteLimit) { "此图片超过本机预览大小。" }
    }) { stream ->
        val path = File.createTempFile("meal-preview-", ".part", app.cacheDir)
        try {
            RandomAccessFile(path, "rw").use { file ->
                check(path.delete()) { "无法打开图片预览。" }
                val buffer = ByteArray(8192)
                while (true) {
                    job.ensureActive()
                    val size = stream.read(buffer)
                    if (size < 0) break
                    check(file.length() + size <= byteLimit) { "此图片超过本机预览大小。" }
                    file.write(buffer, 0, size)
                }
                file.seek(0)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFileDescriptor(file.fd, null, bounds)
                check(bounds.outWidth > 0 && bounds.outHeight > 0) { "此原件无法作为图片预览。" }
                var sampleSize = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sampleSize > maxEdge) sampleSize *= 2
                file.seek(0)
                checkNotNull(BitmapFactory.decodeFileDescriptor(file.fd, null, BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                })) { "无法显示此图片。" }
            }
        } finally { path.delete() }
    }.also { if (maxEdge <= 512) mealThumbnails.put(key, it) }
}

internal fun mealPhotoMime(bytes:ByteArray):String {
    fun starts(vararg s:Int)=s.size<=bytes.size && s.indices.all{(bytes[it].toInt() and 255)==s[it]}
    return when {
        starts(0xff,0xd8,0xff)->"image/jpeg"
        starts(137,80,78,71,13,10,26,10)->"image/png"
        bytes.size>=12 && String(bytes,0,4,Charsets.US_ASCII)=="RIFF" && String(bytes,8,4,Charsets.US_ASCII)=="WEBP"->"image/webp"
        else->error("请选择 JPEG、PNG 或 WebP 餐照。")
    }
}
internal class MealPhotoVault(private val app:ShadowApp) {
    private val crypto=QueueCrypto()
    private val base=File(app.noBackupFilesDir,"meal-photos")
    private fun directory(o:ProductSession):File {
        val identity=importHash((o.accountId+"\u0000"+o.subjectId+"\u0000"+o.apiBase).toByteArray())
        return File(base,identity).also{check(it.isDirectory || it.mkdirs())}
    }
    private fun photo(o:ProductSession,id:String)=File(directory(o),UUID.fromString(id).toString()+".image")
    private fun job(o:ProductSession,id:String)=File(directory(o),id.also{require(mealPhotoCommand.matches(it))}+".job")
    fun store(o:ProductSession,input:InputStream):String {
        app.checkLifeAccount(o)
        val bytes=input.use{importBytes(it,PHOTO_MAX)};mealPhotoMime(bytes)
        val id=UUID.randomUUID().toString();val path=photo(o,id)
        try {
            crypto.encryptAttachment(o.accountId,o.subjectId,id,bytes.inputStream(),path.outputStream())
            app.checkLifeAccount(o);return id
        }catch(e:Exception){path.delete();throw e}
    }
    fun removeDraft(o:ProductSession,id:String){photo(o,id).delete()}
    fun activeCommands(o:ProductSession):Set<String> {
        app.checkLifeAccount(o)
        return requireNotNull(directory(o).list()).mapTo(mutableSetOf()) { it.removeSuffix(".bak").removeSuffix(".job") }
            .filterTo(mutableSetOf()) { mealPhotoCommand.matches(it) }
    }
    fun staged(o:ProductSession,id:String)=job(o,id).let { it.isFile || File(it.path+".bak").isFile }
    fun prepare(o:ProductSession,commandId:String,image:String,cmd:JournalCommand) {
        app.checkLifeAccount(o);require(cmd.capability in listOf("life.record_meal","life.attach_meal_source"))
        require(photo(o,image).isFile){"这张餐照已不存在，请重新选择。"}
        val f=AtomicFile(job(o,commandId))
        val body=JSONObject().put("image",image).put("cap",cmd.capability).put("input",cmd.input).toString()
        if(f.baseFile.exists()){
            check(crypto.decryptLocal(o.accountId,o.subjectId,commandId,f.readFully().toString(Charsets.UTF_8))==body){"此提交已入队，请查看原回执。"}
        }else{
            val stream=f.startWrite()
            try{stream.write(crypto.encryptLocal(o.accountId,o.subjectId,commandId,body).toByteArray());f.finishWrite(stream)}
            catch(e:Throwable){f.failWrite(stream);throw e}
        }
    }
    suspend fun transfer(o:ProductSession,id:String){
        app.checkLifeAccount(o)
        val file=job(o,id)
        val command=app.database.commands().command(id)
        if(command!=null){
            check(command.accountId==o.accountId && command.subjectId==o.subjectId && command.capability in listOf("life.record_meal","life.attach_meal_source"))
            if(file.exists()) {
                val frozen=read(o,id)
                val actual=JSONObject(app.queue.commandBody(command)).getJSONObject("input")
                val version=mealIdValue(actual.getJSONObject("source").getString("asset_version_id"))
                val expected=frozen.getJSONObject("input").apply { getJSONObject("source").put("asset_version_id",version) }
                check(command.capability==frozen.getString("cap") && expected.toString()==actual.toString())
                complete(o,id)
            }
            return
        }
        val info=read(o,id)
        val local=info.getString("image");val path=photo(o,local)
        val att=PendingAttachment(local,o.accountId,o.subjectId,id,path.path,"image/jpeg",encryptionVersion=1)
        val bytes=path.inputStream().use{encrypted->crypto.openAttachmentInput(att,encrypted).use{importBytes(it,PHOTO_MAX)}}
        val mime=mealPhotoMime(bytes);val version=uploadImportAsset(app,o,bytes,importHash(bytes),mime)
        val body=info.getJSONObject("input")
        val source=body.getJSONObject("source");check(source.getString("kind")=="image" && source.getString("asset_version_id")=="assetv_pending_photo")
        source.put("asset_version_id",version)
        AndroidLifeJournalStore(app).enqueue(o,id,JournalCommand(info.getString("cap"),body))
        complete(o,id)
    }
    private fun read(o:ProductSession,id:String):JSONObject {
        app.checkLifeAccount(o)
        return JSONObject(crypto.decryptLocal(o.accountId,o.subjectId,id,AtomicFile(job(o,id)).readFully().toString(Charsets.UTF_8)))
    }
    private fun complete(o:ProductSession,id:String){val f=read(o,id);photo(o,f.getString("image")).delete();AtomicFile(job(o,id)).delete()}
    fun recover(o:ProductSession){
        app.checkLifeAccount(o)
        val files=directory(o).listFiles().orEmpty()
        var allJobsReadable=true
        val protected=mutableSetOf<String>()
        for(f in files.filter{it.extension=="job" || it.name.endsWith(".job.bak")}) {
            val id=f.name.substringBefore('.');if(mealPhotoCommand.matches(id)){
                val image=runCatching{read(o,id).getString("image")}.getOrNull()
                if(image!=null)protected.add(image) else allJobsReadable=false
                schedule(app,o,id)
            }
        }
        if(allJobsReadable) files.filter{it.extension=="image" && it.nameWithoutExtension !in protected && System.currentTimeMillis()-it.lastModified()>7*86_400_000L}.forEach(File::delete)
    }
    companion object {
        suspend fun recoverActive(app:ShadowApp)=withContext(Dispatchers.IO) {
            try { app.sessions.active()?.let { MealPhotoVault(app).recover(it) } }
            catch(c:CancellationException){ throw c }
            catch(_:Exception){ /* Retry on the next verified foreground session or when opening meals. */ }
        }
        fun schedule(app:Context,o:ProductSession,id:String){
            require(mealPhotoCommand.matches(id))
            val request=OneTimeWorkRequestBuilder<LifeMealPhotoWorker>().setInputData(workDataOf("cmd" to id,"generation" to o.generation,"owner" to o.accountId,"subject" to o.subjectId,"base" to o.apiBase))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(app).enqueueUniqueWork(mealPhotoWorkName(id, o.generation),ExistingWorkPolicy.KEEP,request)
        }
        fun cameraFile(context:Context,name:String):File {
            require(name==UUID.fromString(name).toString())
            val dir=File(context.cacheDir,"meal-camera");check(dir.isDirectory || dir.mkdirs());return File(dir,"$name.jpg")
        }
        fun camera(context:Context,name:String):Uri {
            val f=cameraFile(context,name);check(f.createNewFile())
            val cleanup=OneTimeWorkRequestBuilder<MealCameraCleanupWorker>().setInputData(workDataOf("name" to name)).setInitialDelay(1,TimeUnit.HOURS).build()
            WorkManager.getInstance(context).enqueue(cleanup)
            return FileProvider.getUriForFile(context,context.packageName+".results",f)
        }
    }
}
class MealCameraCleanupWorker(c:Context,p:WorkerParameters):CoroutineWorker(c,p){
    override suspend fun doWork():Result=withContext(Dispatchers.IO){
        val f=MealPhotoVault.cameraFile(applicationContext,inputData.getString("name")?:return@withContext Result.failure())
        if(!f.exists() || f.delete())Result.success() else Result.retry()
    }
}
class LifeMealPhotoWorker(c:Context,p:WorkerParameters):CoroutineWorker(c,p) {
    override suspend fun doWork():Result=withContext(Dispatchers.IO){
        val app=applicationContext as ShadowApp
        val o=app.sessions.active()
        // WorkManager can resume this encrypted job when the original business identity returns.
        if(o==null || o.accountId!=inputData.getString("owner") || o.subjectId!=inputData.getString("subject") || o.apiBase!=inputData.getString("base") || inputData.getLong("generation",o.generation)!=o.generation)return@withContext Result.success()
        val id=inputData.getString("cmd")?:return@withContext Result.failure()
        try{MealPhotoVault(app).transfer(o,id);Result.success()}
        catch(c:CancellationException){throw c}
        catch(e:Exception){if(runAttemptCount<5)Result.retry() else Result.failure(workDataOf("error" to "未完成餐照上传，可按原提交重试。"))}
    }
}
