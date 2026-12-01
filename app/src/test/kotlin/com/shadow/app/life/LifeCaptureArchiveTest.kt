package com.shadow.app.life

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.work.Configuration
import androidx.work.WorkManager
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.ShadowApp
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.Base64
import java.util.zip.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=ShadowApp::class,instrumentedPackages=["androidx.security.crypto","com.shadow.life"],
    shadows=[TestLifeMasterKeys::class,TestLifeEncryptedPreferences::class,JournalTestKeys::class])
class LifeCaptureArchiveTest{
    private val day=LocalDate.parse("2026-10-30")
    @Test fun realLifeExportReadsBackFromSafAndOnlySelectedAudioIsRestoredToTheScopedEncryptedQueue()=runBlocking{
        val app=RuntimeEnvironment.getApplication() as ShadowApp
        if(!WorkManager.isInitialized())WorkManager.initialize(app,Configuration.Builder().build())
        val owner=testLifeSession(app,"capture-archivist").copy(issuer="https://issuer.example",environmentId="test")
        app.sessions.save(owner)
        val fixture=JSONObject(javaClass.getResourceAsStream("/LifeCaptureExport.json")!!.bufferedReader().use{it.readText()})
        val page=fixture.getJSONObject("page")
        val uri=Uri.parse("content://synthetic.capture.archive/document")
        val disk=File.createTempFile("synthetic-archive",".zip",app.cacheDir)
        val resolver=object:ContentProvider(){
            override fun onCreate()=true
            override fun openFile(uri:Uri,mode:String)=ParcelFileDescriptor.open(disk,ParcelFileDescriptor.parseMode(mode))
            override fun getType(uri:Uri)="application/zip"
            override fun query(uri:Uri,projection:Array<out String>?,selection:String?,args:Array<out String>?,order:String?):Cursor?=null
            override fun delete(uri:Uri,selection:String?,args:Array<out String>?)=0
            override fun insert(uri:Uri,values:ContentValues?):Uri?=null
            override fun update(uri:Uri,values:ContentValues?,selection:String?,args:Array<out String>?)=0
        }
        resolver.attachInfo(app,android.content.pm.ProviderInfo().apply{authority=uri.authority})
        ShadowContentResolver.registerProviderInternal(requireNotNull(uri.authority),resolver)
        val caps=setOf("life.restore_activities","life.restore_recording","life.restore_screenshot")
        try{
            val first=JSONObject(page.toString()).put("items",JSONArray().put(page.travelRows("items").first())).put("next_before_id",page.travelRows("items").first().getString("id"))
            val second=JSONObject(page.toString()).put("items",JSONArray().put(page.travelRows("items").last()))
            exportCaptureZip(app,owner,uri,day,day.plusDays(1),ZoneId.of("UTC"),true,{if(it==null)first else second}){a,out->
                out.write(Base64.getDecoder().decode(fixture.getJSONObject("assets").getString(a.id)))
            }
            val saved=disk.readBytes()
            val preview=inspectCaptureArchive(app,owner,uri)
            assertEquals(2,preview.count);assertTrue(preview.bound);val audio=preview.originals.single{it.mime=="audio/wav"}
            // Mutate only one asset: both directions must validate the manifest against the original.
            val broken=ByteArrayOutputStream()
            ZipOutputStream(broken).use{out->ZipInputStream(saved.inputStream()).use{input->while(true){
                val member=input.nextEntry?:break;val bytes=input.readBytes()
                if(member.name==audio.path)bytes[0]=(bytes[0].toInt() xor 1).toByte()
                out.putNextEntry(ZipEntry(member.name));out.write(bytes);out.closeEntry()
            }}}
            disk.writeBytes(broken.toByteArray())
            assertThrows(IllegalStateException::class.java){runBlocking{restoreCaptureZip(app,owner,uri,preview,setOf(audio.id),caps)}}
            val dao=app.database.commands();assertTrue(dao.pendingAttachments(owner.accountId,owner.subjectId,10).isEmpty())
            assertTrue(dao.pending(owner.accountId,owner.subjectId,10).isEmpty())
            disk.writeBytes(saved)
            repeat(2){restoreCaptureZip(app,owner,uri,preview,setOf(audio.id),caps)}
            val pending=dao.pending(owner.accountId,owner.subjectId,10).single()
            val body=JSONObject(app.queue.commandBody(pending));assertEquals("life.restore_activities",body.getString("capability"))
            val restored=body.getJSONObject("input").travelRows("items").single();assertEquals("screen_text",restored.getString("kind"))
            assertFalse(body.getJSONObject("input").has("record_expenses"))
            val attachment=dao.pendingAttachments(owner.accountId,owner.subjectId,10).single()
            val metadata=JSONObject(app.queue.attachmentMetadata(attachment)!!)
            assertEquals("life.restore_recording",metadata.getString("capability"))
            assertEquals("测试片段",metadata.getJSONObject("input").travelRows("spans").single().getString("text"))
            val result=ByteArrayOutputStream();File(attachment.localPath).inputStream().use{app.queue.copyAttachment(attachment,it,result)}
            assertArrayEquals(Base64.getDecoder().decode(fixture.getJSONObject("assets").getString(audio.id)),result.toByteArray())
            assertFalse(File(attachment.localPath).readBytes().contentEquals(result.toByteArray()))
            val other=testLifeSession(app,"another-archivist").copy(issuer="https://issuer.example",environmentId="test");app.sessions.save(other)
            assertThrows(IllegalStateException::class.java){runBlocking{inspectCaptureArchive(app,other,uri)}}
            assertTrue(dao.pending(other.accountId,other.subjectId,10).isEmpty())
        }finally{disk.delete()}
    }
}
