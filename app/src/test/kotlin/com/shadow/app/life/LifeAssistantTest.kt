package com.shadow.app.life

import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.ShadowApp
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=ShadowApp::class,instrumentedPackages=["androidx.security.crypto","com.shadow.life"],
    shadows=[TestLifeMasterKeys::class,TestLifeEncryptedPreferences::class,JournalTestKeys::class])
class LifeAssistantTest {
    @get:Rule val compose=createEmptyComposeRule()
    private val t="thread_existing"
    private val r="run_original"
    private val sub="subject_original"
    private fun result()=JSONObject("""{"protocol":"shadow.execution-result","status":"committed","capability":"money.record_entry","execution_id":"exec_example","command_id":"cmd_example","resources":[{"type":"money_entry","id":"money_example","revision":1}],"actual_values":{}}""")
    private fun committed(subject:String=sub)=JSONObject().put("type","operation.committed").put("authority","executor").put("run_id",r).put("execution_id","exec_example")
        .put("capability","money.record_entry").put("command_id","cmd_example").put("result",result()).put("subject_id",subject)
    private fun page(event:JSONObject)=JSONObject().put("run",JSONObject().put("id",r).put("thread_id",t).put("status","completed").put("last_sequence",1))
        .put("events",JSONArray().put(JSONObject().put("sequence",1).put("payload",event))).put("next_after",1).put("has_more",false)
    @Test fun durableSequenceIdentityAndExecutorMustAgreeBeforeALinkCanAppear(){
        val start=AssistantRun(r,t,"running")
        val good=start.page(page(committed()),sub)
        assertEquals("money_example",good.operations.single().targets().single().id)
        assertTrue(start.page(page(committed("subject_other")),sub).operations.isEmpty())
        assertTrue(start.page(page(committed().put("authority","model")),sub).operations.isEmpty())
        assertTrue(start.page(page(committed().put("command_id","cmd_other")),sub).operations.isEmpty())
        assertTrue(runCatching{start.page(page(committed().put("run_id","run_other")),sub)}.isFailure)
        assertTrue(runCatching{good.page(page(committed()),sub)}.isFailure)
        assertTrue(runCatching{start.copy(thread="thread_other").page(page(committed()),sub)}.isFailure)
        val fake=result().put("resources",JSONArray().put(JSONObject().put("type","money_entry").put("id","money_other").put("revision",1)))
        assertFalse(good.operations.single().matches(AssistantOperation.read(fake)))
    }
    @Test fun streamedPagesSkipHeartbeatAndUseOnlyCompleteFramesWithMatchingCursor() {
        val item = page(committed())
        val body = "event: keepalive\r\ndata: {}\r\n\r\nevent: run.page\r\nid: 1\r\ndata: $item\r\n\r\nevent: run.page\nid: 2\ndata: {"
        val pages = mutableListOf<JSONObject>()
        body.byteInputStream().readRunPages { pages.add(it) }
        assertEquals(1, pages.size)
        assertEquals("money_example", AssistantRun(r,t,"running").page(pages.single(),sub).operations.single().targets().single().id)
        assertThrows(IllegalStateException::class.java) {
            "event: run.page\nid: 3\ndata: $item\n\n".byteInputStream().readRunPages {}
        }
        val atEof = mutableListOf<Int>()
        "event: run.page\nid: 1\ndata: $item".byteInputStream().readRunPages { atEof += it.getInt("next_after") }
        assertEquals(listOf(1), atEof)
        val missingCursor = JSONObject(item.toString()).apply { remove("next_after") }
        val incompleteFrames = listOf("id: 1\ndata: $missingCursor", "data: $item\nid:", "data: $item\nid: 12")
        for (frame in incompleteFrames) {
            "event: run.page\n$frame".byteInputStream().readRunPages { fail("Incomplete frame: $frame") }
        }
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L),
            (1..6).map(::assistantStreamRetryDelay))
    }
    @Test fun cancellingAStreamClosesTheSocketWhileItWaitsForTheNextFrame() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { server ->
            val owner = testLifeSession(app, "assistant-stream").copy(apiBase = "http://127.0.0.1:${server.localPort}")
            app.sessions.save(owner)
            val disconnected = CountDownLatch(1)
            val item = page(committed(owner.subjectId))
            val worker = thread(isDaemon = true) {
                server.accept().use { socket ->
                    socket.soTimeout = 5_000
                    val input = socket.getInputStream().bufferedReader()
                    while (!input.readLine().isNullOrEmpty()) Unit
                    val headers = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: 1000000\r\n\r\n"
                    val frame = "event: run.page\nid: 1\ndata: $item\n\n"
                    socket.getOutputStream().apply { write((headers + frame).toByteArray()); flush() }
                    if (input.read() == -1) disconnected.countDown()
                }
            }
            try {
                val first = runBlocking { withTimeout(6_000) { assistantRunPages(app, owner, r, 0).first() } }
                assertEquals(1, first.getInt("next_after"))
                assertTrue("The idle connection should close well before its read timeout", disconnected.await(3, TimeUnit.SECONDS))
            } finally {
                server.close()
                worker.join(5_500)
            }
        }
    }

    @Test fun cancellingAnOrdinaryReadClosesTheSocketBeforeTheBodyTimeout() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { server ->
            val owner = testLifeSession(app, "cancel-life-read").copy(apiBase = "http://127.0.0.1:${server.localPort}")
            app.sessions.save(owner)
            val readingBody = CompletableDeferred<Unit>()
            val disconnected = CountDownLatch(1)
            val worker = thread(isDaemon = true) {
                server.accept().use { socket ->
                    socket.soTimeout = 5_000
                    val input = socket.getInputStream().bufferedReader()
                    while (!input.readLine().isNullOrEmpty()) Unit
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Length: 1000000\r\n\r\n{".toByteArray())
                        flush()
                    }
                    if (input.read() == -1) disconnected.countDown()
                }
            }
            try {
                runBlocking {
                    withTimeout(6_000) {
                        val read = async {
                            readLifeApi(app, owner, "/api/health") {
                                readingBody.complete(Unit)
                                it.readLifeJson()
                            }
                        }
                        readingBody.await()
                        read.cancelAndJoin()
                    }
                }
                assertTrue(disconnected.await(2, TimeUnit.SECONDS))
            } finally {
                server.close()
                worker.join(5_500)
            }
        }
    }
    @Test fun foundationEditsRetainEvidenceAndProtectLeaseRevisionAndLearning(){
        val base=assistantForm("tasks",null,"checkpoint_key").put("title","本周复盘").put("object_refs",JSONArray().put(JSONObject().put("kind","meal").put("id","meal_example").put("revision",3)))
            .put("id","agent_task_example").put("revision",4)
        val f=assistantForm("tasks",base,"unused").put("reason","更新进展").put("state","running")
        val lease=JSONObject().put("active",true).put("token",JSONObject.NULL)
        assertTrue(runCatching{assistantCommand("tasks",f,lease)}.isFailure)
        val c=assistantCommand("tasks",f,lease.put("token","lease_current"))
        assertEquals(4,c.input.getInt("expected_revision"));assertEquals("lease_current",c.input.getString("lease_token"))
        assertEquals("meal_example",c.input.getJSONArray("object_refs").getJSONObject(0).getString("id"))
        val l=assistantForm("learning",null,"observed_key").put("statement","回读流程").put("environment","本机").put("workflow_revision","v1").put("limitations","仅限本次")
        assertTrue(runCatching{assistantCommand("learning",l)}.isFailure)
        l.put("operation_ids",JSONArray().put("exec_example"));assertEquals("agent.save_learning",assistantCommand("learning",l).capability)
    }
    private fun awaitText(label:String){
        val until=System.nanoTime()+12_000_000_000L
        do{shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16));if(compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty())return;Thread.sleep(10)}while(System.nanoTime()<until)
        fail("缺少 $label "+compose.onRoot().printToString())
    }

    @Test fun resumeRetainsSendFailureAndOnlyObservesAfterRetryableHistoryErrors() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val acceptingRun = AtomicBoolean(false)
        val historyStatus = AtomicInteger(200)
        val historyReads = AtomicInteger()
        val startedSend = CountDownLatch(1)
        val respondToSend = CountDownLatch(1)
        val observedDuring = CopyOnWriteArrayList<Int>()
        ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { server ->
            val owner = testLifeSession(app, "resume-assistant").copy(apiBase = "http://127.0.0.1:${server.localPort}")
            app.sessions.save(owner)
            val runPage = page(committed(owner.subjectId))
            val worker = thread(isDaemon = true) {
                try {
                    while (!server.isClosed) server.accept().use { socket ->
                        val input = socket.getInputStream().bufferedReader()
                        val request = input.readLine()
                        val headers = generateSequence(input::readLine).takeWhile(String::isNotEmpty).toList()
                        val (status, body) = when (request.substringBeforeLast(' ')) {
                            "POST /api/threads/$t/runs" -> {
                                val length = headers.single { it.startsWith("Content-Length:", ignoreCase = true) }.substringAfter(':').trim().toInt()
                                repeat(length) { input.read() }
                                startedSend.countDown()
                                check(respondToSend.await(8, TimeUnit.SECONDS))
                                422 to JSONObject()
                            }
                            "GET /api/threads/$t/runs" -> 200 to JSONObject().put("items", JSONArray().apply {
                                if (acceptingRun.get()) put(runPage.getJSONObject("run"))
                            })
                            "GET /api/threads/$t/messages?limit=30" -> {
                                historyReads.incrementAndGet()
                                historyStatus.get() to JSONObject().put("items", JSONArray())
                            }
                            "GET /api/runs/$r?after=0&limit=100" -> {
                                observedDuring += historyStatus.get()
                                200 to runPage
                            }
                            else -> 404 to JSONObject()
                        }
                        val bytes = body.toString().toByteArray()
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 $status Response\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(bytes)
                            flush()
                        }
                    }
                } catch (closed: SocketException) { if (!server.isClosed) throw closed }
            }
            try {
                ActivityScenario.launch<LifeAssistantActivity>(LifeAssistantActivity.intent(app, owner, threadId = t)).use { scene ->
                    lateinit var model: LifeAssistantModel
                    scene.onActivity { model = ViewModelProvider(it)[LifeAssistantModel::class.java] }
                    fun await(check: () -> Boolean) = compose.waitUntil(10_000) {
                        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                        check()
                    }
                    await { model.owner == owner && !model.busy }
                    scene.onActivity { model.send("draft") { fail("Rejected send completed") } }
                    await { startedSend.count == 0L }
                    val readsBeforeResume = historyReads.get()
                    scene.moveToState(Lifecycle.State.STARTED)
                    scene.moveToState(Lifecycle.State.RESUMED)
                    respondToSend.countDown()
                    await { historyReads.get() > readsBeforeResume && !model.busy }
                    assertEquals("生活服务未接受本次请求，请核对输入。", model.error)

                    historyStatus.set(403)
                    acceptingRun.set(true)
                    scene.onActivity { model.retryRead() }
                    await { !model.busy && model.error == "当前生活账号无权查看这条记录。" }
                    assertNull(model.run)
                    assertTrue(observedDuring.isEmpty())

                    historyStatus.set(503)
                    scene.onActivity { model.retryRead() }
                    await { model.run?.id == r }
                    assertEquals(listOf(503), observedDuring)
                }
            } finally {
                respondToSend.countDown()
                server.close()
                worker.join(2_000)
            }
        }
    }
    @Test fun taskFilterTogglesTerminalRecordsAndPreservesTheCurrentAndNextSteps() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val requestedFilters = CopyOnWriteArrayList<Boolean>()
        val active = JSONObject("""{"id":"task_shopping","scope":"daily","title":"周末采购","state":"open","revision":1,"current_step":"整理购物清单","next_step":"查看冰箱库存"}""")
        val completed = JSONObject("""{"id":"task_filing","scope":"daily","title":"整理确认单","state":"completed","revision":1}""")
        val worker = thread(isDaemon = true) {
            try {
                while (!server.isClosed) server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                    val validPath = reader.readLine().startsWith("POST /api/agent/foundation/tasks ")
                    val headers = generateSequence(reader::readLine).takeWhile(String::isNotEmpty).toList()
                    val size = headers.single { it.startsWith("Content-Length:", ignoreCase = true) }.substringAfter(':').trim().toInt()
                    val body = CharArray(size) { reader.read().toChar() }
                    val rows = JSONArray().put(active)
                    val includeTerminal = JSONObject(String(body)).getBoolean("include_terminal")
                    requestedFilters += includeTerminal
                    if (includeTerminal) rows.put(completed)
                    val response = JSONObject().put("items", rows).toString().toByteArray()
                    socket.getOutputStream().apply {
                        val status = if (validPath) "200 OK" else "404 Not Found"
                        write("HTTP/1.1 $status\r\nContent-Length: ${response.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(response)
                        flush()
                    }
                }
            } catch (e: SocketException) { if (!server.isClosed) throw e }
        }
        try {
            val owner = testLifeSession(app, "task-filter").copy(apiBase = "http://127.0.0.1:${server.localPort}")
            app.sessions.save(owner)
            ActivityScenario.launch<LifeAssistantActivity>(LifeAssistantActivity.intent(app, owner, "tasks")).use {
                val filter = compose.onNodeWithText("包括已完成和已取消任务")
                val list = compose.onNode(hasScrollToIndexAction())
                fun waitForLoaded(vararg states: Boolean) = compose.waitUntil(10_000) {
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
                    requestedFilters == states.toList() && isEnabled().matches(filter.fetchSemanticsNode())
                }
                awaitText("整理购物清单")
                waitForLoaded(false)
                compose.onNodeWithText("查看冰箱库存").assertIsDisplayed()
                compose.onNodeWithText("整理确认单").assertDoesNotExist()
                filter.assertIsNotSelected().performClick()
                waitForLoaded(false, true)
                list.performScrollToNode(hasText("整理确认单"))
                compose.onNodeWithText("整理确认单").assertIsDisplayed()
                list.performScrollToIndex(0)
                filter.assertIsSelected().performClick()
                waitForLoaded(false, true, false)
                filter.assertIsNotSelected()
                list.performTouchInput { swipeUp() }
                compose.onNodeWithText("整理确认单").assertDoesNotExist()
                compose.onNodeWithText("整理购物清单").assertIsDisplayed()
            }
        } finally { server.close(); worker.join(2000) }
    }
    @Test fun reopenedConversationReadsItsOriginalRunAndDropsItsHistoryOnIdentitySwitch(){
        val app=RuntimeEnvironment.getApplication() as ShadowApp
        val msg=JSONObject().put("items",JSONArray().put(JSONObject().put("id","message_example").put("role","user").put("content","核对水果支出"))).put("next_cursor","older")
        val older=JSONObject().put("items",JSONArray().put(JSONObject().put("id","message_earlier").put("role","assistant")
            .put("content","早先的对账结果"))).put("next_cursor",JSONObject.NULL)
        ServerSocket(0,8,InetAddress.getByName("127.0.0.1")).use{server->
            val owner=testLifeSession(app,"assistant-fixture").copy(apiBase="http://127.0.0.1:${server.localPort}");app.sessions.save(owner)
            val runPage=page(committed(owner.subjectId));val runs=JSONObject().put("items",JSONArray().put(runPage.getJSONObject("run")))
            val worker=thread(isDaemon=true){
                try{while(!server.isClosed)server.accept().use{c->
                    val input=c.getInputStream().bufferedReader();val path=input.readLine().substringAfter(' ').substringBefore(' ')
                    while(!input.readLine().isNullOrEmpty())Unit
                    val body = when (path) {
                        "/api/threads/$t/messages?limit=30" -> msg
                        "/api/threads/$t/messages?limit=30&cursor=older" -> older
                        "/api/threads/$t/runs" -> runs
                        "/api/runs/$r?after=0&limit=100" -> runPage
                        else -> null
                    }
                    val bytes=(body?.toString()?:"{}").toByteArray()
                    c.getOutputStream().apply{write("HTTP/1.1 ${if(body==null)"404 Not Found" else "200 OK"}\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray());write(bytes);flush()}
                }}catch(closed:SocketException){if(!server.isClosed)throw closed}
            }
            val intent = LifeAssistantActivity.intent(app, owner, threadId = t).putExtra("focusMessage", "message_earlier")
            ActivityScenario.launch<LifeAssistantActivity>(intent).use{scenario->
                val list = compose.onNode(hasScrollToIndexAction())
                val receipt = hasText("查看已保存的回执 · money.record_entry")
                awaitText("定位到的消息");awaitText("早先的对账结果")
                list.performScrollToNode(receipt)
                compose.onNode(receipt).assertIsDisplayed()
                scenario.recreate()
                list.performScrollToIndex(0)
                awaitText("定位到的消息")
                list.performScrollToNode(receipt)
                compose.onNode(receipt).assertIsDisplayed()
                testLifeSession(app,"assistant-switched");scenario.recreate();awaitText("生活账号已切换，请从当前账号重新打开。")
                compose.onNodeWithText("核对水果支出").assertDoesNotExist()
            }
            server.close();worker.join(1000)
        }
    }
}
