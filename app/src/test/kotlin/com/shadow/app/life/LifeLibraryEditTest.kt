package com.shadow.app.life

import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.ShadowApp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ShadowApp::class, instrumentedPackages = ["androidx.security.crypto", "com.shadow.life"],
    shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class, JournalTestKeys::class])
class LifeLibraryEditTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as ShadowApp
    private val id = "library_reading"
    private fun data() = JSONObject("""{"item":{"id":"library_reading","state":"active","current_revision":2,"title":"旅行路线"},
        "revisions":[{"item_id":"library_reading","revision":2,"text":"从古城出发","url":"https://example.com/trip","tags":["地图"]}],
        "sources":[],"annotations":[],"reading_state":null}""")

    @Test fun revisionKeepsTagsAndOriginalsAndNotesAndProgressReferToAnExactRevision() {
        val article = LifeLibraryLink(id, 2).resolve(data())
        val revision = LibraryEdit(LibraryAction.Revise, 2, title = "旅行路线", text = "到达西门", url = "https://example.com/trip")
        val command = revision.command(id, article)
        assertEquals("library.revise", command.capability)
        assertEquals(2, command.input.getInt("expected_revision"))
        assertEquals("地图", command.input.getJSONArray("tags").getString(0))
        assertEquals("https://example.com/trip", command.input.getString("url"))
        assertFalse(command.input.has("source_id"))
        assertFalse(command.input.has("category"))
        assertThrows(IllegalArgumentException::class.java) { revision.copy(revision = 3).command(id,article) }
        assertThrows(IllegalArgumentException::class.java) { revision.copy(url = "file:///tmp/x").command(id,article) }
        val progress = LibraryEdit(LibraryAction.Position,2,0,3).command(id,article).input
        assertEquals(3.0 / 5, progress.getDouble("progress"), 0.0)
        assertEquals("active", progress.getString("state"))
        assertEquals("text_offset", progress.getJSONObject("locator").getString("kind"))
        val note = LibraryEdit(LibraryAction.Note,2,0,3,note = "带地图").command(id,article).input
        assertEquals(2, note.getJSONObject("anchor").getInt("item_revision"))
        assertEquals(3, note.getJSONObject("anchor").getInt("end"))
        assertThrows(IllegalArgumentException::class.java) { LibraryEdit(LibraryAction.Note,2,4,6,note = "超界").command(id, article) }
        assertThrows(IllegalStateException::class.java) { LifeLibraryLink(id,1).resolve(data()) }
        val foreign = data().put("reading_state",progress.put("item_id","library_other"))
        assertThrows(IllegalStateException::class.java) { LifeLibraryLink(id,null).resolve(foreign) }
        val text = "中".repeat(899) + "😀\n" + "尾".repeat(1200)
        val chunks = libraryParts(text)
        assertEquals(text,chunks.joinToString("") { it.text })
        val reading = "第一段。\r\n\r\n第二段😀。"
        val paragraphs = libraryParts(reading)
        assertEquals(listOf("第一段。\r\n\r\n", "第二段😀。"), paragraphs.map { it.text })
        val anchored = LibraryNote("note_next", "从这里继续", 2, paragraphs.last().offset, reading.length)
        assertEquals(1, anchored.textPart(article.copy(text = reading), paragraphs))
        assertEquals("第二段😀。", reading.substring(requireNotNull(anchored.textRange(article.copy(text = reading)))))
        assertTrue(chunks.all { !Character.isLowSurrogate(it.text.first()) && !Character.isHighSurrogate(it.text.last()) &&
            text.substring(it.offset,it.offset + it.text.length) == it.text })
    }

    @Test fun originalRemainsSeekableWithoutANameAndRefusesWritesIfUnlinkFails() {
        val path = File.createTempFile("original-test-", ".part", app.cacheDir)
        OriginalFile(app) { path }.use { file ->
            assertFalse(path.exists())
            file.contents.writeInt(42)
            file.rewind()
            assertEquals(42, file.contents.readInt())
        }
        val blocked = File.createTempFile("original-test-", ".part", app.cacheDir)
        try {
            val denied = object : File(blocked.path) {
                override fun delete() = false
            }
            assertThrows(IllegalStateException::class.java) {
                OriginalFile(app) { denied }.use { it.contents.writeInt(42) }
            }
            assertEquals(0L, blocked.length())
        } finally {
            blocked.delete()
        }
    }

    @Test fun pdfNotesAndPositionsRetainTheFixedOriginalRevisionAndOfferOnlyValidSourceAnchors() {
        val report=data()
        report.getJSONObject("item").put("source_id","source_synthetic")
        val asset=JSONObject().put("id","asset_pdf1").put("media_type","application/pdf").put("byte_size",44).put("sha256","f".repeat(64))
        report.getJSONArray("sources").put(JSONObject().put("asset",asset).put("source",JSONObject()
            .put("id","source_synthetic").put("asset_version_id","asset_pdf1").put("kind","import").put("captured_on","2026-11-30")))
        val first=LifeLibraryLink(id,2).resolve(report)
        val pdf=LibraryPdfPlace("asset_pdf1",3)
        val note=LibraryEdit(LibraryAction.Note,2,note="页中复核",pdf=pdf,pages=8)
        assertEquals(note,LibraryEdit.restore(note.persisted()))
        val anchor=note.command(id,first).input.getJSONObject("anchor")
        report.getJSONArray("annotations").put(JSONObject().put("item_id",id).put("id","annotation_pdf").put("note","页中复核").put("anchor",anchor))
        val reading=note.copy(action=LibraryAction.Position).command(id,first).input
        report.put("reading_state",reading)
        val restored=LifeLibraryLink(id,2).resolve(report)
        assertEquals(pdf,restored.notes.single().pdf); assertEquals(pdf,restored.reading?.pdf)
        assertEquals(37.5,restored.reading!!.progress * 100,0.0)
        assertEquals("2026-11-30",restored.sources.single().date)
        assertEquals("asset_pdf1",restored.primaryOriginal)
        assertEquals("asset_pdf1",LibraryEdit(LibraryAction.Recognize,2,processor="fixture").command(id,restored).input.getString("source_asset_version_id"))
        assertThrows(IllegalArgumentException::class.java){note.copy(pdf=pdf.copy(asset="asset_foreign")).command(id,first)}
        assertThrows(IllegalArgumentException::class.java){note.copy(pdf=pdf.copy(page=9)).command(id,first)}
        val parts=libraryParts(first.text!!)
        assertEquals(0,LibraryNote("note_bound","这里",2,1,4).textPart(first,parts))
        assertNull(LibraryNote("note_old","旧内容",1,1,4).textPart(first,parts))
        assertNull(LibraryNote("note_bad","越界",2,1,99).textPart(first,parts))
        assertThrows(IllegalStateException::class.java){LifeLibraryLink(id,1).resolve(report)}
        assertEquals("2",LifeReferenceActivity.forAccount(app,id,"account","subject",2,3).data!!.getQueryParameter("revision"))
    }

    private fun waitText(text: String) {
        val limit = System.nanoTime() + 9_000_000_000L
        do {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            if (compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()) return
            Thread.sleep(10)
        } while (System.nanoTime() < limit)
        fail("找不到 $text " + compose.onRoot().printToString())
    }

    @Test fun savesANativeNoteOnceAndReadsTheRealAnnotationAfterRecreation() {
        val noted = AtomicBoolean(false)
        ServerSocket(0,8,InetAddress.getByName("127.0.0.1")).use { server ->
            val owner = testLifeSession(app,"library_reader").copy(apiBase = "http://127.0.0.1:${server.localPort}")
            app.sessions.save(owner)
            val thread = thread(isDaemon = true) {
                while (!server.isClosed) try {
                    server.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader()
                        val path = reader.readLine()?.split(" ")?.getOrNull(1) ?: return@use
                        while (!reader.readLine().isNullOrEmpty()) Unit
                        val json = when(path) {
                            "/api/capabilities" -> JSONObject().put("subject_id",owner.subjectId)
                                .put("capabilities",JSONArray().put(JSONObject().put("name","library.annotate")))
                            "/api/library/items/$id" -> data().apply {
                                getJSONArray("sources").put(JSONObject(
                                    """{"source":{"kind":"document","asset_version_id":"assetv_sample"},
                                        "asset":{"id":"assetv_sample","media_type":"application/octet-stream","byte_size":2048,"sha256":"fixture"}}"""
                                ))
                                if (noted.get()) getJSONArray("annotations").put(JSONObject().put("id","annotation_reading")
                                    .put("item_id",id).put("note","带地图").put("anchor",JSONObject().put("item_revision",2)))
                            }
                            else -> null
                        }
                        val bytes = json?.toString()?.toByteArray() ?: ByteArray(0)
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 ${if (json == null) "404 Not Found" else "200 OK"}\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(bytes); flush()
                        }
                    }
                } catch (e: SocketException) { if (!server.isClosed) throw e }
            }
            val store = AndroidLifeJournalStore(app)
            runBlocking { store.submissions(owner).first() }
            ActivityScenario.launch<LifeReferenceActivity>(LifeReferenceActivity.forAccount(app,id,owner.accountId,owner.subjectId)).use { scenario ->
                waitText("写笔记")
                compose.onNodeWithText("修订资料").assertDoesNotExist()
                compose.onNodeWithText("原件与来源").performClick()
                compose.onNodeWithText("查看原件 ·", substring = true).performClick()
                compose.onNodeWithText("资料原件").assertIsDisplayed()
                compose.onNodeWithContentDescription("返回资料").performClick()
                waitText("原始来源")
                compose.onNodeWithText("查看原件 ·", substring = true).performClick()
                compose.onNodeWithText("资料原件").assertIsDisplayed()
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                waitText("原始来源")
                compose.onNodeWithText("正文").performClick()
                compose.onNodeWithText("写笔记").performClick()
                compose.onNodeWithText("笔记内容").performTextInput("带地图")
                scenario.recreate()
                waitText("带地图")
                compose.onNodeWithText("保存").performClick()
                waitText("按原请求重试")
                scenario.recreate()
                waitText("按原请求重试")
                val row = runBlocking { app.database.commands().command(store.submissions(owner).first().single().commandId)!! }
                val input = JSONObject(app.queue.commandBody(row)).getJSONObject("input")
                assertEquals(id, input.getString("item_id"))
                assertEquals("带地图", input.getString("note"))
                assertEquals(owner.subjectId, row.subjectId)
                noted.set(true)
                val receipt = JSONObject().put("command_id",row.commandId).put("capability","library.annotate")
                    .put("status","committed").put("actual_values",JSONObject().put("item_id",id).put("library_annotation_id","annotation_reading"))
                    .put("resources",JSONArray().put(JSONObject().put("type","library_annotation").put("id","annotation_reading").put("revision",1)))
                runBlocking { app.queue.commit(row,receipt.toString()) }
                waitText("重新读取资料")
                compose.onNodeWithText("重新读取资料").performClick()
                waitText("阅读笔记 1")
                compose.onNodeWithText("阅读笔记 1").performClick()
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("带地图"))
                compose.onNodeWithText("带地图").assertIsDisplayed()
                testLifeSession(app,"other_reader")
                scenario.recreate()
                waitText("生活账号已切换，请从当前账号重新打开资料。")
                compose.onNodeWithText("带地图").assertDoesNotExist()
            }
            server.close()
            thread.join(1000)
        }
    }
}
