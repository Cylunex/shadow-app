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
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.time.Duration
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ShadowApp::class, instrumentedPackages = ["androidx.security.crypto","com.shadow.life"],
    shadows = [TestLifeMasterKeys::class,TestLifeEncryptedPreferences::class,JournalTestKeys::class])
class LifeKitchenTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val zone = ZoneId.of("Asia/Shanghai")
    private val date = "2026-11-30"
    private val planId = "meal_plan_original"
    private val listId = "shopping_list_week"
    private val itemId = "shopping_item_egg"

    @Test fun stockFromShoppingUsesActualAmountAndChecksLineAndReceipt() {
        val item = JSONObject().put("id",itemId).put("revision",2).put("state","bought").put("quantity","1")
            .put("purchase_item_id","purchase_item_eggs").put("stock_lot_id",JSONObject.NULL)
        val list = JSONObject().put("id",listId).put("state","completed").put("items",JSONArray().put(item))
        val form = KitchenDraft.restore(KitchenDraft(KitchenAction.Stock,mapOf("title" to "鸡蛋","qty" to "3","unit" to "个"),
            baseId = listId, revision = 2, itemId = itemId).saved())
        val input = form.command(list,zone).input
        assertEquals(itemId,input.getString("shopping_item_id"))
        assertEquals(2,input.getInt("expected_shopping_item_revision"))
        assertEquals("purchase_item_eggs",input.getString("purchase_item_id"))
        assertEquals("3",input.getString("quantity"))
        assertFalse(input.has("lot_id"))
        assertThrows(IllegalArgumentException::class.java) { form.field("qty","0").command(list,zone) }
        item.put("stock_lot_id","food_stock_egg")
        assertThrows(IllegalStateException::class.java) { form.command(list,zone) }
        val actual = JSONObject().put("lot_id","food_stock_egg").put("shopping_item_id",itemId)
        val receipt = JSONObject().put("command_id","cmd_stock").put("protocol","shadow.execution-result")
            .put("status","committed").put("capability","life.set_food_stock").put("actual_values",actual)
            .put("resources",JSONArray().put(JSONObject().put("type","food_stock_lot").put("id","food_stock_egg").put("revision",1)))
        assertEquals("food_stock_egg",kitchenReceipt(form,"cmd_stock",receipt).first.id)
        actual.put("shopping_item_id","shopping_item_other")
        assertThrows(IllegalStateException::class.java) { kitchenReceipt(form,"cmd_stock",receipt) }
    }

    @Test fun shoppingAvailabilityKeepsMissingUnknownAndAlreadyDeductedQuantitiesDistinct() {
        val row = JSONObject("""{"name":"番茄","state":"needed","quantity":"2","unit":"个"}""")
        val list = JSONObject()
        assertEquals("原清单未注明是否扣过库存", shoppingStockLabel(list,row))
        list.put("required_on",date)
        assertEquals("库存未知",shoppingStockLabel(list,row))
        val check = JSONObject().put("available","1.0000").put("missing","1")
        row.put("stock_check",check)
        assertEquals("可用 1 个 · 缺口 1 个",shoppingStockLabel(list,row))
        check.put("available","3").put("missing","0.00")
        assertEquals("可用 3 个 · 库存足够",shoppingStockLabel(list,row))
        list.remove("required_on")
        list.put("shortfall_on",date)
        assertEquals("已按 $date 扣除库存",shoppingStockLabel(list,row))
        row.put("quantity",JSONObject.NULL)
        assertEquals("待核对采购量",shoppingStockLabel(list,row))
        row.put("state","bought")
        assertNull(shoppingStockLabel(list,row))
        val filtered=android.net.Uri.parse(stockBatchPath(java.time.LocalDate.parse(date),zone,0," 牛奶 & 50% ","urgent"))
        assertEquals("牛奶 & 50%",filtered.getQueryParameter("stock_q"))
        assertEquals("urgent",filtered.getQueryParameter("stock_state"))
        assertEquals("0",filtered.getQueryParameter("stock_offset"))
        assertEquals("100",android.net.Uri.parse(stockBatchPath(java.time.LocalDate.parse(date),zone,100))
            .getQueryParameter("stock_offset"))
    }

    @Test fun planToShoppingAndLotEditsPreserveExactRecipeRevisionAndOriginalStockFields() {
        val entries = listOf(KitchenEntry(date,"lunch","番茄汤","2","recipe_tomato",7),KitchenEntry("2026-12-01","dinner","面条","1"))
        val plan = KitchenDraft(KitchenAction.Plan,mapOf("title" to "两日餐单"),entries)
        assertEquals(plan,KitchenDraft.restore(plan.saved()))
        val creation = plan.command(null,zone).input
        assertEquals(date,creation.getString("starts_on")); assertEquals("2026-12-01",creation.getString("ends_on"))
        assertEquals(7,creation.getJSONArray("entries").getJSONObject(0).getInt("recipe_revision"))
        assertFalse(creation.getJSONArray("entries").getJSONObject(1).has("recipe_id"))
        val existing = JSONObject().put("id",planId).put("revision",3).put("entries",JSONArray().put(JSONObject().put("id","entry_original")))
        val build = KitchenDraft(KitchenAction.Build,mapOf("title" to "采购","shortfall" to date),
            ingredients = listOf(KitchenIngredient("米","2","斤")),baseId = planId,revision = 3)
        val request = build.command(existing,zone).input
        assertEquals(date,request.getString("shortfall_on")); assertEquals(3,request.getInt("expected_meal_plan_revision"))
        assertThrows(IllegalStateException::class.java) { build.command(existing.put("revision",4),zone) }
        val lot = JSONObject("""{"id":"food_stock_milk","revision":4,"quantity":"2","name":"牛奶","unit":"瓶","note":"冷藏","expires_on":"2026-12-22","purchase_record_id":"record_purchase"}""")
        val stock = KitchenDraft(KitchenAction.Stock,mapOf("title" to "牛奶","qty" to "0","unit" to "瓶","note" to "冷藏","expires" to "2026-12-22"),baseId = lot.getString("id"),revision = 4)
        val adjustment = stock.command(lot,zone).input
        assertEquals("0",adjustment.getString("quantity")); assertEquals("冷藏",adjustment.getString("note"))
        assertFalse(adjustment.has("purchase_item_id"))
        lot.remove("note")
        assertThrows(IllegalArgumentException::class.java) { stock.command(lot,zone) }
    }

    @Test fun recipeMetadataKeepsFullIngredientSnapshotAndRejectsUnwritableLegacyEstimates() {
        val snap = JSONObject("""{"name":"苹果","quantity":"1","unit":"个","estimate":true,"evidence_note":"称重估算","energy_kcal":"52","calcium_mg":"6"}""")
        val row = JSONObject().put("id","recipe_original").put("state","active").put("title","苹果").put("instructions","洗净")
            .put("source_url",JSONObject.NULL).put("revision",4).put("items",JSONArray().put(JSONObject().put("position",0).put("snapshot",snap)))
        val edit = KitchenDraft(KitchenAction.Recipe,mapOf("title" to "苹果沙拉","servings" to "1","instructions" to "切块"),
            ingredients = listOf(KitchenIngredient("酸奶","1","杯")),baseId = row.getString("id"),revision = 4)
        val command = edit.command(row,zone)
        assertEquals(snap.toString(),command.input.getJSONArray("items").getJSONObject(0).toString())
        assertEquals("酸奶",command.input.getJSONArray("items").getJSONObject(1).getString("name"))
        snap.remove("evidence_note")
        assertThrows(IllegalStateException::class.java) { edit.command(row,zone) }
    }

    @Test fun stockMatchingSeparatesMissingQuantitiesFromUnknownUnitsAndRejectsChangedLots() {
        val lot = KitchenTarget(KitchenKind.Lot,"food_stock_eggs")
        val json = JSONObject("""{"lot":{"id":"food_stock_eggs","revision":2},"next_offset":null,
            "items":[{"id":"recipe_egg_pancake","title":"蛋饼","servings":"2.00","short_count":1,"unknown_count":1,
            "ingredients":[{"name":"鸡蛋","missing":"0.000000","unit":"个"},{"name":"面粉","missing":"2.500000","unit":"克"},
            {"name":"牛奶","missing":null,"unit":"瓶"}]}]}""")
        val match = kitchenStockPage(json,lot,2,0).matches.single()
        assertEquals("2",match.servings)
        assertEquals(listOf("面粉 · 缺 2.5 克","牛奶 · 库存缺口未知"),match.gaps)
        assertEquals("recipe_egg_pancake",match.recipe.id)
        assertThrows(IllegalStateException::class.java) { kitchenStockPage(json,lot,3,0) }
        json.put("next_offset",1)
        assertThrows(IllegalStateException::class.java) { kitchenStockPage(json,lot,2,0) }
    }

    private fun waitText(label: String) {
        val deadline = System.nanoTime()+8_000_000_000L
        do {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            if (compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()) return
            Thread.sleep(10)
        } while (System.nanoTime()<deadline)
        fail("没有显示 $label " + compose.onRoot().printToString())
    }

    @Test fun nativeShoppingItemSurvivesRotationUpdatesOnlyItsParentAndRejectsRemovedChildrenOrAccountSwitches() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val bought = AtomicBoolean(false)
        val removed = AtomicBoolean(false)
        ServerSocket(0,8,InetAddress.getByName("127.0.0.1")).use { server ->
            val session = testLifeSession(app,"kitchen-session").copy(apiBase = "http://127.0.0.1:${server.localPort}")
            app.sessions.save(session)
            val store = AndroidLifeJournalStore(app)
            runBlocking { store.submissions(session).first() }
            val listening = thread(isDaemon=true) {
                while (!server.isClosed) try {
                    server.accept().use { client ->
                        val reader = client.getInputStream().bufferedReader()
                        val path = reader.readLine()?.split(' ')?.getOrNull(1) ?: return@use
                        while (!reader.readLine().isNullOrEmpty()) Unit
                        val data = when (path) {
                            "/api/capabilities" -> JSONObject().put("subject_id",session.subjectId).put("capabilities",JSONArray(listOf("life.kitchen_record",
                                "life.meal_planning","life.update_shopping_item").map { JSONObject().put("name",it) }))
                            "/api/life/kitchen-records/shopping_list/$listId" -> {
                                val children = JSONArray()
                                if (!removed.get()) children.put(JSONObject().put("id",itemId).put("name","鸡蛋").put("quantity","6").put("unit","个")
                                    .put("source_entry_ids",JSONArray().put("meal_entry_first")).put("state",if (bought.get()) "bought" else "needed")
                                    .put("revision",if (bought.get()) 2 else 1))
                                children.put(JSONObject().put("id","shopping_item_other").put("name","其他食材").put("state","needed").put("revision",1))
                                JSONObject().put("kind","shopping_list").put("record",JSONObject().put("id",listId).put("title","周一清单")
                                    .put("state","open").put("revision",if (bought.get()) 3 else 2).put("meal_plan_id",planId).put("meal_plan_revision",4).put("items",children))
                            }
                            else -> null
                        }
                        val bytes = data?.toString()?.toByteArray() ?: ByteArray(0)
                        client.getOutputStream().apply {
                            write("HTTP/1.1 ${if (data != null) "200 OK" else "404 Not Found"}\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray());write(bytes);flush()
                        }
                    }
                } catch (e: SocketException) { if (!server.isClosed) throw e }
            }
            try {
                val intent = LifeKitchenActivity.intent(app,session,"shopping_item",itemId,listId)
                ActivityScenario.launch<LifeKitchenActivity>(intent).use { page ->
                    waitText("已买")
                    compose.onNodeWithText("其他食材",substring=true).assertDoesNotExist()
                    compose.onNodeWithText("已买").performClick()
                    waitText("按原请求重试")
                    page.recreate()
                    waitText("按原请求重试")
                    val pending = runBlocking { app.database.commands().command(store.submissions(session).first().single().commandId)!! }
                    val request = JSONObject(app.queue.commandBody(pending)).getJSONObject("input")
                    assertEquals(itemId,request.getString("shopping_item_id")); assertEquals(1,request.getInt("expected_revision"))
                    assertEquals("bought",request.getString("state")); assertEquals(session.subjectId,pending.subjectId)
                    val ack = JSONObject().put("protocol","shadow.execution-result").put("command_id",pending.commandId).put("status","committed")
                        .put("capability","life.update_shopping_item").put("resources",JSONArray().put(JSONObject().put("type","shopping_list")
                            .put("id",listId).put("revision",3)).put(JSONObject().put("type","shopping_list_item").put("id",itemId).put("revision",2)))
                        .put("actual_values",JSONObject().put("shopping_list_id",listId).put("shopping_item_id",itemId).put("revision",2).put("state","bought"))
                    bought.set(true)
                    runBlocking { app.queue.commit(pending,ack.toString()) }
                    waitText("已保存到 Life")
                    compose.onNodeWithText("已买").assertIsSelected()
                    removed.set(true);page.recreate()
                    waitText("原条目已不存在或已由新版本替换。")
                    compose.onNodeWithText("其他食材",substring=true).assertDoesNotExist()
                    testLifeSession(app,"kitchen-other");page.recreate()
                    waitText("生活账号已切换，请重新打开厨房。")
                    compose.onNodeWithText("已买").assertDoesNotExist()
                }
            } finally { server.close();listening.join(1000) }
        }
    }
}
