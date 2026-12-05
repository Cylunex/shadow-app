package com.shadow.app.life

import androidx.work.WorkManager
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.ShadowApp
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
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
class LifeMealPhotoRecipeTest {
    @Test fun jsonLdPortionsAndCompleteRevisionsKeepUnchangedIngredientFacts(){
        val recipe=recipeFromJsonLd("""{"@graph":[{"@type":["Recipe"],"name":"拌豆腐","recipeYield":"4 份","recipeIngredient":["200 g 豆腐","少许盐"],"recipeInstructions":[{"@type":"HowToSection","name":"备料","itemListElement":[{"@type":"HowToStep","text":"切块"}]},{"text":"拌匀"}],"url":"https://example.com/food"}]}""","")
        assertEquals("200",recipe.ingredients[0].quantity);assertEquals("少许盐",recipe.ingredients[1].name)
        assertEquals("100",recipePortion("200","4","2"));assertNull(recipePortion("200","4","-2"));assertEquals("备料\n切块\n拌匀",recipe.value("instructions"))
        val source=JSONObject("""{"id":"recipe_original","title":"拌豆腐","servings":"4","revision":3,"state":"active","source_url":"https://example.com/food","instructions":"切块","items":[]}""")
        val original=JSONObject("""{"name":"豆腐","food_ref_id":"food_original","quantity":"200","unit":"g","calcium_mg":"40","estimate":true,"evidence_note":"参考标签"}""")
        source.getJSONArray("items").put(JSONObject().put("position",0).put("snapshot",original))
        val draft=recipe.copy(baseId="recipe_original",revision=3,ingredients=listOf(KitchenIngredient.from(original).copy(quantity="160")))
            .field("url","").field("state","archived")
        val input=KitchenDraft.restore(draft.saved()).command(source,ZoneId.of("Asia/Shanghai")).input
        assertEquals(3,input.getInt("expected_revision"));assertEquals("archived",input.getString("state"));assertTrue(input.isNull("source_url"))
        val kept=input.getJSONArray("items").getJSONObject(0)
        assertEquals(1,input.getJSONArray("items").length());assertEquals("160",kept.getString("quantity"));assertEquals("40",kept.getString("calcium_mg"))
        assertEquals("food_original",kept.getString("food_ref_id"));assertEquals("参考标签",kept.getString("evidence_note"))
        assertTrue(runCatching { draft.command(source.put("revision",4),ZoneId.of("Asia/Shanghai")) }.isFailure)
    }
    @Test fun mealConsumptionPercentPreservesOldDraftsAndSendsAValidatedFraction() {
        val draft = JSONObject().put("name", "豆腐").put("consumed_fraction", "0.375001")
        assertEquals("37.5001", mealConsumptionPercent(draft))
        assertEquals("0.375001", mealFoodInput(draft).getString("consumed_fraction"))
        draft.put("consumed_percent", "75")
        assertEquals("0.75", mealFoodInput(draft).getString("consumed_fraction"))
        draft.put("consumed_percent", "0")
        assertEquals("0", mealFoodInput(draft).getString("consumed_fraction"))
        draft.put("consumed_percent", "100.0001")
        assertThrows(IllegalArgumentException::class.java) { mealFoodInput(draft) }
        draft.put("consumed_percent", "")
        assertFalse(mealFoodInput(draft).has("consumed_fraction"))
    }

    @Test fun offlinePhotoIsEncryptedRecoveredByOwnerAndEnqueuedExactlyOnce()=runBlocking {
        val app=RuntimeEnvironment.getApplication() as ShadowApp
        if (!WorkManager.isInitialized()) WorkManager.initialize(app, androidx.work.Configuration.Builder().build())
        val bytes=byteArrayOf(0xff.toByte(),0xd8.toByte(),0xff.toByte())+"synthetic-photo-specimen".toByteArray()
        val count=AtomicInteger()
        ServerSocket(0,8,InetAddress.getByName("127.0.0.1")).use{server->
            val worker=thread(isDaemon=true){
                try{while(!server.isClosed)server.accept().use{c->
                    val input=c.getInputStream().buffered()
                    fun line():String {val s=StringBuilder();while(true){val n=input.read();if(n<0 || n==10)break;if(n!=13)s.append(n.toChar())};return s.toString()}
                    val req=line();val headers=generateSequence(::line).takeWhile(String::isNotEmpty).map{it.substringBefore(':').lowercase() to it.substringAfter(':').trim()}.toMap()
                    val size=headers["content-length"]?.toInt()?:0
                    val body=java.io.DataInputStream(input).let{s->ByteArray(size).also{s.readFully(it)}}
                    val ok=req.startsWith("POST /api/assets ") && body.contentEquals(bytes) && headers["content-type"]=="image/jpeg"
                    if(ok)count.incrementAndGet()
                    val out=(if(ok)JSONObject().put("protocol","shadow.asset").put("asset_id","asset_photo").put("asset_version_id","assetv_photo").put("bytes",bytes.size)
                        .put("media_type","image/jpeg").put("sha256",importHash(bytes)).toString() else "{}").toByteArray()
                    c.getOutputStream().apply{write("HTTP/1.1 ${if(ok)"201 Created" else "404 Not Found"}\r\nContent-Length: ${out.size}\r\nConnection: close\r\n\r\n".toByteArray());write(out);flush()}
                }}catch(closed:SocketException){if(!server.isClosed)throw closed}
            }
            val o=testLifeSession(app,"meal-photo").copy(apiBase="http://127.0.0.1:${server.localPort}");app.sessions.save(o)
            val vault=MealPhotoVault(app);val photo=vault.store(o,bytes.inputStream());val id=journalCommandId(UUID.randomUUID().toString())
            val cmd=JournalCommand("life.attach_meal_source",JSONObject().put("meal_id","meal_target").put("expected_meal_revision",2)
                .put("source",JSONObject().put("kind","image").put("captured_on","2026-11-30").put("asset_version_id","assetv_pending_photo")).put("role","meal_photo"))
            vault.prepare(o,id,photo,cmd);assertTrue(vault.staged(o,id))
            val local=app.noBackupFilesDir.resolve("meal-photos").walkTopDown().filter{it.isFile}.toList()
            assertTrue(local.isNotEmpty());assertTrue(local.none{it.readBytes().toString(Charsets.ISO_8859_1).contains("synthetic-photo-specimen") || it.readBytes().toString(Charsets.ISO_8859_1).contains("meal_target")})
            val other=testLifeSession(app,"meal-photo-other");MealPhotoVault.recoverActive(app)
            assertFalse(vault.staged(other,id));assertTrue(runCatching{vault.transfer(o,id)}.isFailure)
            val restored=testLifeSession(app,"meal-photo").copy(apiBase=o.apiBase);app.sessions.save(restored)
            MealPhotoVault.recoverActive(app)
            assertTrue(WorkManager.getInstance(app).getWorkInfosForUniqueWork("meal-photo-$id-${restored.generation}").get().isNotEmpty())
            vault.transfer(restored,id);vault.transfer(restored,id)
            assertEquals(1,count.get());assertFalse(vault.staged(o,id))
            val row=app.database.commands().command(id)!!;val input=JSONObject(app.queue.commandBody(row)).getJSONObject("input")
            assertEquals("assetv_photo",input.getJSONObject("source").getString("asset_version_id"));assertEquals("meal_target",input.getString("meal_id"));assertEquals(2,input.getInt("expected_meal_revision"))
            server.close();worker.join(1000)
        }
    }
}
