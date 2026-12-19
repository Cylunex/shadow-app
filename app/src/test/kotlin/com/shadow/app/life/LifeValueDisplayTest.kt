package com.shadow.app.life

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ActivityScenario
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.app.appearancePreferences
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.time.Duration
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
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
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h700dp-mdpi", application = ShadowApp::class,
    instrumentedPackages = ["androidx.security.crypto"], shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LifeValueDisplayTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val day = LocalDate.of(2026,11,16)
    private val app get() = RuntimeEnvironment.getApplication() as ShadowApp

    private fun waitForText(text: String) = ui.waitUntil(15_000) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(24))
        ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun <A : Activity> screenshot(scenario: ActivityScenario<A>, name: String) {
        val directory = System.getProperty("botScreenshots")?.let(::File) ?: return
        scenario.onActivity { activity ->
            val view = activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            directory.mkdirs()
            File(directory,name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
            bitmap.recycle()
        }
    }

    private fun withLife(response: (Uri) -> JSONObject?, run: (ProductSession) -> Unit) {
        withLifeTestServer({ path ->
            val body = response(Uri.parse(path))
            if (body == null) 404 to "" else 200 to body.toString()
        }) { base ->
            val owner = testLifeSession(app, "value-fixture").copy(apiBase = base)
            app.sessions.save(owner)
            run(owner)
        }
    }

    @Test fun weeklyReadFailureKeepsNavigationButNeverEditsLastWeeksRecord() {
        val week = AtomicReference<LocalDate?>(day)
        withLife({ uri ->
            when (uri.path) {
                "/api/planning/agenda" -> JSONObject().put("items", JSONArray())
                "/api/agent/foundation/intentions" -> week.get()?.let { monday ->
                    val row = JSONObject().put("key", "wellness.week.$monday").put("scope", "health").put("kind", "goal")
                        .put("id", "intention_week_${monday.dayOfMonth}").put("revision", 1).put("state", "active")
                        .put("statement", "行动 $monday")
                    JSONObject().put("items", JSONArray().put(row)).put("has_more", false)
                        .put("truncation", JSONObject().put("truncated", false))
                }
                else -> null
            }
        }) { owner ->
            ActivityScenario.launch<LifeReviewActivity>(LifeReviewActivity.intent(app, owner, LifeReviewSection.Weekly, date = day)).use {
                waitForText("行动 $day")
                week.set(null)
                ui.onNodeWithText("下一周").performClick()
                waitForText("这条生活记录已不存在。")
                ui.onNodeWithText("行动 $day").assertDoesNotExist()
                ui.onNodeWithText("更新行动与结果").assertDoesNotExist()
                ui.onNodeWithText("上一周").assertHasClickAction()
                week.set(day.plusWeeks(1))
                ui.onNodeWithText("重新读取").performClick()
                waitForText("行动 ${day.plusWeeks(1)}")
                ui.onNodeWithText("更新行动与结果").performScrollTo().performClick()
                waitForText("${day.plusWeeks(1)} 起的一周")
                ui.onNodeWithText("行动 ${day.plusWeeks(1)}").assertExists()
            }
        }
    }

    @Test
    @Config(instrumentedPackages = ["androidx.security.crypto", "com.shadow.life"],
        shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class, JournalTestKeys::class])
    fun savedLabOpensOnceAndReloadsByIdOutsideTheOriginalMetricFilter() {
        val requests = AtomicInteger()
        val resultId = "labobs_new"
        withLife({ uri ->
            when {
                uri.path != "/api/health/lab-results" -> null
                uri.getQueryParameter("id") == resultId -> {
                    requests.incrementAndGet()
                    if (uri.getQueryParameter("raw_name") != null || uri.getQueryParameter("unit") != null) null
                    else JSONObject("""{"items":[{"id":"$resultId","revision":1,"raw_name":"新指标"}]}""")
                }
                uri.getQueryParameter("raw_name") == "旧指标" -> JSONObject().put("items", JSONArray())
                else -> null
            }
        }) { owner ->
            val saved = SavedStateHandle(mapOf("section" to LifeReviewSection.Labs.name, "metric" to "旧指标", "unit" to "mg",
                "owner" to owner.accountId, "subject" to owner.subjectId, "generation" to owner.generation))
            val model = LifeReviewModel(app, saved)
            fun await(condition: () -> Boolean) = ui.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                condition()
            }
            try {
                model.reload()
                await { !model.busy && model.page != null }
                model.begin(ReviewEdit.Lab)
                await { !model.busy }
                model.change { it.put("report_id", "library_test").put("report_revision", 1).put("raw_name", "新指标").put("value", "阴性") }
                model.save()
                model.save()
                await { model.receipt != null && !model.busy }
                val command = requireNotNull(model.receipt).commandId
                val ack = JSONObject().put("protocol", "shadow.execution-result").put("status", "committed")
                    .put("command_id", command).put("capability", ReviewEdit.Lab.capability)
                    .put("actual_values", JSONObject().put("id", resultId).put("revision", 1))
                    .put("resources", JSONArray().put(JSONObject().put("type", ReviewEdit.Lab.resource).put("id", resultId).put("revision", 1)))
                runBlocking { app.queue.commit(requireNotNull(app.database.commands().command(command)), ack.toString()) }
                await { model.receipt?.status == JournalStatus.COMMITTED }
                model.openSaved()
                model.openSaved()
                await { !model.busy }
                assertNull(model.error)
                assertEquals(resultId, model.id)
                assertEquals(1, requests.get())
                assertEquals("新指标", model.page?.rows?.single()?.getString("raw_name"))
                model.reload()
                await { !model.busy }
                assertNull(model.error)
                assertEquals(2, requests.get())
            } finally { model.viewModelScope.cancel() }
        }
    }

    @Test
    @Config(instrumentedPackages = ["androidx.security.crypto", "com.shadow.life"],
        shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class, JournalTestKeys::class])
    fun milestoneShortcutKeepsTheProjectOpenAndWaitsForVerifiedProgress() {
        val projectId = "life_project_shelf"
        val milestoneId = "milestone_delivery"
        val state = AtomicReference("planned")
        withLife({ uri ->
            when (uri.path) {
                "/api/life/projects" -> JSONObject().put("items", JSONArray().put(JSONObject()
                    .put("id", projectId).put("revision", if (state.get() == "planned") 5 else 6)
                    .put("title", "整理书房").put("goal", "归整旧书").put("state", "active")
                    .put("milestones", JSONArray().put(JSONObject()
                        .put("id", milestoneId).put("title", "调整书架").put("state", state.get())))
                    .put("actions", JSONArray())))
                "/api/capabilities/life.save_project" -> JSONObject("""{"input_schema":{"properties":{"preserve_links":{}}}}""")
                else -> null
            }
        }) { owner ->
            ActivityScenario.launch<LifeManagedActivity>(LifeManagedActivity.intent(app, owner, LifeCollection.Plans, projectId)).use { scene ->
                waitForText("里程碑 0 / 1")
                ui.onNodeWithContentDescription("完成里程碑 · 调整书架").performClick()
                waitForText("重新同步")
                val command = runBlocking {
                    withTimeout(5_000) {
                        val submission = AndroidLifeJournalStore(app).submissions(owner).first { it.isNotEmpty() }.single()
                        requireNotNull(app.database.commands().command(submission.commandId))
                    }
                }
                val input = JSONObject(app.queue.commandBody(command)).getJSONObject("input")
                assertEquals(5, input.getInt("expected_revision"))
                assertTrue(input.getBoolean("preserve_links"))
                assertEquals("completed", input.children("milestones").single().getString("state"))
                scene.recreate()
                waitForText("里程碑 0 / 1")
                ui.onNodeWithText("管理项目").assertIsDisplayed()
                ui.onNodeWithText("里程碑 1 / 1").assertDoesNotExist()
                state.set("completed")
                val receipt = JSONObject().put("protocol", "shadow.execution-result").put("status", "committed")
                    .put("command_id", command.commandId).put("capability", command.capability)
                    .put("actual_values", JSONObject().put("project_id", projectId))
                    .put("resources", JSONArray().put(JSONObject().put("type", "life_project").put("id", projectId).put("revision", 6)))
                runBlocking { app.queue.commit(command, receipt.toString()) }
                waitForText("里程碑 1 / 1")
                ui.onNodeWithContentDescription("完成里程碑 · 调整书架").assertDoesNotExist()
            }
        }
    }

    @Test fun linkedProjectDirectoryShowsTheResponseAndReloadsWhenResumed() {
        val title = AtomicReference("投资组合")
        withLife({ uri ->
            if (uri.path != "/api/project-links") null else JSONObject("""{"schema_version":1,"catalog_revision":"sample",
                "items":[{"id":"shadow-foliant","order":1,"title":"${title.get()}","subtitle":"查看组合、持仓和成交记录",
                "state":"configured","target":{"kind":"web_url","url":"https://example.org/portfolio"},"auth_hint":"independent"}]}""")
        }) { session ->
            ActivityScenario.launch<LifeProjectDirectoryActivity>(LifeProjectDirectoryActivity.intent(app, session)).use { scene ->
                waitForText("投资组合")
                ui.onNodeWithContentDescription("返回").assertIsDisplayed()
                ui.onNodeWithText("查看组合、持仓和成交记录").assertIsDisplayed()
                ui.onAllNodes(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo,
                    androidx.compose.ui.semantics.ProgressBarRangeInfo.Indeterminate), useUnmergedTree = true).assertCountEquals(0)
                screenshot(scene, "life-project-directory.png")
                scene.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                title.set("家庭投资组合")
                scene.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                waitForText("家庭投资组合")
                ui.onNodeWithText("投资组合").assertDoesNotExist()
            }
        }
    }

    @Test fun filteredLedgerLoadsMoreWithinItsCategoryAndOpensTheOriginalEntry() {
        val month = java.time.YearMonth.from(day)
        withLife({ uri ->
            if (uri.path != "/api/money" || uri.getQueryParameter("period") != month.toString() ||
                uri.getQueryParameter("entry_type") != "expense" || uri.getQueryParameter("currency") != "KWD" ||
                uri.getQueryParameter("category") != "票 & 茶") null
            else {
                val second = uri.getQueryParameter("cursor") == "next"
                val id = if (second) "money_second" else "money_first"
                val row = JSONObject().put("title", if (second) "第二笔" else "第一笔").put("kind", "money_entry")
                    .put("id", id).put("amount", "0.001000").put("currency", "KWD").put("happened_on", day.toString())
                JSONObject().put("items", JSONArray().put(row)).put("next_cursor", if (second) JSONObject.NULL else "next")
            }
        }) { owner ->
            val filter = LedgerFilter(month, "KWD", category = "票 & 茶")
            ActivityScenario.launch<LifeCollectionsActivity>(LifeCollectionsActivity.ledgerIntent(app, owner, filter)).use { scene ->
                waitForText("第一笔")
                ui.onNodeWithText("0.001 KWD").assertExists()
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("更多记录"))
                ui.onNodeWithText("更多记录").performClick()
                waitForText("第二笔")
                ui.onNodeWithText("第二笔").performClick()
                scene.onActivity {
                    val intent = shadowOf(it).nextStartedActivity
                    assertEquals(LifeDayDetailActivity::class.java.name, intent.component?.className)
                    assertEquals("money_second", intent.getStringExtra("id"))
                }
            }
        }
    }

    @Test fun trainingHistoryRestoresItsLoadedPageAndPositionAfterSwitchingTabs() {
        withLife({ uri ->
            if (uri.path != "/api/health") null else {
                val kind = uri.getQueryParameter("q") ?: error("训练类型缺失")
                val later = uri.getQueryParameter("cursor") == "history-page-2"
                val start = if (later) 20 else 1
                val end = if (later) 35 else 19
                val rows = (start..end).map { index ->
                    JSONObject().put("id", "health_${kind}_$index").put("kind", kind)
                        .put("title", if (kind == "workout_plan") "计划 $index" else "训练 $index")
                        .put("state", "active").put("happened_on", day.toString())
                }
                JSONObject().put("items", JSONArray(rows)).put("next_cursor",
                    if (kind == "workout_session" && !later) "history-page-2" else JSONObject.NULL)
            }
        }) { owner ->
            ActivityScenario.launch<LifeTrainingActivity>(LifeTrainingActivity.intent(app, owner)).use { scene ->
                waitForText("计划 1")
                ui.onNodeWithText("训练历史").performClick()
                waitForText("训练 1")
                val list = ui.onNode(hasScrollToIndexAction())
                list.performScrollToNode(hasText("更多记录"))
                ui.onNodeWithText("更多记录").performClick()
                ui.waitUntil(8_000) { ui.onAllNodesWithText("训练 20").fetchSemanticsNodes().isNotEmpty() }
                list.performScrollToNode(hasText("训练 30"))
                ui.onNodeWithText("训练 30").assertIsDisplayed()
                ui.onNodeWithText("我的计划").performClick()
                waitForText("计划 1")
                ui.onNodeWithText("训练历史").performClick()
                waitForText("训练 30")
                ui.onNodeWithText("训练 30").assertIsDisplayed()
                screenshot(scene, "life-training-history-restored.png")
            }
        }
    }

    @Test fun comparablePriceFilterFindsOlderRecordsAndKeepsTheUnfilteredListAvailable() {
        withLife({ uri -> if (uri.path != "/api/life/purchase-prices") null else {
            val older = uri.getQueryParameter("before_id") == "item_recent"
            val row = JSONObject().put("id", if (older) "item_older" else "item_recent")
                .put("product", if (older) "可计价的牛奶" else "无规格商品").put("occurred_on", day.toString())
                .put("currency", "CNY").put("base_unit", if (older) "L" else JSONObject.NULL)
                .put("unit_price", if (older) "8.500000" else JSONObject.NULL)
            JSONObject().put("items", JSONArray().put(row)).put("coverage", JSONObject().put("comparable", 1).put("total", 2))
                .put("next", if (older) JSONObject.NULL else JSONObject().put("before_id", "item_recent").put("before_on", day.toString()))
        } }) { owner ->
            ActivityScenario.launch<LifeFinanceActivity>(LifeFinanceActivity.intent(app,owner,LifeFinanceSection.Prices,date=day)).use {
                waitForText("尚不可比")
                ui.onNodeWithText("只看可比").performScrollTo().performClick()
                waitForText("8.5 CNY/L")
                ui.onNodeWithText("尚不可比").assertDoesNotExist()
                ui.onNodeWithText("全部").performScrollTo().performClick()
                waitForText("尚不可比")
            }
        }
    }

    @Test fun ticketFaresHonorPrintedCurrencyAndOnlyDefaultDomesticHighSpeedServices() {
        val ticket = JSONObject().put("service_number", "G806").put("printed_fare", "65.00")
        assertEquals("¥65", railTicketFareText(ticket))
        assertEquals("65 HKD", railTicketFareText(ticket.put("quote", "票价：65.00 HKD，订单手续费 20 元")))
        assertEquals("€65", railTicketFareText(ticket.put("quote", "手续费 3 元 · 票面金额：€65.00")))
        assertEquals("65 港币", railTicketFareText(ticket.put("quote", "票价 65.00（港币）")))
        assertEquals("65 港幣", railTicketFareText(ticket.put("quote", "票价65.00港幣")))
        assertEquals("65 HKD", railTicketFareText(ticket.put("quote", "票价：￥65.00 ( HKD )")))
        assertEquals("65 新臺幣", railTicketFareText(ticket.put("quote", "票面金額 65.00（ 新臺幣 ）")))
        assertEquals("65 歐元", railTicketFareText(ticket.put("quote", "票價65.00(歐元)")))
        assertEquals("¥65", railTicketFareText(ticket.put("quote", "票价65.00（手续费另收 5 港幣）")))
        assertEquals("¥65", railTicketFareText(ticket.put("service_number", "TEST").put("quote", "票價65.00（人民幣）")))
        ticket.put("service_number", "TEST").put("quote", "票价：￥65.00")
        assertEquals("¥65", railTicketFareText(ticket))
        assertEquals("65", railTicketFareText(ticket.put("quote", "票价 65.00")))
        assertNull(railTicketFareText(JSONObject()))
    }

    @Test fun railTicketChoosesBothSourcesInPlaceAndQueriesTheirActualIds() {
        val groups = app.assets.open("life-personal-records.json").bufferedReader().use { personalGroups(it.readText()) }
        val entry = lifeFeatures(groups).single { it.title == "从铁路确认单填预订" }
        val fields = groups.flatMap { it.actions }.single { it.rows == "ticket" }.fields
        withLife({ uri -> when (uri.path) {
            "/api/library" -> JSONObject("""{"items":[{"id":"library_rail","title":"铁路电子确认单"}]}""")
            "/api/travel" -> JSONObject("""{"items":[{"id":"trip_coast","title":"海岸周末"}]}""")
            "/api/travel/rail-ticket" -> if (uri.getQueryParameter("trip_id") == "trip_coast" &&
                uri.getQueryParameter("library_item_id") == "library_rail") JSONObject("""{"service_number":"G806","origin":"海湾站","destination":"山海站","printed_fare":"65.00","matched":[]}""") else null
            else -> null
        } }) { owner ->
            ActivityScenario.launch<LifePersonalActivity>(entry.route(app, owner, day)).use { scenario ->
                for ((key, name) in listOf("library_item_id" to "铁路电子确认单", "trip_id" to "海岸周末")) {
                    val button = "从记录中选择" + fields.single { it.key == key }.title
                    waitForText(button)
                    ui.onNodeWithText(button).performClick()
                    waitForText(name)
                    ui.onNodeWithText(name).performClick()
                }
                ui.onNodeWithText("查询").performClick()
                waitForText("海湾站")
                ui.onNodeWithText("山海站").assertIsDisplayed()
                ui.onNodeWithContentDescription("前往").assertIsDisplayed()
                ui.onNodeWithText("¥65").assertIsDisplayed()
                ui.onNodeWithText("调整查询条件").assertIsNotSelected()
                screenshot(scenario, "铁路确认单.png")
                ui.onNodeWithText("调整查询条件").performClick()
                ui.onNodeWithText("收起查询条件").assertIsSelected().performClick()
                ui.onNodeWithText("G806").assertIsDisplayed()
            }
        }
    }

    @Config(qualifiers = "w320dp-h720dp-mdpi")
    @Test fun emptyAfterSaleOffersTheOriginalProductPicker() {
        RuntimeEnvironment.setFontScale(1.5f)
        withLife({ uri -> if (uri.path == "/api/money/return-cases") JSONObject().put("items", JSONArray()) else null }) { owner ->
            ActivityScenario.launch<LifeAfterSaleActivity>(LifeAfterSaleActivity.intent(app, owner)).use { scene ->
                waitForText("暂无售后单。")
                ui.onAllNodesWithText("选择商品办理售后").assertCountEquals(1)
                screenshot(scene, "life-after-sale-empty-320.png")
                ui.onNodeWithText("选择商品办理售后").performClick()
                scene.onActivity {
                    val target = shadowOf(it).nextStartedActivity
                    assertEquals(LifeAfterSaleActivity::class.java.name, target.component?.className)
                    assertTrue(target.getBooleanExtra("picker", false))
                    assertEquals(owner.subjectId, target.getStringExtra("subject"))
                }
            }
        }
    }

    @Test fun emptyBudgetKeepsOneStateAndOpensTheBudgetEditor() {
        withLife({ uri -> if (uri.path == "/api/money/planning") JSONObject().put("budgets", JSONArray()) else null }) { owner ->
            ActivityScenario.launch<LifeFinanceActivity>(LifeFinanceActivity.intent(app, owner, LifeFinanceSection.Budgets, date = day)).use { scene ->
                waitForText("本月还没有预算。")
                ui.onAllNodesWithText("本月还没有预算。").assertCountEquals(1)
                ui.onNodeWithText("本月没有超预算的分类。").assertDoesNotExist()
                ui.onAllNodesWithText("新增预算").assertCountEquals(1)
                screenshot(scene, "life-budget-empty.png")
                ui.onNodeWithText("新增预算").performClick()
                waitForText("预算金额（CNY）")
            }
        }
    }

    @Test fun restoredBudgetsRecoverTheOriginalCurrencyBeforeSubmittingAnOldDraft() {
        val currencies = mapOf("budget_foreign" to "USD", "budget_domestic" to "CNY")
        withLife({ uri ->
            val id = uri.lastPathSegment
            currencies[id]?.let { code ->
                val row = JSONObject().put("id", id).put("revision", 2).put("category", "餐食")
                    .put("currency", code).put("amount", "60.00").put("spent", "60.001")
                JSONObject().put("kind", "budget").put("id", id).put("period", "2026-11").put("record", row)
            }
        }) { owner ->
            for ((id, code) in currencies) {
                val draft = JSONObject().put("id", id).put("period", "2026-11").put("category", "餐食")
                    .put("expected_revision", 2).put("amount", "65.80")
                val command = journalCommandId(java.util.UUID.randomUUID().toString())
                val intent = LifeFinanceActivity.intent(app, owner, LifeFinanceSection.Budgets, id, day)
                    .putExtra("edit", FinanceEdit.Budget.name).putExtra("draft", draft.toString()).putExtra("command", command)
                if (code == "USD") intent.putExtra("envelope", JSONObject().put("input",
                    JSONObject().put("currency", "CNY").put("amount", "65.80")).toString())
                ActivityScenario.launch<LifeFinanceActivity>(intent).use { scene ->
                    if (code == "CNY") {
                        waitForText("预算金额（CNY）")
                        ui.onNodeWithText("65.80").assertExists()
                        ui.onNodeWithText("保存").assertExists()
                    } else {
                        waitForText("原预算以 USD 计价，仅供查看。")
                        ui.onNodeWithText("继续提交").assertDoesNotExist()
                        scene.onActivity { androidx.lifecycle.ViewModelProvider(it)[FinanceModel::class.java].save() }
                        waitForText("只能修改已确认以人民币计价的预算。")
                        assertNull(kotlinx.coroutines.runBlocking { app.database.commands().command(command) })
                        ui.onNodeWithText("返回预算明细").performClick()
                        waitForText("超出预算不足 $0.01")
                        ui.onNodeWithText("编辑资料").assertDoesNotExist()
                    }
                }
            }
        }
    }

    @Test fun emptyIntervalsKeepsTheDateAndOpensTheEventEditor() {
        withLife({ uri -> if (uri.path == "/api/life/interval-events") JSONObject().put("events", JSONArray()) else null }) { owner ->
            ActivityScenario.launch<LifeReviewActivity>(LifeReviewActivity.intent(app, owner, LifeReviewSection.Intervals, date = day)).use { scene ->
                waitForText("还没有间隔事项。")
                ui.onNodeWithText("2026年11月16日", substring = true).assertIsDisplayed()
                ui.onAllNodesWithText("新增间隔事项").assertCountEquals(1)
                screenshot(scene, "life-intervals-empty.png")
                ui.onNodeWithText("新增间隔事项").performClick()
                waitForText("事项名称")
            }
        }
    }

    @Test fun summaryUsesCurrencyMinorUnitsAndMealClockUsesTheOffsetAtTheTimeOfTheMeal() {
        assertEquals("¥0", ledgerAmount("-0.001", "CNY"))
        assertEquals("$105.13", ledgerAmount("105.125", "USD"))
        assertEquals("106", ledgerAmount("105.50", "JPY", symbol = false))
        assertEquals("1.235", ledgerAmount("1.2345", "KWD", symbol = false))
        assertEquals("已用 1.235 KWD / 2 KWD", financeCaption(LifeFinanceSection.Budgets,
            JSONObject("""{"amount":"2","spent":"1.2345","currency":"KWD"}""")).second)
        assertEquals("1.123456 ABC", ledgerAmount("1.123456", "ABC"))
        val remaining = "60.00".toBigDecimal() - "60.001".toBigDecimal()
        assertEquals("超出预算不足 $0.01", budgetRemainingLabel(remaining, "USD"))
        assertEquals("超出预算 $0.01", budgetRemainingLabel("-0.005".toBigDecimal(), "USD"))
        assertEquals("超出预算不足 ${ledgerAmount("1", "JPY")}", budgetRemainingLabel("-0.4".toBigDecimal(), "JPY"))
        assertEquals("超出预算不足 0.001 KWD", budgetRemainingLabel("-0.0001".toBigDecimal(), "KWD"))
        assertEquals("超出预算 0.001 ABC", budgetRemainingLabel(remaining, "ABC"))
        assertEquals("可用 $0", budgetRemainingLabel("0.00".toBigDecimal(), "USD"))
        val meal = MealSnapshot("meal", 1, day, "2026-11-16T04:10:00Z", "Asia/Shanghai", "lunch", null)
        assertEquals("12:10", meal.recordedTime(java.time.ZoneId.of("Asia/Shanghai")))
        assertEquals("12:10 UTC+08:00", meal.recordedTime(java.time.ZoneId.of("America/New_York")))
        val east = meal.copy(zone = "America/New_York", occurredAt = "2026-07-01T16:10:00Z", date = LocalDate.of(2026,7,1))
        assertEquals("12:10", east.recordedTime(java.time.ZoneOffset.ofHours(-4)))
        assertEquals("12:10 UTC-04:00", east.recordedTime(java.time.ZoneOffset.ofHours(-5)))
    }

    @Test fun budgetMonthSwitchDoesNotShowPreviousMonthWhileLoading() {
        val loadOctober = CountDownLatch(1)
        withLife({ uri ->
            if (uri.path != "/api/money/planning") null
            else {
                val october = uri.getQueryParameter("period") == "2026-10"
                if (october) assertTrue(loadOctober.await(5, TimeUnit.SECONDS))
                val name = if (october) "十月阅读预算" else "十一月阅读预算"
                val budget = JSONObject().put("id", "budget_reading").put("revision", 1).put("category", name)
                    .put("currency", "CNY").put("amount", "100.00").put("spent", "30.00")
                JSONObject().put("budgets", JSONArray().put(budget))
            }
        }) { owner ->
            ActivityScenario.launch<LifeFinanceActivity>(
                LifeFinanceActivity.intent(app, owner, LifeFinanceSection.Budgets, date = day)
            ).use {
                try {
                    waitForText("十一月阅读预算")
                    ui.onNodeWithContentDescription("上月").performClick()
                    ui.onNodeWithText("十一月阅读预算").assertDoesNotExist()
                } finally {
                    loadOctober.countDown()
                }
                waitForText("十月阅读预算")
            }
        }
    }

    @Config(qualifiers = "w320dp-h720dp-mdpi")
    @Test fun wishlistFiltersUndatedAndShowsServerWideCurrencyTotals() {
        withLife({ uri -> if (uri.path == "/api/money/spending-intents") {
            val undated = uri.getQueryParameter("scope") == "undated"
            JSONObject("""{"items":[],"total":0,"unpriced":0,"planned_totals":[]}""").apply {
                if (!undated) {
                    put("total",31)
                    put("unpriced",2)
                    put("planned_totals",JSONArray("""[{"currency":"CNY","amount":"123.45"},{"currency":"USD","amount":"12"}]"""))
                    put("items",JSONArray("""[{"id":"plan_camera","revision":1,"title":"相机","state":"planned","intended_on":"2026-12-19"}]"""))
                }
            }
        } else null }) { owner ->
            ActivityScenario.launch<LifeFinanceActivity>(LifeFinanceActivity.intent(app,owner,LifeFinanceSection.Wishes)).use {
                waitForText("全部日期")
                val summary = hasText("匹配 31 项 · 想买合计 123.45 CNY / 12 USD · 另有 2 项未定价")
                ui.onNode(summary).performScrollTo().assertIsDisplayed()
                ui.onNodeWithText("未定日期").performScrollTo().performClick()
                waitForText("匹配 0 项")
                ui.onNodeWithText("未定日期").assertIsSelected()
                ui.onNodeWithText("相机").assertDoesNotExist()
            }
        }
    }

    @Test fun separateCurrenciesShowExactOverBudgetAndOpenTheOriginalBudget() {
        RuntimeEnvironment.setFontScale(1.3f)
        val budget = JSONObject("""{"id":"budget_books","revision":2,"category":"阅读","currency":"USD","amount":"100.00","spent":"105.123456"}""")
        withLife({ uri -> when (uri.path) {
            "/api/money/summary" -> JSONObject("""{"totals":[{"currency":"CNY","gross_expense":"135.00","refund":"5.00","net_spending":"130.00","income":"300","net_cashflow":"170"},{"currency":"USD","gross_expense":"105.123456","refund":"0","net_spending":"105.123456","income":"0"}],"categories":[{"currency":"CNY","category":"餐饮","gross_expense":"120.00"},{"currency":"USD","category":"阅读","gross_expense":"105.123456"}],"days":[{"currency":"CNY","on":"2026-11-09","net_spending":"-5.00","entries":1},{"currency":"CNY","on":"2026-11-16","net_spending":"135.00","entries":2}]}""")
            "/api/money/planning" -> JSONObject().put("budgets", JSONArray().put(budget))
            else -> null
        } }) { owner ->
            ActivityScenario.launch<LifeFinanceActivity>(LifeFinanceActivity.intent(app,owner,date=day)).use { scenario ->
                waitForText("2026 年 11 月净支出 · CNY")
                val ledger = ui.onNode(hasScrollToIndexAction())
                fun show(matcher: SemanticsMatcher): SemanticsNodeInteraction {
                    ledger.performScrollToNode(matcher)
                    return ui.onNode(matcher)
                }
                ui.onNodeWithText("¥130").assertIsDisplayed()
                show(hasText("餐饮")).performClick()
                scenario.onActivity {
                    val intent = shadowOf(it).nextStartedActivity
                    assertEquals(LifeCollectionsActivity::class.java.name, intent.component?.className)
                    assertEquals("餐饮", intent.getStringExtra("ledgerCategory"))
                    assertEquals("CNY", intent.getStringExtra("ledgerCurrency"))
                    assertEquals("2026-11", intent.getStringExtra("ledgerMonth"))
                }
                ledger.performScrollToIndex(0)
                ui.onNodeWithText("USD").assertIsDisplayed().performClick()
                show(hasText("2026 年 11 月净支出 · USD")).assertIsDisplayed()
                show(hasText("$105.12") and hasAnySibling(hasText("2026 年 11 月净支出 · USD"))).assertIsDisplayed()
                show(hasText("分类支出 · USD")).assertIsDisplayed()
                ui.onNodeWithText("分类支出 · CNY").assertDoesNotExist()
                ledger.performScrollToIndex(0)
                ui.onNodeWithText("USD").assertIsSelected()
                screenshot(scenario,"life-ledger-currencies.png")
                ui.onNode(hasText("CNY") and hasClickAction()).assertIsDisplayed().performClick()
                show(hasText("逐日净支出")).performClick()
                show(hasContentDescription("2026-11-09 · 净退款 5 CNY")).performClick()
                show(hasText("已选日期")).assertIsDisplayed()
                ui.onNodeWithText("有收支记录").assertExists()
                ui.onNodeWithText("琥珀短线表示净支出，蓝色表示净退款。短线越长，金额越大。").assertExists()
                show(hasText("净退款 ¥5")).assertIsDisplayed()
                ui.onNodeWithText("2026-11-09 · 1 笔").assertExists()
                show(hasText("查看当日收支明细"))
                ui.onNodeWithText("逐日净支出").assertIsDisplayed().assertIsSelected()
                ui.onNodeWithText("查看当日收支明细").performClick()
                scenario.onActivity {
                    val intent = shadowOf(it).nextStartedActivity
                    assertEquals("2026-11-09", intent.getStringExtra("ledgerDay"))
                    assertEquals("CNY", intent.getStringExtra("ledgerCurrency"))
                }
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                waitForText("2026-11-09 · 1 笔")
                screenshot(scenario,"life-ledger-calendar.png")
                ui.runOnIdle { appearancePreferences(app).edit().putString("theme", "Dark").apply() }
                ui.waitForIdle()
                screenshot(scenario,"life-ledger-calendar-dark.png")
                ui.runOnIdle { appearancePreferences(app).edit().putString("theme", "Light").apply() }
                show(hasText("预算")).performClick()
                scenario.onActivity {
                    val intent = shadowOf(it).nextStartedActivity
                    assertEquals(LifeFinanceSection.Budgets.name,intent.getStringExtra("section"))
                    assertEquals("2026-11-01",intent.getStringExtra("date"))
                }
            }
            ActivityScenario.launch<LifeFinanceActivity>(LifeFinanceActivity.intent(app,owner,LifeFinanceSection.Budgets,date=day)).use { scenario ->
                waitForText("超出预算 $5.12")
                ui.onNodeWithText("已用 $105.12 / $100").assertIsDisplayed()
                ui.onNodeWithText("超预算 1").performScrollTo().performClick()
                ui.onNodeWithText("已用 $105.12 / $100").performScrollTo().assertIsDisplayed()
                screenshot(scenario,"life-budget-limit.png")
                ui.onNodeWithText("超出预算 $5.12").performClick()
                scenario.onActivity { assertEquals("budget_books",shadowOf(it).nextStartedActivity.getStringExtra("id")) }
            }
        }
    }

    @Config(qualifiers = "w320dp-h720dp-mdpi")
    @Test fun inventoryFiltersByExpiryWithoutHidingUndatedBatchesFromAll() {
        RuntimeEnvironment.setFontScale(1.5f)
        val lots = JSONArray()
        for ((id, name, expiry) in listOf(Triple("lot_fresh", "鲜牛奶", day.plusDays(7)), Triple("lot_dried", "小米", null))) {
            lots.put(JSONObject().put("id",id).put("name",name).put("quantity","1.50").put("unit","升")
                .put("revision",1).put("expires_on",expiry?.toString()))
        }
        lots.put(JSONObject().put("id","lot_empty").put("name","已喝完的牛奶").put("quantity","0.000").put("unit","升")
            .put("revision",1).put("expires_on",day.minusDays(1).toString()))
        withLife({ uri -> when (uri.path) {
            "/api/capabilities" -> JSONObject().put("subject_id","value-fixture").put("capabilities",
                JSONArray().put(JSONObject().put("name",KitchenKind.Plan.readCapability)))
            "/api/life/meal-planning" -> JSONObject().put("meal_plans",JSONArray()).put("shopping_lists",JSONArray())
                .put("stock_lots",lots).put("stock_truncated",false)
            else -> null
        } }) { owner ->
            ActivityScenario.launch<LifeKitchenActivity>(LifeKitchenActivity.intent(app,owner,day=day).putExtra("tab","lots")).use { scene ->
                waitForText("已到期和临期 · 1")
                ui.onNodeWithText("按日").assertIsDisplayed()
                ui.onNodeWithText("库存").assertIsSelected()
                val list = ui.onNode(hasScrollToIndexAction())
                list.performScrollToNode(hasText("小米"))
                list.performScrollToNode(hasText("已到期和临期 · 1"))
                ui.onNodeWithText("已到期和临期 · 1").performClick()
                list.performScrollToNode(hasText("鲜牛奶"))
                ui.onNodeWithText("小米").assertDoesNotExist()
                ui.onNodeWithText("已喝完的牛奶").assertDoesNotExist()
                screenshot(scene,"life-kitchen-stock-320.png")
                ui.onNodeWithText("鲜牛奶").performClick()
                scene.onActivity { assertEquals("lot_fresh", shadowOf(it).nextStartedActivity.getStringExtra("id")) }
            }
        }
    }

    @Config(qualifiers = "w320dp-h720dp-mdpi")
    @Test fun diningDirectoryCanOpenATakeoutOnlyMerchantAndReturnToAllStores() {
        RuntimeEnvironment.setFontScale(1.4f)
        val returning = java.util.concurrent.atomic.AtomicBoolean(false)
        val requested = CountDownLatch(1)
        val release = CountDownLatch(1)
        val directory = JSONObject("""{"merchants":[],"dishes":[],"takeout":[{"id":"takeout_fixture","record_id":"purchase_fixture","merchant":"山野面馆","date":"2026-11-16","items":["番茄面"],"linked_meal":false}]}""")
        val dish = JSONObject("""{"id":"food_handmade","dish":"手工面","profile":{"cooking":"水煮","groups":["grains"],"portion":{"grams":"160"}}}""")
        withLife({ uri -> if (uri.path != "/api/life/merchant-menu") null else if (uri.getQueryParameter("merchant") == "山野面馆")
            JSONObject().put("merchant","山野面馆").put("items",JSONArray().put(dish)).put("directory",directory)
            else {
                if (returning.get()) {
                    requested.countDown()
                    release.await(10, TimeUnit.SECONDS)
                }
                JSONObject().put("merchant","").put("items",JSONArray()).put("directory",directory)
            }
        }) { owner ->
            ActivityScenario.launch<LifeDiningActivity>(LifeDiningActivity.intent(app,owner,date=day)).use { scene ->
                waitForText("我的门店")
                val list = ui.onNode(hasScrollToIndexAction())
                list.performScrollToNode(hasText("来自外卖记录"))
                ui.onNodeWithText("来自外卖记录").performClick()
                waitForText("手工面")
                list.performScrollToNode(hasText("手工面"))
                ui.onNodeWithText("我的门店").assertDoesNotExist()
                screenshot(scene,"life-dining-menu-320.png")
                list.performScrollToNode(hasContentDescription("筛选门店"))
                ui.onNodeWithContentDescription("筛选门店").performClick()
                returning.set(true)
                try {
                    ui.onNodeWithText("全部门店").performClick()
                    ui.waitUntil(5000) {
                        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                        requested.count == 0L
                    }
                    ui.onNodeWithText("手工面").assertDoesNotExist()
                    ui.onNodeWithText("我的门店").assertDoesNotExist()
                } finally { release.countDown() }
                waitForText("我的门店")
                list.performScrollToNode(hasText("外卖购买"))
                list.performScrollToNode(hasText("2026-11-16 · 番茄面"))
                ui.onNodeWithText("2026-11-16 · 番茄面").assertIsDisplayed().performClick()
                ui.waitUntil(5000) {
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                    var started = false
                    scene.onActivity { started = shadowOf(it).peekNextStartedActivity() != null }
                    started
                }
                scene.onActivity { assertEquals("purchase_fixture", shadowOf(it).nextStartedActivity.getStringExtra("id")) }
            }
        }
    }

    @Test fun dishPortionsKeepUnknownNutrientsAbsentAndOpenEvidenceForTheSameMeal() {
        RuntimeEnvironment.setFontScale(1.4f)
        withLife({ uri ->
            if (uri.path == "/api/life/merchant-menu" && uri.getQueryParameter("food_id") == "food_fixture") JSONObject("""
                {"merchant":"社区厨房","items":[{"id":"food_fixture","dish":"烤南瓜","evidence":[{"meal_id":"meal_fixture"}],
                 "profile":{"portion":{"quantity":"1","unit":"碗","grams":"180","estimated":true,"basis":"本店标准碗",
                 "nutrients":{"energy_kcal":"120","protein_g":"4.5","sodium_mg":"80"}}}}]}
            """) else null
        }) { owner ->
            ActivityScenario.launch<LifeDiningActivity>(LifeDiningActivity.intent(app, owner,date=day,foodId="food_fixture")).use { scenario ->
                waitForText("每份用量 · 估算")
                ui.onNodeWithText("1碗 · 180 克").assertIsDisplayed()
                ui.onNodeWithText("4.5 克").assertExists()
                ui.onNodeWithText("脂肪").assertDoesNotExist()
                screenshot(scenario,"life-dish-portion.png")
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("查看来源餐食"))
                ui.onNodeWithText("查看来源餐食").performClick()
                scenario.onActivity { assertEquals("meal_fixture",shadowOf(it).nextStartedActivity.getStringExtra("id")) }
            }
        }
    }
    @Test fun spendingTabsReadMonthlyTotalsAndTimeBucketsAndRetainProductDrilldown() {
        withLife({ uri -> if (uri.path == "/api/life/consumption-stats") JSONObject("""
            {"coverage":{"orders":4,"merchant_known":3,"payment_known":3},"time_distribution":[
             {"bucket":"lunch","orders":3,"confirmed_meals":2},{"bucket":"unknown","orders":1,"confirmed_meals":0}],
             "monthly":[{"month":"2026-11","orders":4,"confirmed_meals":2,"spend":[{"currency":"USD","net":"18.12"}]}],
             "merchants":[{"canonical_name":"街角餐馆","orders":4,"spend":[{"currency":"CNY","net":"32.00"}]}],
             "items":[{"canonical_name":"米饭","purchased_orders":3,"confirmed_consumptions":2,"line_spend":[{"currency":"CNY","amount":"6.50"}]}]}
        """) else null }) { owner ->
            ActivityScenario.launch<LifeFinanceActivity>(LifeFinanceActivity.intent(app,owner,LifeFinanceSection.Stats,date=day)).use { scene ->
                waitForText("街角餐馆")
                ui.onNodeWithText("时段").performScrollTo().performClick()
                ui.onNodeWithText("午间").performScrollTo().assertIsDisplayed()
                screenshot(scene,"life-spending-times.png")
                ui.onNodeWithText("月份").performScrollTo().performClick()
                ui.onNodeWithText("18.12 USD").performScrollTo().assertIsDisplayed()
                ui.onNode(hasText("净支出") and hasText("18.12 USD")).assertExists()
                ui.onNodeWithText("商品排行").performScrollTo().performClick()
                ui.onNodeWithText("统计条件").performScrollTo().performClick()
                ui.onNodeWithText("6 个月").performScrollTo().performClick()
                waitForText("2026-06 至 2026-11 · 消费覆盖")
                ui.onNodeWithText("收起统计条件").assertExists()
                ui.onNodeWithText("米饭").performScrollTo().performClick()
                scene.onActivity {
                    val intent = shadowOf(it).nextStartedActivity
                    assertEquals(LifeFinanceSection.Prices.name,intent.getStringExtra("section"))
                    assertEquals("米饭",intent.getStringExtra("parent"))
                }
            }
        }
    }

    @Config(qualifiers = "w320dp-h720dp-mdpi")
    @Test fun mealShowsOnlyKnownEnergyAfterFractionAndTheOriginalForeignPaymentPrecision() {
        RuntimeEnvironment.setFontScale(1.4f)
        val detail = JSONObject("""
            {"state":"active","meal_id":"meal_fixture","revision":2,"occurred_on":"2026-11-16","occurred_at":"2026-11-16T04:10:00Z",
             "time_zone":"Asia/Shanghai","meal_type":"lunch","note":null,"items":[
             {"meal_id":"meal_fixture","id":"intake_fixture_a","revision":1,"name":"南瓜饭","quantity":"1","unit":"碗",
              "amount_g":"200","energy_kcal":"123.45","protein_g":"0","consumed_fraction":"0.5","estimate":true,"evidence_note":"按标准份估算"},
             {"meal_id":"meal_fixture","id":"intake_fixture_b","revision":1,"name":"配菜"}],"payments":[
             {"record_id":"record_payment","occurred_on":"2026-11-16","amount":"12.300000","currency":"USD","source_scale":6,"payment_method":"cash"}]}
        """)
        withLife({ uri -> if (uri.path == "/api/life/records/meal_fixture") detail else null }) { owner ->
            val intent = LifeMealItemsActivity.intent(app,owner.accountId,owner.subjectId,owner.generation,day,"meal_fixture")
            ActivityScenario.launch<LifeMealItemsActivity>(intent).use { scene ->
                waitForText("62 千卡")
                ui.onNodeWithText("按食用比例 · 1/2 项有能量记录 · 其中 1 项估算").assertIsDisplayed()
                screenshot(scene,"life-meal-consumed.png")
                val list = ui.onNode(hasScrollToIndexAction())
                list.performScrollToNode(hasText("食用 50%"))
                list.performScrollToNode(hasText("实际食用"))
                ui.onNodeWithText("实际食用").performClick()
                list.performScrollToNode(hasText("61.725 千卡"))
                ui.onNodeWithText("61.725 千卡").assertExists()
                list.performScrollToNode(hasText("原份量"))
                ui.onNodeWithText("原份量").performClick()
                list.performScrollToNode(hasText("123.45 千卡"))
                list.performScrollToNode(hasText("依据 · 按标准份估算"))
                list.performScrollToNode(hasText("12.3 USD"))
                ui.onNodeWithText("12.3 USD").performClick()
                scene.onActivity { assertEquals("record_payment", shadowOf(it).nextStartedActivity.getStringExtra("id")) }
            }
        }
        assertNull(mealEnergy(listOf(JSONObject("""{"name":"配菜"}""").mealFoodForDisplay())))
        assertEquals("0 千卡",mealEnergy(listOf(JSONObject("""{"name":"米汤","energy_kcal":"20","consumed_fraction":"0"}""").mealFoodForDisplay()))?.first)
    }

    @Test
    @Config(instrumentedPackages = ["androidx.security.crypto","com.shadow.life"],
        shadows = [TestLifeMasterKeys::class,TestLifeEncryptedPreferences::class,JournalTestKeys::class])
    fun dailyMealOpensItsExactFoodsAndKeepsReadOnlyPortionsWhenOffline() {
        val row = JSONObject("""
            {"id":"meal_fixture","revision":3,"occurred_on":"2026-11-16","time_zone":"Asia/Shanghai",
            "occurred_at":"2026-11-16T04:10:00Z","meal_type":"lunch","note":"少辣",
            "items":[{"name":"小碗面","quantity":"1","unit":"碗","energy_kcal":"80","consumed_fraction":"0.5"}]}
        """)
        lateinit var offline: ProductSession
        val mealDates = java.util.concurrent.CopyOnWriteArrayList<String?>()
        withLife({ uri -> when(uri.path) {
            "/api/meals" -> {
                val requested = uri.getQueryParameter("occurred_on")
                mealDates.add(requested)
                JSONObject().put("items", if (requested == day.toString()) JSONArray().put(row) else JSONArray())
            }
            "/api/health/trend" -> JSONObject().put("metric_key","weight").put("points",JSONArray())
            else -> null
        } }) { owner ->
            offline = owner
            ActivityScenario.launch<LifeWorkspaceActivity>(LifeWorkspaceActivity.mealsOn(app,day,owner)).use { scene ->
                waitForText("小碗面")
                assertEquals(listOf(day.toString()), mealDates)
                ui.onNodeWithText("小碗面").performClick()
                waitForText("40 千卡")
                ui.onNodeWithText("按食用比例 · 1/1 项有能量记录").assertIsDisplayed()
                ui.onNodeWithText("按食用比例折算").assertIsDisplayed()
                ui.onNodeWithText("原份量").performClick()
                val toggle = ui.onNodeWithText("原份量").getUnclippedBoundsInRoot()
                val energy = ui.onNodeWithText("80 千卡").getUnclippedBoundsInRoot()
                val basis = ui.onNodeWithText("原份量计量").getUnclippedBoundsInRoot()
                assertTrue(energy.left > toggle.right)
                assertTrue(basis.top >= toggle.bottom)
                screenshot(scene,"life-journal-meal.png")
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("菜品、营养与付款"))
                ui.onNodeWithText("菜品、营养与付款").performClick()
                scene.onActivity { assertEquals("meal_fixture",shadowOf(it).nextStartedActivity.getStringExtra("mealId")) }
            }
        }
        ActivityScenario.launch<LifeWorkspaceActivity>(LifeWorkspaceActivity.mealIntent(app,day,"meal_fixture",offline)).use {
            waitForText("40 千卡")
            ui.onNodeWithText("离线副本",substring = true).assertExists()
            val list = ui.onNode(hasScrollToIndexAction())
            list.performScrollToNode(hasText("少辣"))
            ui.onNodeWithText("菜品、营养与付款").assertDoesNotExist()
        }
    }

    @Test
    @Config(instrumentedPackages = ["androidx.security.crypto", "com.shadow.life"],
        shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class, JournalTestKeys::class])
    fun repeatMealUsesActiveSourceAndKeepsTheEditedServingAfterRecreation() {
        val original = JSONObject("""{"state":"active","meal_id":"meal_example","revision":2,
            "meal_type":"lunch","occurred_on":"2026-10-31","time_zone":"Asia/Shanghai","occurred_at":null,"note":"旧备注",
            "items":[{"meal_id":"meal_example","id":"food_existing","revision":1,"name":"南瓜饭","amount_g":"200",
            "consumed_fraction":"0.5","energy_kcal":"160","protein_g":"0","estimate":false}]}""")
        withLife({ uri -> if (uri.path == "/api/life/records/meal_example") original else null }) { owner ->
            val intent = LifeMealItemsActivity.intent(app,owner.accountId,owner.subjectId,owner.generation,day)
                .putExtra("repeatMeal","meal_example")
            ActivityScenario.launch<LifeMealItemsActivity>(intent).use { scene ->
                waitForText("估算摄入 80 千卡")
                ui.onNodeWithText("晚餐").performClick()
                ui.onNodeWithText("75%").performClick()
                waitForText("估算摄入 120 千卡")
                scene.recreate()
                waitForText("估算摄入 120 千卡")
                screenshot(scene,"life-repeat-meal-dark.png")
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("记录本次餐食"))
                ui.onNodeWithText("记录本次餐食").performClick()
                waitForText("完成")
                val row = runBlocking {
                    val id = AndroidLifeJournalStore(app).submissions(owner).first().single().commandId
                    requireNotNull(app.database.commands().command(id))
                }
                val input = JSONObject(app.queue.commandBody(row)).getJSONObject("input")
                assertEquals("dinner",input.getString("meal_type"))
                assertEquals(day.toString(),input.getString("occurred_on"))
                assertFalse(input.has("note"))
                assertEquals("0.75",input.getJSONArray("items").getJSONObject(0).getString("consumed_fraction"))
            }
        }
    }

    @Test fun kitchenLoadsMoreBatchesWithoutReplacingTheFirstAndShowsServerShortfall() {
        val subject = AtomicReference("")
        withLife({ uri ->
            when (uri.path) {
                "/api/capabilities" -> JSONObject().put("subject_id",subject.get())
                    .put("capabilities",JSONArray("""[{"name":"life.meal_planning"},{"name":"life.kitchen_record"}]"""))
                "/api/life/meal-planning" -> {
                    val next = uri.getQueryParameter("stock_offset") == "1"
                    val searched = uri.getQueryParameter("stock_q") == "青椒" && uri.getQueryParameter("stock_offset") == "0"
                    val lot = when { searched -> "有机青椒"; next -> "土豆"; else -> "番茄" }
                    val id = when { searched -> "lot_pepper"; next -> "lot_potato"; else -> "lot_tomato" }
                    JSONObject("""{"meal_plans":[],"shopping_lists":[],"stock_truncated":${!next && !searched},
                        "stock_lots":[{"name":"$lot","id":"$id","revision":1,"unit":"个","quantity":"2","expires_on":"2026-11-18"}]}""")
                }
                "/api/life/kitchen-records/shopping_list/list_week" -> JSONObject("""{"kind":"shopping_list","record":{
                    "id":"list_week","title":"周末采购","state":"open","revision":2,"meal_plan_id":"meal_plan","meal_plan_revision":1,
                    "required_on":"2026-11-18","items":[
                    {"id":"item_tomato","name":"番茄","quantity":"3","unit":"个","state":"needed","revision":1,"stock_check":{"available":"2","missing":"1"}},
                    {"id":"item_potato","name":"土豆","quantity":"2","unit":"个","state":"needed","revision":1,"stock_check":{"available":"2","missing":"0"}}]}}""")
                else -> null
            }
        }) { owner ->
            subject.set(owner.subjectId)
            ActivityScenario.launch<LifeKitchenActivity>(LifeKitchenActivity.intent(app,owner,day=day).putExtra("tab","lots")).use {
                waitForText("番茄")
                ui.onNode(hasSetTextAction()).performTextInput("青椒")
                waitForText("有机青椒")
                ui.onNodeWithText("番茄").assertDoesNotExist()
                ui.onNodeWithText("加载更多库存").assertDoesNotExist()
                ui.onNode(hasSetTextAction()).performTextClearance()
                waitForText("番茄")
                ui.onNodeWithText("加载更多库存").performClick()
                waitForText("土豆")
                ui.onNodeWithText("番茄").assertExists()
                ui.onNodeWithText("加载更多库存").assertDoesNotExist()
            }
            ActivityScenario.launch<LifeKitchenActivity>(LifeKitchenActivity.intent(app,owner,"shopping_list","list_week",day=day)).use { scene ->
                waitForText("可用 2 个 · 缺口 1 个")
                ui.onNodeWithText("可用 2 个 · 库存足够").assertExists()
                screenshot(scene,"life-shopping-stock-dark.png")
            }
        }
    }

    @Test fun reviewListKeepsItsScopeWhenPagingAndComparesAnExactHistoricalRevision() {
        val response = JSONObject("""{"id":"review_main","revision":2,"from_on":"2026-10-01","to_on":"2026-10-31",
            "time_zone":"Asia/Shanghai","domains":["library"],"algorithm_version":"v1","evidence":[],
            "coverage":{"library":{"days_recorded":7,"period_days":31,"records":14}},
            "metrics":{"library":{"captured":3,"reading_activity":11}}}""")
        withLife({ uri ->
            if (uri.path != "/api/life/reviews") null else {
                val data = JSONObject()
                val row = JSONObject(response.toString())
                when {
                    uri.getQueryParameter("id") == "review_main" && uri.getQueryParameter("revision") == "1" -> {
                        row.put("revision",1).getJSONObject("metrics").getJSONObject("library").put("reading_activity",5)
                    }
                    uri.getQueryParameter("domain") == "library" && uri.getQueryParameter("offset") == "20" ->
                        row.put("id","review_previous").put("from_on","2026-09-01").put("to_on","2026-09-30")
                    uri.getQueryParameter("domain") == "library" -> data.put("next_offset",20)
                }
                data.put("items",JSONArray().put(row))
            }
        }) { owner ->
            ActivityScenario.launch<LifeReviewActivity>(LifeReviewActivity.intent(app,owner)).use {
                waitForText("2026-10-01 至 2026-10-31")
                ui.onNodeWithText("资料").performScrollTo().performClick()
                waitForText("查看下一页")
                ui.onNodeWithText("查看下一页").performScrollTo().performClick()
                waitForText("2026-09-01 至 2026-09-30")
                ui.onNodeWithText("回到第一页").performScrollTo().performClick()
                waitForText("2026-10-01 至 2026-10-31")
            }
            ActivityScenario.launch<LifeReviewActivity>(LifeReviewActivity.intent(app,owner,LifeReviewSection.Reviews,"review_main")).use {
                waitForText("历史修订")
                ui.onNodeWithText("历史修订").performClick()
                waitForText("11  ·  对照 5")
            }
        }
    }

}
