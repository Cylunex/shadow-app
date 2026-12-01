package com.shadow.app.life

import android.content.ClipData
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.room.Room
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=ShadowApp::class,instrumentedPackages=["androidx.security.crypto","com.shadow.life"],
    shadows=[TestLifeMasterKeys::class,TestLifeEncryptedPreferences::class,JournalTestKeys::class])
class LifeHandoffTest {
    private val app get()=RuntimeEnvironment.getApplication() as ShadowApp
    private val owner=ProductSession("test-login","test-subject","https://example.com/life","test-token-never-exported",
        "test-issuer-user","https://example.com/issuer","fixture",generation=6)
    private class Device(context:Context,val dir:File):ContextWrapper(context){
        override fun getCacheDir()=File(dir,"cache").apply{mkdirs()}
        override fun getNoBackupFilesDir()=File(dir,"private").apply{mkdirs()}
        override fun getSharedPreferences(name:String,mode:Int)=baseContext.getSharedPreferences(dir.name+name,mode)
    }
    private suspend fun fixture(test:suspend(Device,Device,ShadowDatabase,ShadowDatabase)->Unit)=withContext(Dispatchers.IO){
        val a=Device(app,File(app.cacheDir,"old-"+UUID.randomUUID()));val b=Device(app,File(app.cacheDir,"host-"+UUID.randomUUID()))
        val src=Room.inMemoryDatabaseBuilder(app,ShadowDatabase::class.java).build()
        val dst=Room.inMemoryDatabaseBuilder(app,ShadowDatabase::class.java).build()
        try{test(a,b,src,dst)}finally{src.close();dst.close();a.dir.deleteRecursively();b.dir.deleteRecursively()}
    }
    private val cap="library.capture"
    private fun body(id:String,text:String)=JournalCommand(cap,JSONObject().put("title",text)).envelope(id).toString()
    @Test fun originalQueueBytesOptOutAndPreferencesSurviveRepeatAndChangedDraft()=runBlocking{
        fixture{a,b,src,dst->
            val qs=OfflineQueue(src);val qt=OfflineQueue(dst)
            val send=LocalHandoff(a,src,qs){owner};val receive=LocalHandoff(b,dst,qt){owner.copy(generation=11)}
            val target=owner.copy(generation=11);val id="cmd_android_private_specimen";val fileId="attachment_specimen"
            val text="synthetic private note";val bytes=ByteArray(160000){(it%253).toByte()}
            qs.enqueueCommand(owner,id,cap,body(id,text));src.commands().mark(id,"uploading")
            qs.enqueueCommand(owner.copy(subjectId="different-subject"),"foreign",cap,body("foreign","foreign"))
            val original=File(a.cacheDir,"original.enc")
            qs.enqueueAttachment(owner,fileId,"cmd_android_attachment", "image/png","2026-11-23","receipt",bytes.inputStream(),original)
            a.getSharedPreferences("activity_capture",0).edit().putBoolean("capture_sync_"+owner.accountId,false).commit()
            a.getSharedPreferences("life_today_cards",0).edit().putString("cards:"+owner.accountId,"meals,money").commit()
            a.getSharedPreferences("shadow-life-training-drafts",0).edit().putString(owner.accountId,"first-draft").commit()
            assertEquals(LocalHandoffCounts(1,1,1,1),send.inventory(owner))
            val parcel=send.export(owner,true,a.cacheDir)
            val encoded=parcel.path.readBytes().toString(Charsets.ISO_8859_1)
            assertFalse(encoded.contains(text));assertFalse(encoded.contains(owner.authStateJson));assertFalse(encoded.contains("first-draft"))
            suspend fun read()=receive.receive(target,parcel.path.inputStream(),parcel.key,parcel.tag)
            assertEquals(LocalHandoffCounts(1,1,1,1),read());assertEquals(LocalHandoffCounts(0,0,0,0),read())
            assertEquals("unknown",dst.commands().command(id)!!.state)
            assertEquals(body(id,text),qt.commandBody(dst.commands().command(id)!!));assertNull(dst.commands().command("foreign"))
            val new=dst.commands().attachment(fileId)!!;val reread=ByteArrayOutputStream()
            qt.copyAttachment(new,File(new.localPath).inputStream(),reread)
            assertArrayEquals(bytes,reread.toByteArray());assertTrue(original.isFile)
            assertFalse(b.getSharedPreferences("activity_capture",0).getBoolean("capture_sync_"+owner.accountId,true))
            assertEquals(setOf("training/current","display/cards"),receive.importedFields(target).keys)
            a.getSharedPreferences("shadow-life-training-drafts",0).edit().putString(owner.accountId,"changed-draft").commit()
            val later=send.export(owner,true,a.cacheDir)
            assertEquals(1,receive.receive(target,later.path.inputStream(),later.key,later.tag).drafts)
            assertEquals(setOf("first-draft","changed-draft","meals,money"),receive.importedFields(target).values.toSet())
        }
    }
    @Test fun corruptionWrongSourceAndLateConflictLeaveAllNewRowsUnpublished()=runBlocking{
        fixture{a,b,src,dst->
            val qs=OfflineQueue(src);val qt=OfflineQueue(dst);var current=owner
            val srcStore=LocalHandoff(a,src,qs){owner};val dest=LocalHandoff(b,dst,qt){current}
            qs.enqueueCommand(owner,"first",cap,body("first","first"));qs.enqueueCommand(owner,"last",cap,body("last","original"))
            val p=srcStore.export(owner,false,a.cacheDir);val bytes=p.path.readBytes()
            suspend fun attempt(data:ByteArray,account:ProductSession=owner)=runCatching{dest.receive(account,data.inputStream(),p.key,p.tag)}.isFailure
            assertTrue(attempt(bytes.copyOf().apply{this[lastIndex]=(last()+1).toByte()}));assertTrue(attempt(bytes.copyOf(bytes.size-2)))
            current=owner.copy(subjectId="new-subject");assertTrue(attempt(bytes,current));assertTrue(attempt(bytes,owner))
            current=owner.copy(generation=owner.generation+1);assertTrue(attempt(bytes,owner))
            current=owner;qt.enqueueCommand(owner,"last",cap,body("last","conflict"));assertTrue(attempt(bytes))
            assertNull(dst.commands().command("first"));assertEquals(body("last","conflict"),qt.commandBody(dst.commands().command("last")!!))
        }
    }
    @Test fun onlyTheExactReadLeaseIsValidOnceAndItExpiresOnAccountSwitch(){
        val token=UUID.randomUUID().toString()
        val uri=Uri.parse("content://com.shadow.life.handoff/"+token)
        val result=Intent().setData(uri).apply{clipData=ClipData.newRawUri("handoff",uri)}.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertEquals(uri,verifiedHandoffUri(result))
        for(bad in listOf(Intent(result).addFlags(Intent.FLAG_GRANT_PREFIX_URI_PERMISSION), Intent(result).setData(Uri.parse("content://different/"+token)),
            Intent(result).setData(uri.buildUpon().appendQueryParameter("extra","1").build()),Intent(result).apply{clipData=ClipData.newRawUri("altered",Uri.EMPTY)})){
            assertTrue(runCatching{verifiedHandoffUri(bad)}.isFailure)
        }
        var t=15L;val grants=HandoffReadGrants{t}
        fun file()=File.createTempFile("handoff-fixture-",".sealed",app.cacheDir)
        val one=file();val key=grants.offer(one,owner);assertEquals(one,grants.consume(key,owner));assertTrue(runCatching{grants.consume(key,owner)}.isFailure);one.delete()
        val expired=file();val old=grants.offer(expired,owner);t+=300001
        assertTrue(runCatching{grants.consume(old,owner)}.isFailure);assertFalse(expired.exists())
        val other=file();val changed=grants.offer(other,owner)
        assertTrue(runCatching{grants.consume(changed,owner.copy(subjectId="other"))}.isFailure);assertFalse(other.exists())
        assertFalse(handoffTrusted(app,"another.package"))
    }
    @Test fun restoredMealRetainsNutrientsReferenceAndOriginalSource(){
        val row=JSONArray(listOf("测试菜","200","g","208","10","5","30",JSONObject().put("food_ref_id","food_specimen").put("evidence_note","标签").toString()))
        val group=handoffGroups(mapOf("draft/capture/Meal//mealRows" to JSONArray().put(row).toString(),"draft/capture/Meal//date" to "2026-11-25")).single()
        assertTrue(group.canResume)
        val payload=group.mealDraft(JSONObject());val food=payload.getJSONArray("foods").getJSONObject(0)
        assertEquals("food_specimen",food.getString("food_ref_id"));assertEquals("5",food.getString("fat_g"));assertEquals("30",food.getString("carb_g"));assertEquals("标签",food.getString("evidence_note"))
        assertEquals(group.command(owner),group.command(owner.copy(generation=owner.generation+2)));assertNotEquals(group.command(owner),group.command(owner.copy(subjectId="another")))
    }
}
