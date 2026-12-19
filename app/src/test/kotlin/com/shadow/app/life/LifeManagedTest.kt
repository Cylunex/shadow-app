package com.shadow.app.life

import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ActivityScenario
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.ShadowApp
import kotlinx.coroutines.cancel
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
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ShadowApp::class, instrumentedPackages = ["androidx.security.crypto", "com.shadow.life"],
    shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class, JournalTestKeys::class])
class LifeManagedTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val day = LocalDate.of(2026,5,20)
    private val zone = ZoneId.of("Asia/Shanghai")
    private val app get() = RuntimeEnvironment.getApplication() as ShadowApp

    private fun project() = JSONObject("""{"id":"life_project_work","revision":5,"title":"旧标题","goal":"目标","starts_on":"2026-01-01","ends_on":null,
        "state":"active","links":[],"actions":[],"milestones":[{"id":"milestone_first","title":"设计","state":"completed","due_on":"2026-03-01","position":0},
        {"id":"milestone_second","title":"交付","state":"planned","due_on":null,"position":1}]}""")

    @Test fun projectAndMilestoneWritesRetainOrderAndIdentityAndNeverReplaceHiddenLinks() {
        val row = project()
        val milestones = row.children("milestones")
        val fields = managedFields(ManagedEdit.Milestone,row,milestones.last(),day) + ("state" to "completed")
        val edit = managedCommand(ManagedEdit.Milestone,row,milestones.last(),fields,zone).input
        assertEquals(5,edit.getInt("expected_revision"))
        assertTrue(edit.getBoolean("preserve_links"))
        assertFalse(edit.has("links"))
        assertEquals(listOf("milestone_first","milestone_second"), edit.children("milestones").map { it.getString("id") })
        assertEquals("2026-03-01",edit.children("milestones").first().getString("due_on"))
        assertEquals("completed",edit.children("milestones").last().getString("state"))
        assertEquals("旧标题",edit.getString("title"))
        val dates = managedFields(ManagedEdit.Project,row,null,day) + ("ends_on" to "2025-12-31")
        assertTrue(runCatching { managedCommand(ManagedEdit.Project,row,null,dates,zone) }.isFailure)
    }

    @Test fun timedActionUsesItsOwnRevisionAndKeepsExistingSourcesAndTimePrecision() {
        val row = project()
        val action = JSONObject("""{"id":"action_fixture","revision":12,"title":"行动","state":"open","due_on":"2026-06-10",
            "scheduled_at":"2026-06-10T01:23:45.678Z","scheduled_time_zone":"Asia/Shanghai"}""")
        val fields = managedFields(ManagedEdit.Action,row,action,day)
        assertEquals("09:23",fields["time"])
        val edit = managedCommand(ManagedEdit.Action,row,action,fields + ("state" to "completed"),zone).input
        assertEquals(12,edit.getInt("expected_revision"))
        assertTrue(edit.getBoolean("preserve_sources"))
        assertFalse(edit.has("recurring_occurrence_id"))
        assertFalse(edit.has("scheduled_at"))
        val moved = managedCommand(ManagedEdit.Action,row,action,fields + ("due_on" to "2026-06-11"),zone).input
        assertEquals("2026-06-11T01:23:45.678Z",moved.getString("scheduled_at"))
    }

    @Test fun onlyRepairAndMaintenanceMayReferToExistingExpenseEntries() {
        val row = JSONObject("""{"id":"owned_item_camera","name":"相机","revision":2,"ownership_state":"owned"}""")
        val fields = managedFields(ManagedEdit.Event,row,null,day) + mapOf("note" to "换电池","cost_entry_id" to "money_entry_camera","cost_label" to "旧支出")
        fun input(kind:String) = managedCommand(ManagedEdit.Event,row,null,fields+("event_kind" to kind),zone).input
        assertEquals("money_entry_camera",input("maintenance").getString("cost_entry_id"))
        assertFalse(input("repair").has("cost_label"))
        assertFalse(input("note").has("cost_entry_id"))
    }

    @Test fun manualCostIsEditableAndClearingItRestoresTheOrderEstimate() {
        val row = JSONObject("""{"id":"owned_item_camera","name":"相机","revision":2,"ownership_state":"owned",
            "acquisition_cost":{"amount":"100.000000","currency":"USD"},"holding_cost":{"totals":[
            {"currency":"USD","daily":"1","total":"100"},{"currency":"CNY","daily":"0.2","total":"20"}]}}""")
        val fields = managedFields(ManagedEdit.Item,row,null,day)
        assertEquals("100",fields["acquisition_amount"])
        assertEquals("1 USD/天 + 0.2 CNY/天",row.dailyHoldingCost())
        fun input(cost: String) = managedCommand(ManagedEdit.Item,row,null,fields+("acquisition_amount" to cost),zone).input
        assertEquals("USD",input("0").getJSONObject("acquisition_cost").getString("currency"))
        assertTrue(input("").has("acquisition_cost") && input("").isNull("acquisition_cost"))
        assertTrue(runCatching { input("-1") }.isFailure)
    }

    @Test fun editingAnItemPreservesPurchaseDocumentsAndLegacyPathAndEventsCheckItsRevision() {
        val row = JSONObject("""{"id":"owned_item_demo","revision":9,"ownership_state":"gifted","name":"相机","purchase_item_id":"purchase_item_demo",
            "documents":[],"location_path":["旧地址"],"location":"箱子","started_on":"2020-01-20"}""")
        val edit = managedCommand(ManagedEdit.Item,row,null,managedFields(ManagedEdit.Item,row,null,day) + ("location" to "书柜"),zone).input
        assertEquals("gifted",edit.getString("ownership_state"))
        assertEquals("2020-01-20",edit.getString("started_on"))
        for (key in listOf("purchase_item_id","documents","location_path")) assertFalse(edit.has(key))
        val event = managedFields(ManagedEdit.Event,row,null,day) + ("event_kind" to "restore") + ("note" to "重新收回")
        assertEquals(9,managedCommand(ManagedEdit.Event,row,null,event,zone).input.getInt("expected_revision"))
        assertTrue(runCatching { managedCommand(ManagedEdit.Event,row,null,event + ("event_kind" to "repair"),zone) }.isFailure)
    }

    private fun waitText(label: String) {
        val deadline = System.nanoTime() + 8_000_000_000L
        do {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            if (compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()) return
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)
        fail("缺少 $label " + compose.onRoot().printToString())
    }

    @Test fun itemDraftSurvivesRepeatedOpenAndCanResumeAfterAccountCheckFails() {
        val owner = testLifeSession(app, "draft-retry")
        val saved = SavedStateHandle(mapOf("collection" to LifeCollection.Items.name, "owner" to owner.accountId,
            "subject" to owner.subjectId, "generation" to owner.generation))
        val model = LifeManagedModel(app, saved)
        fun await(condition: () -> Boolean) = compose.waitUntil(8_000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            condition()
        }
        try {
            model.foreground()
            await { model.ready && !model.busy }
            model.field("name", "尚未保存的书桌")
            val command = requireNotNull(saved.get<String>("cmd"))
            model.begin(ManagedEdit.Item)
            assertFalse(model.busy)
            app.sessions.save(owner.copy(subjectId = "another-subject"))
            model.save()
            await { model.owner == null && model.error != null }
            assertFalse(model.busy)
            assertFalse(model.ready)
            app.sessions.save(owner)
            model.foreground()
            await { model.ready && !model.busy }
            assertNull(model.error)
            assertEquals(command, saved.get<String>("cmd"))
            assertEquals("尚未保存的书桌", model.fields["name"])
        } finally { model.viewModelScope.cancel() }
    }

    @Test fun creatingAnItemSurvivesRecreationAndFollowsOnlyItsVerifiedServerId() {
        val id = "owned_item_original"
        val served = AtomicReference<String>()
        ServerSocket(0,4, InetAddress.getByName("127.0.0.1")).use { server ->
            val worker = thread(isDaemon = true) {
                while (!server.isClosed) try {
                    server.accept().use { socket ->
                        val request = socket.getInputStream().bufferedReader()
                        val path = request.readLine()?.split(" ")?.getOrNull(1) ?: return@use
                        while (!request.readLine().isNullOrEmpty()) Unit
                        val found = path.startsWith("/api/life/owned-items?id=$id&")
                        val data = if (found) {
                            served.set(path)
                            JSONObject().put("items", JSONArray().put(JSONObject().put("id",id).put("revision",1).put("name","服务器原件")
                                .put("ownership_state","owned").put("events",JSONArray())
                                .put("acquisition_cost", JSONObject("""{"amount":"96.000000","currency":"USD"}"""))
                                .put("holding_cost", JSONObject("""{"start":"2026-11-01","end":"2026-11-10","days":10,"acquisition":"96",
                                  "basis":"manual","currency":"USD","totals":[{"daily":"9.6","total":"96","currency":"USD","maintenance":"0"}]}""")))).toString()
                        } else "{}"
                        val bytes = data.toByteArray()
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 ${if (found) "200 OK" else "404 Not Found"}\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(bytes); flush()
                        }
                    }
                } catch (closed: SocketException) { if (!server.isClosed) throw closed }
            }
            val owner = testLifeSession(app,"owned-fixture").copy(apiBase="http://127.0.0.1:${server.localPort}")
            app.sessions.save(owner)
            val store = AndroidLifeJournalStore(app)
            runBlocking { store.submissions(owner).first() }
            ActivityScenario.launch<LifeManagedActivity>(LifeManagedActivity.intent(app,owner,LifeCollection.Items)).use { scenario ->
                waitText("物品名称")
                compose.onNodeWithText("物品名称").performTextInput("本机草稿")
                scenario.recreate()
                waitText("本机草稿")
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("保存"))
                compose.onNodeWithText("保存").performClick()
                waitText("重新同步")
                scenario.recreate()
                waitText("重新同步")
                val commands = runBlocking { store.submissions(owner).first() }
                val cmd = runBlocking { app.database.commands().command(commands.single().commandId)!! }
                assertEquals("本机草稿",JSONObject(app.queue.commandBody(cmd)).getJSONObject("input").getString("name"))
                val ack = JSONObject().put("protocol","shadow.execution-result").put("command_id",cmd.commandId).put("capability",cmd.capability)
                    .put("status","committed").put("actual_values",JSONObject().put("owned_item_id",id))
                    .put("resources",JSONArray().put(JSONObject().put("type","owned_item").put("id",id).put("revision",1)))
                assertTrue(runCatching { managedCommit(ManagedEdit.Item,ack,cmd.commandId,"owned_item_different") }.isFailure)
                runBlocking { app.queue.commit(cmd,ack.toString()) }
                waitText("服务器原件")
                assertEquals("/api/life/owned-items?id=$id&limit=1&time_zone=${android.net.Uri.encode(ZoneId.systemDefault().id)}",served.get())
                val list = compose.onNode(hasScrollToIndexAction())
                list.performScrollToNode(hasText("日均持有成本 · 9.6 USD/天"))
                list.performScrollToNode(hasText("编辑物品资料"))
                compose.onNodeWithText("编辑物品资料").performClick()
                waitText("物品名称")
                list.performScrollToNode(hasText("单件净购入成本"))
                compose.onNodeWithText("96").assertExists()
                compose.onNodeWithText("USD").assertExists()
                testLifeSession(app,"different")
                scenario.recreate()
                waitText("生活账号已切换，请从当前账号重新打开。")
                compose.onNodeWithText("服务器原件").assertDoesNotExist()
            }
            server.close()
            worker.join(1000)
        }
    }
}
