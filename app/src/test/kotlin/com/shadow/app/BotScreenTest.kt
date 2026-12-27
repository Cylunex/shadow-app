package com.shadow.app

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.shadow.bot.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BotScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val now = System.currentTimeMillis()
    private fun hasRefreshAction(label: String) = SemanticsMatcher("支持$label") {
        it.config.getOrNull(SemanticsActions.CustomActions).orEmpty().any { action -> action.label == label }
    }

    @Test fun quotesRequireAnOnlineVersionedMessageInPlainChat() {
        val project = Message("project", "assistant", "项目内答复", now, projectId = "life", version = 7)
        val plain = project.copy(id = "plain", projectId = null, text = "可引用的答复")
        val state = ScreenState(
            destination = Destination.Chat,
            bot = bot.copy(
                selected = "assistant", messages = listOf(project),
                capabilities = bot.capabilities + "scopedMaterial",
            ),
        )
        assertTrue(state.canQuote(plain))
        assertTrue(state.canQuote(plain.copy(role = "user")))
        assertFalse(state.canQuote(project))
        assertFalse(state.canQuote(plain.copy(version = null)))
        assertFalse(state.copy(bot = state.bot.copy(offline = true)).canQuote(plain))
        assertFalse(state.copy(bot = state.bot.copy(capabilities = emptySet())).canQuote(plain))
        val vm = model()
        compose.setContent { BotTheme { BotScreen(state, vm) } }
        compose.onAllNodesWithContentDescription("消息操作").onFirst().performClick()
        compose.onNodeWithText("引用到草稿").assertDoesNotExist()
        compose.onNodeWithText("复制全文").assertIsDisplayed()
    }

    @Test fun tripConfirmationRequiresAPrivateEmptyComposerAndNeverConsumesQuotedMaterial() {
        val entry = "assistant"
        val message = Message("preview", "assistant", "邮件预览", now,
            tripConfirmation = TripConfirmation("abcdef012345", now + 600_000))
        val state = ScreenState(destination = Destination.Chat,
            bot = bot.copy(selected = entry, messages = listOf(message)))
        assertFalse(state.canConfirmTrip("other", message))
        assertFalse(state.canConfirmTrip(entry, message.copy(projectId = "life")))
        assertFalse(state.canConfirmTrip(entry, message.copy(tripConfirmation = TripConfirmation("abcdef012345", 1))))
        assertFalse(state.copy(drafts = mapOf(entry to "未发草稿")).canConfirmTrip(entry, message))
        val screen = mutableStateOf(state)
        val vm = model()
        compose.setContent { BotTheme { BotScreen(screen.value, vm) } }
        val confirm = compose.onNodeWithText("确认发送这封邮件")
        confirm.assertIsEnabled()
        for (use in listOf("once", "task")) {
            val material = ChatMaterial("独立引用", use, "original", "user", 1)
            compose.runOnIdle { screen.value = state.copy(materials = mapOf(entry to material)) }
            confirm.assertIsNotEnabled()
            compose.runOnIdle { screen.value = state }
            confirm.assertIsEnabled()
        }
    }

    @Test fun redraftRequiresAnEmptyComposerAndCurrentPlainChatMessage() {
        val entry = "assistant"
        val message = Message("m", "user", "合成消息", now, canRedraft = true)
        val state = ScreenState(destination = Destination.Chat, bot = bot.copy(selected = entry, messages = listOf(message)))
        assertTrue(state.canRedraft(entry, message))
        assertFalse(state.canRedraft("other", message))
        assertFalse(state.copy(drafts = mapOf(entry to "正在写")).canRedraft(entry, message))
        assertFalse(state.copy(attachmentDrafts = mapOf(entry to listOf(AttachmentDraft("a")))).canRedraft(entry, message))
        assertFalse(state.copy(bot = state.bot.copy(offline = true)).canRedraft(entry, message))
        for (row in listOf(message.copy(canRedraft = false), message.copy(projectId = "life"),
            message.copy(text = " 确认发送 000000000000"), message.copy(text = "长".repeat(4001)))) {
            assertFalse(state.canRedraft(entry, row))
        }
        val vm = model()
        compose.setContent { BotTheme { BotScreen(state, vm) } }
        compose.onNodeWithText("合成消息").performTouchInput { longClick() }
        compose.onNodeWithText("重新编辑").assertIsDisplayed()
    }

    @Test fun workOutcomeAndLiveActivityAreScopedToTheCurrentState() {
        val jobs = WorkActivity(ActivityKind.Jobs, 2, 9, 1, 1)
        val work = Work("x", "assistant", "报告", "running", "", "", nativeActivity = listOf(jobs))
        val waiting = work.copy(state = "waiting", inputQuestion = "哪一天？")
        assertEquals("1 项执行或排队 · 后台作业 2 · 1 项等你回答", activeWorkSummary(listOf(work, waiting)))
        assertEquals("已核实为空", work.copy(state = "completed", outcomeStatus = "empty").statusLabel())
        assertEquals("执行失败", waiting.copy(outcomeStatus = "failed").statusLabel())
        assertEquals("正在处理", work.copy(outcomeStatus = "partial").statusLabel())
    }

    @Test fun chatLimitNeverSplitsASurrogatePair() {
        val prefix = "文".repeat(3999)
        assertEquals(prefix, (prefix + "🙂").limitChatDraft())
        assertEquals(prefix + "字", (prefix + "字更多").limitChatDraft())
        val exact = prefix.dropLast(1) + "🙂"
        assertEquals(exact, exact.limitChatDraft())
    }

    @Test fun progressUndoKeepsTypedTextAndRejectsEditedOrAmbiguousSpans() {
        val hint = "进展如何？"
        assertEquals("先问一下，谢谢", removeSuggestion("先问一下，" + hint + "谢谢", hint))
        assertNull(removeSuggestion("进展怎么样？", hint))
        assertNull(removeSuggestion(hint + hint, hint))
    }

    @Test fun progressSuggestionOnlyFillsAnEditableDraft() {
        val drafts = mutableListOf<String>()
        compose.setContent { BotTheme { ProgressSuggestion(2, true) { drafts.add(it) } } }
        compose.onNodeWithText("现在有哪些事情需要我补充信息？").performClick()
        compose.runOnIdle { assertEquals(listOf("现在有哪些事情需要我补充信息？"), drafts) }
        assertEquals("检查超时", WatchCheck(now, "unavailable", "timeout").label())
        assertEquals("没有变化", WatchCheck(now, "unchanged").label())
    }

    @Test fun disabledPullToRefreshIgnoresGesturesAndOmitsItsAccessibilityAction() {
        val enabled = mutableStateOf(false)
        var requests = 0
        compose.setContent { BotTheme {
            ShadowRefresh(false, { requests++ }, "重新加载", Modifier.fillMaxSize(), enabled = enabled.value) {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(20) { Text("记录 $it", Modifier.height(48.dp)) }
                }
            }
        } }
        val list = compose.onNode(hasScrollToIndexAction())
        compose.onNode(hasRefreshAction("重新加载")).assertDoesNotExist()
        list.performTouchInput { swipeDown(startY = height * .15f, endY = height * .85f) }
        compose.runOnIdle {
            assertEquals(0, requests)
            enabled.value = true
        }
        compose.onNode(hasRefreshAction("重新加载")).assertExists()
        list.performTouchInput { swipeDown(startY = height * .15f, endY = height * .85f) }
        compose.runOnIdle { assertEquals(1, requests) }
    }
    private val roles = listOf(
        BotRole("assistant", "c1", "小影 · 日常助手", preview = "周末的安排整理好了，随时可以接着聊。", lastMessageAt = now, activeWorks = 2),
        BotRole("reading", "c2", "阅读伙伴", preview = "这本书的三条线索，已经替你整理好了。", lastMessageAt = now - 90_000),
        BotRole("research", "c3", "研究与探索", preview = "有了新的资料，我会接着核对。", lastMessageAt = now - 86_400_000),
        BotRole("creative", "c4", "灵感搭子", preview = "从你刚才的想法继续。", lastMessageAt = now - 2 * 86_400_000),
    )
    private val bot = BotState(connected = true, roles = roles, capabilities = setOf("createRole", "personas", "memories", "workDetails", "artifactText", "attachments"))
    private fun model() = testBotViewModel(compose.activity.application)
    private fun drawScreen(): Bitmap = compose.runOnIdle {
        val view = compose.activity.window.decorView
        Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }

    private fun screenshot(name: String) {
        System.getProperty("botScreenshots")?.let { directory ->
            val bitmap = drawScreen()
            File(directory).mkdirs()
            File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }

    @Test fun markdownShowsScrollableTablesAndCopiesOnlyTheCode() {
        val snippet = "val message = \"从回执读取金额\""
        compose.setContent { BotTheme {
            MarkdownText("""
                | 资产 | 状态 |
                | --- | --- |
                | 股票 | 可核对 |

                > 第一行
                > 第二行

                ```kotlin
                $snippet
                ```
            """.trimIndent())
        } }
        compose.onNodeWithText("股票").assertIsDisplayed()
        compose.onNodeWithText("可核对").assertIsDisplayed()
        compose.onNodeWithText("第一行\n第二行").assertIsDisplayed()
        compose.onNodeWithText("kotlin").assertIsDisplayed()
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.HorizontalScrollAxisRange)).assertCountEquals(2)
        screenshot("markdown-table-and-code")
        compose.onNodeWithText("复制代码").performClick()
        compose.runOnIdle {
            val clipboard = compose.activity.getSystemService(android.content.ClipboardManager::class.java)
            assertEquals(snippet, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        }
    }

    @Test @Config(application = com.shadow.life.ShadowApp::class,
        shadows = [TestLifeEncryptedPreferences::class, com.shadow.app.life.JournalTestKeys::class])
    fun homePromotesRealReadingsAndPersistsCardOrderAcrossNavigation() {
        val app = compose.activity.application as com.shadow.life.ShadowApp
        app.getSharedPreferences("shadow_overview_layout", android.content.Context.MODE_PRIVATE).edit()
            .putString("order", "Workload,Steps,Spending,Portfolio").apply()
        val day = java.time.LocalDate.now()
        val server = java.net.ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))
        val worker = kotlin.concurrent.thread(isDaemon = true) {
            try {
                while (!server.isClosed) server.accept().use { socket ->
                    val headers = socket.getInputStream().bufferedReader()
                    val path = android.net.Uri.parse(headers.readLine().split(" ")[1]).path
                    while (!headers.readLine().isNullOrEmpty()) { /* consume the HTTP headers */ }
                    val body = when (path) {
                        "/api/health/trend" -> {
                            val points = listOf(64.9, 65.4, 64.8, 63.8, 64.2, 63.5, 63.7, 63.2).mapIndexed { index, kg ->
                                """{"id":"w$index","occurred_on":"${day.minusDays(7L - index)}","value":$kg,"unit":"kg"}"""
                            }
                            """{"metric_key":"weight","points":[${points.joinToString()}],"coverage":{"truncated":false}}"""
                        }
                        "/api/health/daily/$day" -> """{"occurred_on":"$day","result":{"facts":[],"workouts":[],"activity":{"steps":5214}}}"""
                        "/api/today" -> """{"date":"$day","domains":{"money":{"entries":1,"due_items":[],"totals":[{"net_spending":"86.5","income":"0","currency":"CNY"}]}}}"""
                        else -> """{"date":"$day","time_zone":"${java.time.ZoneId.systemDefault().id}","authorized_domains":[],"as_of":"fixture","total":0,"items":[]}"""
                    }.toByteArray()
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: ${body.size}\r\n\r\n".toByteArray())
                        write(body)
                    }
                }
            } catch (closed: java.net.SocketException) {
                if (!server.isClosed) throw closed
            }
        }
        try {
            val owner = com.shadow.app.life.testLifeSession(app, "overview")
            val session = owner.copy(apiBase = "http://127.0.0.1:${server.localPort}")
            app.sessions.save(session)
            app.deviceSync.recordScale(session.accountId, "91.1", "XMTZC05HM", 1000, subjectId = "previous-subject")
            val health = com.shadow.app.life.HomeHealthPreferences(app, session)
            health.update("steps", health.read(), true, com.shadow.app.life.HomeHealthRange(8000.0, null, "步", "自定目标"))
            health.update("weight", health.read(), true, com.shadow.app.life.HomeHealthRange(60.0, 65.0, "kg", "自定参考"))
            val vm = model()
            compose.setContent { BotTheme { BotScreen(vm.state.collectAsState().value.copy(bot = bot), vm) } }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("5,214 步").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("小米体脂秤").assertIsDisplayed()
            compose.onNodeWithText("91.1 kg", substring = true).assertDoesNotExist()
            app.deviceSync.recordScale(session.accountId, "63.2", "XMTZC05HM", now - 60_000, subjectId = session.subjectId)
            compose.waitUntil(5000) { compose.onAllNodesWithText("63.2 kg").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("正常").assertIsDisplayed()
            for ((label, name) in listOf("浅色" to "light", "深色" to "dark")) {
                compose.onNodeWithText("我的").performClick()
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label))
                compose.onNodeWithText(label).performClick()
                compose.onNodeWithText("概览").performClick()
                compose.waitUntil(10_000) { compose.onAllNodesWithText("5,214 步").fetchSemanticsNodes().isNotEmpty() }
                compose.waitUntil(5000) { compose.onAllNodesWithText("8 天有记录").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("近 30 天").assertHasClickAction()
                compose.onNodeWithText("65%").assertIsDisplayed()
                compose.onNodeWithText("未达目标").assertIsDisplayed()
                val steps = compose.onNodeWithText("今日步数").getUnclippedBoundsInRoot()
                val scale = compose.onNodeWithText("开始称重").getUnclippedBoundsInRoot()
                assertTrue("称重入口应优先显示在步数上方", scale.bottom <= steps.top)
                compose.onNodeWithText("Losna").assertDoesNotExist()
                val metricCard = compose.onNodeWithText("今日净支出").getUnclippedBoundsInRoot()
                compose.onNodeWithText("暂无估值 · 打开投资").assertIsDisplayed()
                val shortcuts = compose.onNodeWithText("记收支").assertIsDisplayed().getUnclippedBoundsInRoot()
                assertTrue(shortcuts.top >= metricCard.bottom)
                assertTrue(shortcuts.bottom <= compose.onNodeWithText("暂无估值 · 打开投资").getUnclippedBoundsInRoot().top)
                val navigation = compose.onNodeWithText("概览").getUnclippedBoundsInRoot()
                screenshot("dashboard-$name")
                assertTrue("首排指标卡底部 ${metricCard.bottom} 应在底栏 ${navigation.top} 上方", metricCard.bottom <= navigation.top)
            }
            val device = org.robolectric.Shadows.shadowOf(app)
            device.grantPermissions(android.Manifest.permission.BLUETOOTH_SCAN, android.Manifest.permission.BLUETOOTH_CONNECT)
            val activity = org.robolectric.Shadows.shadowOf(compose.activity)
            compose.onNodeWithContentDescription("快速新增").performClick()
            compose.onAllNodesWithText("记收支").onLast().performClick()
            compose.waitUntil(5_000) { activity.peekNextStartedActivity() != null }
            assertEquals(com.shadow.app.life.LifeMoneyEntryActivity::class.java.name, activity.nextStartedActivity.component?.className)
            compose.onNodeWithContentDescription("快速新增").performClick()
            compose.onAllNodesWithText("记体重").onLast().performClick()
            compose.waitUntil(5_000) { activity.peekNextStartedActivity() != null }
            val weight = activity.nextStartedActivity
            assertEquals(com.shadow.app.life.LifeDailyEntryActivity::class.java.name, weight.component?.className)
            assertEquals("weight", weight.getStringExtra("metric"))
            compose.onNodeWithText("近 30 天").performClick()
            val trend = activity.nextStartedActivity
            assertEquals(com.shadow.app.life.LifeWorkspaceActivity::class.java.name, trend.component?.className)
            assertEquals("Weight", trend.getStringExtra(com.shadow.app.life.LifeWorkspaceActivity.PAGE))
            compose.onNodeWithText("小米体脂秤").performClick()
            val scaleDetails = activity.nextStartedActivity
            assertEquals(com.shadow.app.life.DeviceSettingsActivity::class.java.name, scaleDetails.component?.className)
            assertFalse(scaleDetails.getBooleanExtra("start_scan", true))
            assertNull(device.nextStartedService)
            compose.onNodeWithText("开始称重").performClick()
            val service = requireNotNull(device.nextStartedService)
            assertEquals(com.shadow.life.ScaleScanService::class.java.name, service.component?.className)
            assertEquals(session.subjectId, service.getStringExtra("account_subject"))
            assertEquals(session.accountId, service.getStringExtra("account_id"))
            assertEquals(session.generation, service.getLongExtra("account_generation", -1))
            assertEquals(null, org.robolectric.Shadows.shadowOf(compose.activity).nextStartedActivity)
            compose.onNodeWithText("今日概览").assertIsDisplayed()
            val adapter = app.getSystemService(android.bluetooth.BluetoothManager::class.java).adapter
            org.robolectric.Shadows.shadowOf(adapter).setState(android.bluetooth.BluetoothAdapter.STATE_ON)
            val receiver = org.robolectric.Robolectric.buildService(com.shadow.life.ScaleScanService::class.java).create()
            try {
                compose.runOnIdle { receiver.get().onStartCommand(service, 0, 1) }
                compose.onNodeWithText("取消").assertIsDisplayed()
                compose.onNodeWithText("正在扫描，三分钟内上秤即可").assertIsDisplayed()
                screenshot("dashboard-weighing")
                compose.onNodeWithText("取消").performClick()
                val cancel = requireNotNull(device.nextStartedService)
                assertEquals(com.shadow.life.ScaleScanService.ACTION_CANCEL, cancel.action)
                compose.runOnIdle { receiver.get().onStartCommand(cancel, 0, 2) }
                compose.waitUntil(5_000) { app.deviceSync.current(session.accountId).scaleState == "cancelled" }
                compose.waitUntil(5_000) { compose.onAllNodesWithText("已取消接收，已保存的读数会继续同步").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("开始称重").assertIsEnabled()
            } finally { receiver.destroy() }
            val list = compose.onNode(hasScrollToIndexAction())
            list.performScrollToNode(hasText("编辑首页"))
            compose.onNodeWithText("编辑首页").performClick()
            compose.onNodeWithContentDescription("上移称重").assertIsNotEnabled()
            compose.onNodeWithContentDescription("下移投资资产").assertIsNotEnabled()
            compose.onNodeWithContentDescription("下移今日步数").performClick()
            compose.onNodeWithContentDescription("隐藏投资资产").performClick()
            compose.onNodeWithContentDescription("添加投资资产").assertExists()
            compose.onNodeWithText("完成").performClick()
            compose.onNodeWithText("我的").performClick()
            compose.onNodeWithText("概览").performClick()
            list.performScrollToIndex(0)
            compose.waitUntil(10_000) { compose.onAllNodesWithText("¥86.5").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("暂无估值 · 打开投资").assertDoesNotExist()
            val spending = compose.onNodeWithText("今日净支出").getUnclippedBoundsInRoot()
            assertTrue(spending.left < compose.onNodeWithText("今日步数").getUnclippedBoundsInRoot().left)
            compose.onNodeWithText("¥86.5").assertIsDisplayed().performClick()
            val ledger = org.robolectric.Shadows.shadowOf(compose.activity).nextStartedActivity
            assertEquals(com.shadow.app.life.LifeCollectionsActivity::class.java.name, ledger.component?.className)
            assertEquals(day.toString(), ledger.getStringExtra("ledgerDay"))
            list.performScrollToNode(hasText("编辑首页"))
            compose.onNodeWithText("编辑首页").performClick()
            compose.onNodeWithContentDescription("添加投资资产").performScrollTo().performClick()
            compose.onNodeWithContentDescription("下移投资资产").assertIsNotEnabled()
            compose.onNodeWithText("生活首页布局").performScrollTo().performClick()
            val layout = org.robolectric.Shadows.shadowOf(compose.activity).nextStartedActivity
            assertEquals(com.shadow.app.life.LifeWorkspaceActivity::class.java.name, layout.component?.className)
            assertEquals(session.accountId, layout.getStringExtra("com.shadow.app.life.OWNER"))
            assertEquals(session.subjectId, layout.getStringExtra("com.shadow.app.life.SUBJECT"))
            assertTrue(layout.getBooleanExtra("com.shadow.app.life.EDIT_LAYOUT", false))
        } finally {
            server.close()
            worker.join(2000)
        }
    }

    @Test fun appearanceSelectionPersistsAcrossSettingsAndChangesTheOverview() {
        val vm = model()
        compose.setContent { BotTheme { BotScreen(vm.state.collectAsState().value.copy(bot = bot), vm) } }
        for ((label, mode) in listOf("浅色" to com.shadow.life.Appearance.Light, "深色" to com.shadow.life.Appearance.Dark)) {
            compose.onNodeWithText("我的").performClick()
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label))
            compose.onNodeWithText(label).performClick().assertIsSelected()
            compose.runOnIdle { assertEquals(mode, appearance(compose.activity)) }
            compose.onNodeWithText("概览").performClick()
            compose.onNodeWithText("今日概览").assertIsDisplayed()
            compose.onNodeWithText("连接生活账号").assertIsDisplayed()
            compose.onNodeWithText("今日步数").assertDoesNotExist()
            compose.onNodeWithText("模块").assertIsDisplayed()
            screenshot("overview-" + mode.name.lowercase())
        }
    }

    @Test @Config(application = com.shadow.life.ShadowApp::class,
        shadows = [TestLifeEncryptedPreferences::class])
    fun scaleRequestsPermissionInPlaceAndDoesNotStartForAChangedAccount() {
        val app = compose.activity.application as com.shadow.life.ShadowApp
        val session = com.shadow.app.life.testLifeSession(app, "inline_permission")
        val owner = com.shadow.app.life.DeviceOwner(session.accountId, session.generation, session.subjectId)
        val phone = org.robolectric.Shadows.shadowOf(app)
        val scan = android.Manifest.permission.BLUETOOTH_SCAN
        val connect = android.Manifest.permission.BLUETOOTH_CONNECT
        phone.denyPermissions(scan, connect)
        var request: Int? = null
        val registry = object : androidx.activity.result.ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: androidx.activity.result.contract.ActivityResultContract<I, O>,
                input: I, options: androidx.core.app.ActivityOptionsCompat?) {
                assertEquals(setOf(scan, connect), (input as Array<*>).toSet())
                request = requestCode
            }
        }
        val registryOwner = object : androidx.activity.result.ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(androidx.activity.compose.LocalActivityResultRegistryOwner provides registryOwner) {
                BotTheme { com.shadow.app.life.InlineScaleCard(app, owner) }
            }
        }
        compose.onNodeWithText("称重").performClick()
        compose.onNodeWithText("等待授权").assertIsDisplayed()
        compose.runOnIdle { registry.dispatchResult(requireNotNull(request), mapOf(scan to false, connect to false)) }
        compose.onNodeWithText("请允许蓝牙扫描权限后再称重。").assertIsDisplayed()
        assertEquals(null, phone.nextStartedService)
        compose.onNodeWithText("称重").performClick()
        compose.runOnIdle {
            com.shadow.app.life.testLifeSession(app, "another_owner")
            phone.grantPermissions(scan, connect)
            registry.dispatchResult(requireNotNull(request), mapOf(scan to true, connect to true))
        }
        compose.onNodeWithText("生活账号已变化，请重新称重。").assertIsDisplayed()
        assertEquals(null, phone.nextStartedService)
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi") fun personalWorkspaceOpensWithoutAnAssistantAndReturnsToTheOriginOfSettings() {
        val vm = model()
        compose.setContent { BotTheme { BotScreen(vm.state.collectAsState().value, vm) } }
        compose.onNodeWithText("今日概览").assertIsDisplayed()
        compose.onNodeWithText("小米体脂秤").assertDoesNotExist()
        compose.onAllNodesWithText("连接生活账号").assertCountEquals(1)
        compose.onNodeWithText("连接生活账号").performClick()
        val life = org.robolectric.Shadows.shadowOf(compose.activity).nextStartedActivity
        assertEquals(com.shadow.app.life.LifeWorkspaceActivity::class.java.name, life.component?.className)
        compose.onNodeWithText("本机可用").assertIsDisplayed()
        screenshot("ecosystem-offline-320")
        compose.onNodeWithText("本地笔记与资料库").assertIsDisplayed().performClick()
        compose.onNodeWithText("我的资料").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.runOnIdle { assertEquals(Destination.Ecosystem, vm.state.value.destination) }
        compose.onNodeWithText("我的").performClick()
        compose.onNodeWithText("账号与服务").assertIsDisplayed()
        screenshot("profile-320")
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("资料库"))
        compose.onNodeWithText("资料库").performClick()
        compose.onNodeWithText("我的资料").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.runOnIdle { assertEquals(Destination.Profile, vm.state.value.destination) }
        compose.onNodeWithText("助手").performClick()
        compose.onNodeWithText("设置连接").performClick()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("我的助手").assertIsDisplayed()
    }

    @Test fun chatCardOpensItsNativeDestinationAndReturnsToTheSameChat() {
        val vm = model()
        val ref = ResourceRef("life.meal", "meal_fixture")
        val conversation = bot.copy(selected = "assistant", capabilities = bot.capabilities + "nativeResources",
            messages = listOf(Message("meal-reply", "assistant", "你中午吃的是这顿。", now,
                resourceRef = ref, resourceTitle = "午餐 · 鸡肉饭")) +
                (1..32).map { Message("later-$it", "user", "后续消息 $it", now + it) })
        compose.runOnIdle { vm.navigate(Destination.Chat) }
        compose.setContent { BotTheme { BotScreen(vm.state.collectAsState().value.copy(bot = conversation), vm) } }
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("午餐 · 鸡肉饭"))
        compose.onNodeWithText("午餐 · 鸡肉饭").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(Destination.Resource(ref, Destination.Chat), vm.state.value.destination) }
        compose.onAllNodesWithText("餐食记录").onFirst().assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("午餐 · 鸡肉饭").assertIsDisplayed()
        compose.runOnIdle { assertEquals(Destination.Chat, vm.state.value.destination) }
    }
    @Test fun fileOnlyShareSurvivesSwitchingTabsAndCanBeDismissed() {
        val vm = model()
        val photo = android.net.Uri.parse("content://photos/one")
        compose.runOnIdle { vm.receiveShare(null, listOf(photo, photo)) }
        compose.setContent { BotTheme { BotScreen(vm.state.collectAsState().value, vm) } }
        compose.onNodeWithText("选择伙伴，添加 1 个附件").assertIsDisplayed()
        compose.onNodeWithText("概览").performClick()
        compose.onNodeWithText("助手").performClick()
        compose.onNodeWithText("选择伙伴，添加 1 个附件").assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()
        compose.runOnIdle {
            assertTrue(vm.state.value.sharedUris.isEmpty())
            assertFalse(vm.state.value.systemShare)
        }
    }

    @Test fun mixedShareIsReplacedAsAUnitAndTextCanBeSavedSeparately() {
        val vm = model()
        val photo = android.net.Uri.parse("content://photos/one")
        compose.runOnIdle {
            vm.receiveShare("图片说明", listOf(photo))
            vm.receiveShare("不完整的分享", listOf(android.net.Uri.parse("file:///unreadable")))
            assertEquals("图片说明", vm.state.value.sharedText)
            assertEquals(listOf(photo.toString()), vm.state.value.sharedUris)
            vm.collectSharedText(includeTextFromFiles = true)
            assertEquals(Destination.Library, vm.state.value.destination)
            assertEquals("图片说明", vm.state.value.libraryIncomingText)
            vm.navigate(Destination.Conversations)
            assertNull(vm.state.value.sharedText)
            assertEquals(listOf(photo.toString()), vm.state.value.sharedUris)
            vm.receiveShare("新的文字")
            assertTrue(vm.state.value.sharedUris.isEmpty())
            assertEquals("新的文字", vm.state.value.sharedText)
        }
    }

    @Test fun acceptingAMixedSharePreservesOtherDraftsAndChecksTheWholeSelection() {
        val file = AttachmentDraft("photo", "content://photos/one")
        val previous = AttachmentDraft("previous", "content://photos/previous")
        val supported = bot.copy(capabilities = bot.capabilities + "scopedMaterial")
        val state = ScreenState(bot = supported, sharedText = "附件说明", sharedUris = listOf(file.uri), systemShare = true,
            drafts = mapOf("assistant" to "原文", "other" to "不变"), attachmentDrafts = mapOf("assistant" to listOf(previous)))
        val result = state.acceptShare("assistant", listOf(file))
        assertFalse(result.hasShare)
        assertFalse(result.systemShare)
        assertEquals(state.drafts, result.drafts)
        assertEquals("附件说明", result.materials.getValue("assistant").text)
        assertEquals("once", result.materials.getValue("assistant").use)
        assertEquals(listOf(previous, file), result.attachmentDrafts["assistant"])
        assertThrows(IllegalArgumentException::class.java) {
            state.copy(bot = bot).acceptShare("assistant", listOf(file))
        }
        assertThrows(IllegalArgumentException::class.java) {
            state.copy(materials = result.materials).acceptShare("assistant", listOf(file))
        }
        assertThrows(IllegalArgumentException::class.java) {
            state.copy(sharedText = "文".repeat(4001)).acceptShare("assistant", listOf(file))
        }
        assertThrows(IllegalArgumentException::class.java) {
            state.acceptShare("assistant", emptyList())
        }
        assertThrows(IllegalArgumentException::class.java) {
            state.acceptShare("assistant", listOf(previous))
        }
        assertThrows(IllegalArgumentException::class.java) {
            state.copy(attachmentDrafts = mapOf("assistant" to List(8) { previous.copy(id = "old-$it") }))
                .acceptShare("assistant", listOf(file))
        }
        assertEquals("原文", state.drafts["assistant"])
        assertEquals(listOf(file.uri), state.sharedUris)
    }

    @Test fun incomingTextCanBeCollectedBeforeConnectingOrChoosingAnAssistant() {
        val vm = model()
        compose.runOnIdle { vm.receiveShare("旅途中读到的一段文字") }
        compose.setContent { BotTheme { BotScreen(vm.state.collectAsState().value, vm) } }
        compose.onNodeWithText("旅途中读到的一段文字").assertIsDisplayed()
        compose.onNodeWithText("存入我的资料").performClick()
        compose.onNodeWithText("我的资料").assertIsDisplayed()
        compose.runOnIdle {
            assertNull(vm.state.value.sharedText)
            assertTrue(vm.state.value.bot.pending.isEmpty())
            vm.discussInAssistant("阅读笔记\n\n带给伙伴的片段")
        }
        compose.onNodeWithText("阅读笔记\n\n带给伙伴的片段").assertIsDisplayed()
        compose.onNodeWithText("存入我的资料").assertDoesNotExist()
        compose.onNodeWithText("概览").performClick()
        compose.runOnIdle { assertNull(vm.state.value.sharedText) }
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi") fun mobileDevicesRemainReadableAtNarrowWidth() {
        val vm = model()
        val device = BotDevice("synthetic", "合成的手机设备", true, true, now, now, now + 86400000, 1, "ready")
        compose.setContent { BotTheme {
            androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.background) {
                androidx.compose.foundation.lazy.LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(24.dp)) {
                    item { MobileSettings(ScreenState(bot = bot.copy(capabilities = bot.capabilities + setOf("deviceSessions", "realtimePush")),
                        deviceManaged = true, devices = listOf(device)), vm) }
                }
            }
        } }
        compose.onNodeWithText("设备与实时通知").assertIsDisplayed()
        compose.onNodeWithText("合成的手机设备 · 本机").assertIsDisplayed()
        compose.onNodeWithText("撤销").assertIsDisplayed()
        screenshot("mobile-devices-320")
    }

    @Test fun contactsSupportSearchRecoveryAndDrafts() {
        val vm = model()
        compose.setContent { BotTheme { BotScreen(ScreenState(destination = Destination.Conversations, bot = bot, drafts = mapOf("creative" to "想试试一种新写法")), vm) } }
        compose.onNodeWithText("草稿 · 想试试一种新写法").assertIsDisplayed()
        screenshot("contacts-393")
        compose.onNodeWithText("进行中 1").performClick()
        compose.onNodeWithText("阅读伙伴").assertDoesNotExist()
        compose.onNodeWithText("全部 4").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("不存在的伙伴")
        compose.onNodeWithText("没有找到相关伙伴").assertIsDisplayed()
        compose.onNodeWithText("查看全部伙伴").performClick()
        compose.onNodeWithText("阅读伙伴").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi") fun narrowChatKeepsComposerAndMenuReachable() {
        val vm = model()
        val state = ScreenState(bot = bot.copy(selected = "assistant", messages = listOf(
            Message("1", "user", "帮我整理一下这个周末想做的事。", now - 120_000),
            Message("2", "assistant", "已经整理成一份清单。先把最想做的两件事留出来，其余可以慢慢安排。", now - 60_000, "小影"),
            Message("3", "user", "好，先从阅读开始。", now),
        )), destination = Destination.Chat)
        val screen = mutableStateOf(state)
        compose.setContent { BotTheme { BotScreen(screen.value, vm) } }
        compose.onNodeWithContentDescription("消息输入框").assertIsDisplayed()
        compose.onNodeWithContentDescription("语音输入").assertIsDisplayed().assertIsEnabled()
        screenshot("chat-320")
        compose.runOnIdle {
            appearancePreferences(compose.activity).edit().putString("theme", "Dark").apply()
            screen.value = state.copy(drafts = mapOf("assistant" to "看看周末的安排"))
        }
        compose.onNodeWithContentDescription("发送消息").assertIsEnabled()
        val bounds = compose.onNodeWithContentDescription("发送消息").fetchSemanticsNode().boundsInWindow
        val width = bounds.width.toInt()
        val height = bounds.height.toInt()
        val pixels = IntArray(width * height)
        drawScreen().getPixels(pixels, 0, width, bounds.left.toInt(), bounds.top.toInt(), width, height)
        assertTrue(pixels.contains(ShadowTone.Purple.accentFor(dark = true).toArgb()))
        assertTrue(pixels.contains(ShadowTone.Purple.onAccentFor(dark = true).toArgb()))
        screenshot("chat-dark-320")
        compose.onNodeWithText("好，先从阅读开始。").performTouchInput { longClick() }
        compose.onNodeWithText("复制全文").assertIsDisplayed()
        compose.onNodeWithText("选择文字").performClick()
        compose.onNodeWithText("完成").performClick()
        compose.onNodeWithContentDescription("聊天选项").performClick()
        compose.onNodeWithText("角色与人设").assertIsDisplayed()
        compose.onNodeWithText("共享记忆").assertIsDisplayed()
    }

    @Test fun incomingMessagesDoNotInterruptHistoryAndJumpReturnsToLatest() {
        val vm = model()
        val messages = (1..40).map { Message("$it", if (it % 2 == 0) "assistant" else "user", "历史消息 $it：一起把这件事情慢慢做好。", now + it, "小影") }
        val state = mutableStateOf(ScreenState(bot = bot.copy(selected = "assistant", messages = messages), destination = Destination.Chat))
        compose.setContent { BotTheme { BotScreen(state.value, vm) } }
        val list = compose.onNode(hasScrollToIndexAction())
        list.performTouchInput { swipeDown(durationMillis = 500) }
        list.performTouchInput { swipeDown(durationMillis = 500) }
        compose.onNodeWithText("回到最新").assertIsDisplayed()
        val visibleBefore = compose.onAllNodes(hasText("历史消息", substring = true)).fetchSemanticsNodes().map { it.config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString() }
        compose.runOnIdle { state.value = state.value.copy(bot = state.value.bot.copy(messages = messages + Message("new", "assistant", "刚到的新消息", now + 100))) }
        compose.onNodeWithText("回到最新").assertIsDisplayed()
        compose.onNodeWithText("刚到的新消息").assertDoesNotExist()
        val visibleAfter = compose.onAllNodes(hasText("历史消息", substring = true)).fetchSemanticsNodes().map { it.config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString() }
        assertTrue(visibleBefore.any { it in visibleAfter })
        compose.onNodeWithText("回到最新").performClick()
        compose.onNodeWithText("刚到的新消息").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi") fun workSearchAndPaginationAreReachableOnNarrowScreen() {
        val vm = model()
        val work = Work("old", "assistant", "去年的阅读计划", "completed", "已整理", "", match = "…合成资料里的阅读顺序与依据")
        val state = ScreenState(destination = Destination.Progress, bot = bot.copy(selected = "assistant", capabilities = bot.capabilities + "workBrowse",
            workBrowser = WorkBrowserState(active = true, query = "合成资料", status = "ended", items = listOf(work), next = "next", revision = "r1", total = 127, loaded = true)))
        compose.setContent { BotTheme { BotScreen(state, vm) } }
        compose.onNodeWithContentDescription("搜索全部事项").assertIsDisplayed()
        compose.onNodeWithContentDescription("搜索").assertIsDisplayed()
        compose.onNodeWithContentDescription("清除搜索").assertIsDisplayed()
        compose.onNodeWithText("已结束", substring = false).assertIsDisplayed()
        compose.onNodeWithText(work.match).assertIsDisplayed()
        compose.onNode(hasRefreshAction("刷新事项")).assertExists()
        compose.onNodeWithContentDescription("刷新事项").assertIsDisplayed().assertIsEnabled()
        screenshot("works-search-320")
        compose.onNodeWithText("加载更多事项").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("已显示 1 / 127 项").assertIsDisplayed()
    }
    @Test fun workListReturnsToSamePositionAndRevisionChangeRemovesStaleRows() {
        val vm = model()
        val works = (1..40).map { Work("w$it", "assistant", "资料整理 $it", "completed", "已完成资料整理", "") }
        val browser = WorkBrowserState(active = true, items = works, revision = "r1", total = 40, loaded = true)
        val state = mutableStateOf(ScreenState(destination = Destination.Progress,
            bot = bot.copy(selected = "assistant", capabilities = bot.capabilities + "workBrowse", workBrowser = browser)))
        val restoration = androidx.compose.ui.test.junit4.StateRestorationTester(compose)
        restoration.setContent { BotTheme { BotScreen(state.value, vm) } }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(20)
        compose.onNodeWithText("资料整理 21").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(destination = Destination.WorkDetail) }
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle { state.value = state.value.copy(destination = Destination.Progress) }
        compose.onNodeWithText("资料整理 21").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(bot = state.value.bot.copy(workBrowser = browser.copy(items = works.take(2), revision = "r2", total = 2))) }
        compose.onNodeWithText("资料整理 1").assertIsDisplayed()
        compose.onNodeWithText("资料整理 21").assertDoesNotExist()
    }
    @Test @Config(qualifiers = "w320dp-h640dp-mdpi") fun workFiltersAndEmptyStateFitLargeType() {
        val vm = model()
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f, 2f)) {
                BotTheme { BotScreen(ScreenState(destination = Destination.Progress, bot = bot.copy(selected = "assistant", capabilities = bot.capabilities + "workBrowse",
                    workBrowser = WorkBrowserState(active = true, query = "不存在", loaded = true))), vm) }
            }
        }
        compose.onNodeWithContentDescription("搜索全部事项").assertIsDisplayed()
        compose.onNodeWithContentDescription("清除搜索").assertIsDisplayed()
        compose.onNodeWithText("没有找到相关事项，试试其他关键词或状态。").assertIsDisplayed()
        assertTrue(compose.onNodeWithText("已结束").getUnclippedBoundsInRoot().right <= 300.dp)
        compose.onNodeWithContentDescription("刷新事项").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText("等我回答").assertIsDisplayed()
        screenshot("works-large-type-320")
    }

    private fun commitmentPage() = CommitmentPage("assistant", "host", 0, "r1", listOf(Commitment("c", "assistant", "一起读完这本书", "waiting", "commitment", "ongoing", 1,
        "已经读完开篇", false, "user_input", "等你提供下一章材料", null, "w", setOf("commitment.pause", "commitment.resume", "commitment.cancel"))), false)
    @Test @Config(qualifiers = "w320dp-h640dp-mdpi") fun commitmentsShowWaitAndDistinctControlsOnNarrowScreen() {
        val vm = model(); val page = commitmentPage()
        compose.setContent { BotTheme { BotScreen(ScreenState(destination = Destination.Commitments,
            bot = bot.copy(selected = "assistant", capabilities = bot.capabilities + "commitmentDetails", commitments = CommitmentState(active = true, page = page))), vm) } }
        compose.onNodeWithText("等你提供下一章材料").assertIsDisplayed()
        screenshot("commitments-wait-320")
        compose.onNodeWithText("查看事项操作").performClick()
        compose.onNodeWithText("当前完整目标与要求").assertIsDisplayed()
        compose.onNodeWithText("继续跟进").performScrollTo().assertIsDisplayed(); compose.onNodeWithText("确认目标已完成").assertDoesNotExist()
        val pause = compose.onNodeWithText("暂停跟进").getUnclippedBoundsInRoot()
        val resume = compose.onNodeWithText("继续跟进").getUnclippedBoundsInRoot()
        assertEquals(pause.top, resume.top)
        assertTrue(pause.left < resume.left)
        screenshot("commitments-actions-320")
        compose.onNodeWithText("查看关联工作与成果").performScrollTo().assertIsDisplayed()
    }
    @Test fun pendingTextCanBeCopiedAndRetainedWithoutRequeueing() {
        val vm = model()
        val command = PendingCommand("command-one", "assistant", "原消息", 1)
        compose.setContent { BotTheme { PendingCommandActions(command, ScreenState(bot = bot), vm) } }
        compose.onNodeWithText("移除记录").performClick()
        compose.onNodeWithText("复制内容").performClick()
        compose.onNodeWithText("已复制").assertExists()
        val clipboard = compose.activity.getSystemService(android.content.ClipboardManager::class.java)
        assertEquals("原消息", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        compose.onNodeWithText("保留记录").performClick()
        compose.onNodeWithText("确认移除本机记录").assertDoesNotExist()
        compose.onNodeWithText("重试").assertExists()
    }

    @Test fun commitmentRefreshKeepsExpandedControlsAndWithdrawsStaleContentButNotPendingReceipt() {
        val vm = model(); val page = commitmentPage()
        val screen = mutableStateOf(ScreenState(destination = Destination.Commitments,
            bot = bot.copy(selected = "assistant", capabilities = bot.capabilities + "commitmentDetails", commitments = CommitmentState(active = true, page = page))))
        compose.setContent { BotTheme { BotScreen(screen.value, vm) } }
        compose.onNodeWithText("查看事项操作").performClick()
        compose.runOnIdle { screen.value = screen.value.copy(bot = screen.value.bot.copy(commitments = CommitmentState(active = true, page = page.copy()))) }
        compose.onNodeWithText("事项操作").assertIsDisplayed()
        compose.runOnIdle { screen.value = screen.value.copy(bot = screen.value.bot.copy(commitments = CommitmentState(active = true, error = "读取失败"), pending = listOf(
            PendingCommand("command-one", "assistant", "", 1, action = "commitment.pause", commitmentId = "c", expectedVersion = 1)))) }
        compose.onNodeWithText("一起读完这本书").assertDoesNotExist()
        compose.onNodeWithText("重试原操作").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("移除待发记录").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("确认移除本机记录").assertExists()
        compose.onNodeWithText("保留记录").performScrollTo().performClick()
        compose.onNodeWithText("移除待发记录").assertExists()
    }
    @Test @Config(qualifiers = "w320dp-h640dp-mdpi") fun commitmentFiltersAndEmptyStateFitLargeType() {
        val vm = model()
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f, 2f)) {
                BotTheme { BotScreen(ScreenState(destination = Destination.Commitments,
                    bot = bot.copy(selected = "assistant", capabilities = bot.capabilities + "commitmentDetails", commitments = CommitmentState(active = true, page = commitmentPage().copy(items = emptyList())))), vm) }
            }
        }
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("当前范围没有持续事项。"))
        compose.onNodeWithText("当前范围没有持续事项。").assertIsDisplayed()
        assertTrue(compose.onNodeWithText("全部").getUnclippedBoundsInRoot().right <= 300.dp)
        screenshot("commitments-empty-large-type-320")
        compose.onNode(hasRefreshAction("刷新持续事项")).assertExists()
        compose.onNodeWithContentDescription("刷新持续事项").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText("重新读取持续事项").assertDoesNotExist()
    }

    private fun growthPage() = GrowthPage("assistant", "assistant", "小影",
        listOf(GrowthHabit("回复简短，通常一两句", "今天回复简短一点。", "day")),
        listOf(GrowthView("现场录音的留白", "我更喜欢保留一小段现场的安静。", "developing", "材料里保留了钟声之间的短暂安静。", "合成电台录音")), revision = "r1")

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi") fun growthShowsCurrentHabitsAndExpandsReadingEvidenceOnNarrowScreen() {
        val vm = model(); val page = growthPage()
        compose.setContent { BotTheme { BotScreen(ScreenState(destination = Destination.Growth,
            bot = bot.copy(selected = "assistant", capabilities = bot.capabilities + "growth", growth = GrowthState(active = true, page = page))), vm) } }
        compose.onNodeWithText("成长手记").assertIsDisplayed()
        compose.onNodeWithText("今天适用").assertIsDisplayed()
        compose.onNodeWithText("今天回复简短一点。").assertIsDisplayed()
        screenshot("growth-habits-320")
        compose.onNodeWithText("阅读看法 1").performClick()
        compose.onNodeWithText("查看阅读依据").performScrollTo().performClick()
        compose.onNodeWithText("合成电台录音").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("材料里保留了钟声之间的短暂安静。").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("带回聊天讨论").performScrollTo().assertIsDisplayed()
        screenshot("growth-evidence-320")
    }
    @Test fun growthUnchangedReadPreservesExpandedEvidenceAndFailureWithdrawsQuotes() {
        val vm = model(); val page = growthPage()
        val state = mutableStateOf(ScreenState(destination = Destination.Growth,
            bot = bot.copy(selected = "assistant", capabilities = bot.capabilities + "growth", growth = GrowthState(active = true, page = page))))
        compose.setContent { BotTheme { BotScreen(state.value, vm) } }
        compose.onNodeWithText("阅读看法 1").performClick()
        compose.onNodeWithText("查看阅读依据").performScrollTo().performClick()
        compose.onNodeWithText("合成电台录音").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(bot = state.value.bot.copy(growth = state.value.bot.growth.copy(page = page.copy()))) }
        compose.onNodeWithText("收起阅读依据").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(bot = state.value.bot.copy(growth = GrowthState(active = true, error = "暂时无法读取成长手记，请重试。"))) }
        compose.onNodeWithText("今天回复简短一点。").assertDoesNotExist()
        compose.onNodeWithText("合成电台录音").assertDoesNotExist()
        compose.onNodeWithText("暂时无法读取成长手记，请重试。").assertIsDisplayed()
        compose.onNodeWithText("重试").assertIsDisplayed()
    }
    @Test @Config(qualifiers = "w320dp-h640dp-mdpi") fun growthEmptyStateSupportsLargeTypeWithoutClaimingNoMemory() {
        val vm = model(); val page = growthPage().copy(habits = emptyList(), views = emptyList())
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f, 2f)) {
                BotTheme { BotScreen(ScreenState(destination = Destination.Growth,
                    bot = bot.copy(selected = "assistant", capabilities = bot.capabilities + "growth", growth = GrowthState(active = true, page = page))), vm) }
            }
        }
        compose.onNodeWithText("还没有可沿用的相处习惯。").performScrollTo().assertIsDisplayed()
        assertTrue(compose.onNodeWithText("阅读看法 0").getUnclippedBoundsInRoot().right <= 300.dp)
        screenshot("growth-empty-large-type-320")
        compose.onNode(hasRefreshAction("刷新成长手记")).assertExists()
    }

    @Test fun workFiltersAndResultsRemainReadable() {
        val vm = model()
        val running = Work("w1", "assistant", "整理一份周末阅读计划", "running", "已选出两篇适合周末阅读的文章。", "正在补充阅读顺序", version = 1)
        val stopped = running.copy(id = "w2", goal = "上一轮计划", state = "superseded")
        val state = mutableStateOf(ScreenState(bot = bot.copy(selected = "assistant", works = listOf(running, stopped)), destination = Destination.Progress))
        compose.setContent { BotTheme { BotScreen(state.value, vm) } }
        compose.onNodeWithText("进行中 1").performClick()
        compose.onNodeWithText("上一轮计划").assertDoesNotExist()
        compose.onNodeWithText("已结束 1").performClick()
        compose.onNodeWithText("上一轮计划").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(destination = Destination.WorkDetail, viewedWorkId = "w1", bot = state.value.bot.copy(workDetail = WorkDetail(
            running, listOf(PlanStep("收集适合周末读的文章", "completed"), PlanStep("安排阅读顺序", "in_progress")),
            listOf(WorkRun("r", "running", now, 0, "正在核对文章", false)),
            listOf(Artifact("a", "周末阅读清单.txt", 1536, "text/plain", true)), setOf("work.resume", "work.cancel"), false, false))) }
        compose.onNodeWithText("周末阅读清单.txt").assertIsDisplayed()
        screenshot("work-393")
    }
    @Test fun restoredAttachmentCanOnlyRetryWithALocalCopy() {
        val vm = model()
        val interrupted = AttachmentDraft("unread", "content://synthetic/unread", "未读完.pdf")
        val saved = AttachmentDraft("saved", "content://synthetic/saved", "已保存.pdf", localReady = true)
        val disk = StateCodec.encode(SavedState(attachmentDrafts = mapOf("assistant" to listOf(interrupted, saved))))
        val restored = StateCodec.decode(disk).attachmentDrafts.getValue("assistant")
        compose.setContent { BotTheme { AttachmentDrafts(restored, vm) } }
        compose.onNodeWithContentDescription("重试上传 未读完.pdf").assertDoesNotExist()
        compose.onNodeWithContentDescription("移除附件 未读完.pdf").assertIsDisplayed()
        compose.onNodeWithContentDescription("重试上传 已保存.pdf").assertIsDisplayed()
    }

    @Test fun attachmentDraftsBlockIncompleteSendsAndOfferBothPickers() {
        val vm = model()
        val original = Attachment("upload-file-001", "阅读材料.pdf", "application/pdf", 18400, "a".repeat(64), "assetv_original")
        val ready = AttachmentDraft(original.id, "content://synthetic/file", original.name, "ready", uploaded = original)
        val failed = AttachmentDraft("upload-file-002", "content://synthetic/image", "周末照片.png", "failed", "网络中断，请重试。",
            mediaType = "image/png")
        val state = mutableStateOf(ScreenState(bot = bot.copy(selected = "assistant", messages = listOf(
            Message("attachment-message", "user", "这份材料可以一起参考。", now, attachments = listOf(original))
        )), destination = Destination.Chat, attachmentDrafts = mapOf("assistant" to listOf(ready, failed))))
        compose.setContent { BotTheme { BotScreen(state.value, vm) } }
        compose.onNodeWithContentDescription("发送消息").assertIsNotEnabled()
        compose.onNodeWithContentDescription("重试上传 周末照片.png").assertIsDisplayed()
        screenshot("attachments-393")
        compose.runOnIdle { state.value = state.value.copy(attachmentDrafts = mapOf("assistant" to listOf(ready))) }
        compose.onNodeWithContentDescription("发送消息").assertIsEnabled()
        compose.onNodeWithContentDescription("添加图片或文件").performClick()
        compose.onNodeWithText("选择图片").assertIsDisplayed()
        compose.onNodeWithText("选择文件").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi") fun memoryActionsStayInlineAndShowOriginalSources() {
        val vm = model()
        val item = MemoryItem("memory", "周末喜欢读历史书。", "preference", 2)
        val state = ScreenState(bot = bot.copy(selected = "assistant", capabilities = bot.capabilities + "memoryActions",
            memoryBrowser = MemoryBrowserState(items = listOf(item), detail = MemoryDetail(item, listOf(MemorySource("source", "周末我想读一点历史。", "2026-11-06", false))))), destination = Destination.Memories)
        compose.setContent { BotTheme { BotScreen(state, vm) } }
        compose.onNodeWithText("更正").performClick()
        compose.onNodeWithText("保存更正").assertIsDisplayed().assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextReplacement("  周末喜欢读历史书。 ")
        compose.onNodeWithText("保存更正").assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextReplacement("周末喜欢读小说。")
        compose.onNodeWithText("保存更正").assertIsEnabled()
        compose.onNodeWithText("少提").performClick()
        compose.onNodeWithText("有未保存的更正", substring = true).assertExists()
        compose.onNodeWithText("更正").performClick()
        compose.onNodeWithText("周末喜欢读小说。").assertExists()
        screenshot("memory-edit-320")
        compose.onNodeWithText("遗忘").performClick()
        compose.onNodeWithText("遗忘相关内容").assertIsDisplayed()
    }
    @Test @Config(qualifiers = "w320dp-h640dp-mdpi") fun memorySearchAndTypeFilterFitNarrowScreens() {
        val vm = model()
        val state = ScreenState(bot = bot.copy(selected = "assistant", capabilities = bot.capabilities + setOf("memoryActions", "memoryBrowse"),
            memoryBrowser = MemoryBrowserState(active = true, query = "茶", kind = "preference", loaded = true, revision = "r1", next = "next",
                items = listOf(MemoryItem("tea", "周末读书时喜欢喝红茶。", "preference", 1)))), destination = Destination.Memories)
        compose.setContent { BotTheme { BotScreen(state, vm) } }
        compose.onNodeWithContentDescription("搜索全部有效记忆").assertIsDisplayed()
        compose.onNodeWithText("周末读书时喜欢喝红茶。").assertIsDisplayed()
        compose.onNodeWithText("加载更多记忆").performScrollTo().assertIsDisplayed()
        compose.onNode(hasRefreshAction("刷新记忆")).assertExists()
        compose.onNodeWithContentDescription("刷新记忆").assertIsDisplayed().assertIsEnabled()
        screenshot("memory-search-320")
        compose.onNode(hasText("偏好") and isSelected()).assertIsDisplayed()
        compose.onNodeWithText("虚构情境").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("全部类型").performScrollTo().assertIsDisplayed().performClick()
        compose.onNode(hasSetTextAction() and hasText("茶")).assertExists()
    }
    @Test fun memoryEmptyAndLegacyStatesAreExplicit() {
        val vm = model()
        val state = mutableStateOf(ScreenState(bot = bot.copy(capabilities = bot.capabilities + "memoryBrowse",
            memoryBrowser = MemoryBrowserState(active = true, query = "不存在", loaded = true)), destination = Destination.Memories))
        compose.setContent { BotTheme { BotScreen(state.value, vm) } }
        compose.onNodeWithText("没有找到相关记忆，试试其他关键词或类型。").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(bot = bot.copy(memoryBrowser = MemoryBrowserState(active = true, loaded = true))) }
        compose.onNodeWithText("当前服务显示最近 100 条有效记忆；升级服务后可搜索和翻页。").assertIsDisplayed()
        compose.onNodeWithContentDescription("搜索全部有效记忆").assertDoesNotExist()
    }
    @Test fun archivedContactsDoNotDisappearAndSearchResultsShowFullText() {
        val vm = model()
        val state = mutableStateOf(ScreenState(destination = Destination.Conversations, bot = bot.copy(roles = roles.map { if (it.id == "reading") it.copy(archived = true) else it }, capabilities = bot.capabilities + "contactArchive")))
        compose.setContent { BotTheme { BotScreen(state.value, vm) } }
        compose.onNodeWithText("阅读伙伴").assertDoesNotExist()
        compose.onNodeWithText("已归档").performClick()
        compose.onNodeWithText("阅读伙伴").assertIsDisplayed()
        screenshot("archive-393")
        compose.runOnIdle { state.value = state.value.copy(bot = state.value.bot.copy(roles = roles)) }
        compose.onNodeWithText("暂时没有归档的伙伴").assertIsDisplayed()
        compose.onNodeWithText("查看全部伙伴").performClick()
        compose.onNodeWithText("阅读伙伴").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(destination = Destination.Search, bot = bot.copy(selected = "assistant", searchQuery = "历史", searchDone = true,
            searchResults = listOf(Message("old", "assistant", "这条历史消息可以直接阅读和复制。", now, "小影")), searchCursor = "more")) }
        compose.onNodeWithText("这条历史消息可以直接阅读和复制。").assertIsDisplayed()
        compose.onNodeWithText("更多结果").assertIsDisplayed()
        screenshot("history-search-393")
    }
    @Test @Config(qualifiers = "w320dp-h640dp-mdpi") fun createPartnerEnablesChatAfterNaming() {
        val vm = model()
        compose.setContent { BotTheme { BotScreen(ScreenState(destination = Destination.CreateRole, bot = bot), vm) } }
        compose.onNodeWithText("开始聊天").assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextInput("写作伙伴")
        compose.onNodeWithText("开始聊天").assertIsEnabled()
        screenshot("create-role-320")
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi") fun originalAndTextPreviewsKeepTheirActionsReachable() {
        val vm = model()
        val attachment = Attachment("reader-document", "阅读报告.pdf", "application/pdf", 3, "a".repeat(64), "assetv_reader")
        val preview = kotlinx.coroutines.runBlocking {
            AttachmentPreviewData.receive(compose.activity, attachment, PreviewSource("assistant")) { it.write(byteArrayOf(1, 2, 3)) }
        }
        preview.use {
            val state = mutableStateOf(ScreenState(destination = Destination.AttachmentPreview, bot = bot, attachmentPreview = preview))
            compose.setContent { BotTheme { BotScreen(state.value, vm) } }
            compose.onNodeWithText("保存原件").assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithText("PDF 文档", substring = true).assertIsDisplayed()
            screenshot("attachment-preview-320")
            val text = ArtifactText("text", "report", "阅读计划.txt", "周末阅读两章，周日整理笔记。", false)
            compose.runOnIdle { state.value = ScreenState(destination = Destination.ArtifactPreview,
                viewedArtifactId = text.id, viewedWorkId = text.workId, bot = bot.copy(artifactText = text)) }
            compose.onNodeWithText(text.text).assertIsDisplayed()
            screenshot("artifact-preview-320")
        }
    }

    @Test fun fileResultsOfferSaveAndShareAlongsidePreview() {
        val vm = model()
        val work = Work("report", "assistant", "整理阅读报告", "completed", "报告已完成。", "", 1)
        val state = ScreenState(bot = bot.copy(selected = "assistant", capabilities = bot.capabilities + "artifactDownload",
            workDetail = WorkDetail(work, emptyList(), emptyList(), listOf(Artifact("pdf", "阅读报告.pdf", 1024, "application/pdf", false, "a".repeat(64), true)), emptySet(), false, false)),
            destination = Destination.WorkDetail, viewedWorkId = work.id)
        compose.setContent { BotTheme { BotScreen(state, vm) } }
        compose.onNodeWithText("保存").assertIsDisplayed(); compose.onNodeWithText("分享").assertIsDisplayed()
        screenshot("artifact-export-393")
    }
    @Test @Config(qualifiers = "w320dp-h640dp-mdpi") fun personaCardsDuplicateRemoveAndKeepSaveReachable() {
        val original = PersonaSettings("assistant", 1, "default", true,
            listOf(PersonaCard("default", "默认", "小影", "自然交流", true)))
        val draft = mutableStateOf(original)
        var saved: PersonaSettings? = null
        compose.setContent { BotTheme { androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.background) {
            PersonaForm(draft.value, false, { draft.value = it }, { saved = it }, {}, {}, {})
        } } }
        compose.onNodeWithContentDescription("管理人设卡").performClick()
        compose.onNodeWithText("导入人设").assertIsDisplayed()
        compose.onNodeWithText("移除").assertIsNotEnabled()
        compose.onNodeWithText("复制当前卡").performClick()
        compose.onNode(hasText("默认 (2)") and !hasSetTextAction()).assertIsDisplayed()
        screenshot("persona-cards-320")
        compose.onNodeWithContentDescription("管理人设卡").performClick()
        compose.onNodeWithText("移除").performClick()
        assertEquals(original, draft.value)
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("保存人设"))
        compose.onNodeWithText("保存人设").assertIsEnabled().performClick()
        assertEquals(original, saved)
    }

    @Test fun personaWithMissingActiveCardCanBeRecoveredBySelectingASavedCard() {
        val draft = mutableStateOf(PersonaSettings("assistant", 1, "missing", true,
            listOf(PersonaCard("default", "默认", "小影", "", true))))
        compose.setContent { BotTheme { PersonaForm(draft.value, false, { draft.value = it }, {}, {}, {}, {}) } }
        compose.onNodeWithText("保存人设").assertIsNotEnabled()
        compose.onNodeWithText("默认").performClick()
        assertEquals("default", draft.value.active)
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("保存人设"))
        compose.onNodeWithText("保存人设").assertIsEnabled()
    }

    @Test fun collectingReferenceKeepsTheSourceRouteForBack() {
        val vm = model()
        compose.runOnUiThread {
            val ref = ResourceRef("foliant.trade", "1")
            val detail = Destination.Resource(ref, Destination.Chat)
            for (source in listOf(Destination.Chat, detail, Destination.Ecosystem, Destination.Profile)) {
                vm.navigate(source)
                vm.collectReference("记录摘要")
                assertEquals(Destination.Library, vm.state.value.destination)
                assertEquals(source, vm.state.value.libraryOrigin)
                vm.collectReference("更新摘要")
                assertEquals(source, vm.state.value.libraryOrigin)
                vm.navigate(vm.state.value.libraryOrigin)
                assertEquals(source, vm.state.value.destination)
                assertNull(vm.state.value.libraryIncomingText)
            }
        }
    }

    @Test fun waitingReplyIndicatorYieldsToStreamingAndStaysInItsConversation() {
        val selected = bot.copy(selected = "assistant")
        val state = mutableStateOf(ScreenState(bot = selected, destination = Destination.Chat, replyWait = ReplyWait("assistant", null)))
        val vm = model()
        compose.setContent { BotTheme { BotScreen(state.value, vm) } }
        compose.onNodeWithText("等待伙伴回复…").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(bot = selected.copy(liveReply = LiveReply("live", "**部分结果**"))) }
        compose.onNodeWithText("等待伙伴回复…").assertDoesNotExist()
        compose.onNodeWithText("部分结果").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(bot = selected.copy(selected = "another")) }
        compose.onNodeWithText("等待伙伴回复…").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi") fun contextLocatesAnchorAndPrependingPreservesReadingPosition() {
        val rows = (1..40).map { Message("$it", "user", "历史消息 $it：周末一起阅读。", now + it) }
        val page = mutableStateOf(MessageContextPage("host", "assistant", 0, MessageRef("20", "user"), rows, "older", "newer"))
        compose.setContent { BotTheme { androidx.compose.material3.Surface {
            MessageContextView(page.value, "阅读", false, false, {}, {}, {})
        } } }
        compose.onNodeWithText(rows[19].text).assertIsDisplayed()
        screenshot("history-context-320")
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToIndex(25)
        compose.onNodeWithText(rows[24].text).assertIsDisplayed()
        compose.runOnIdle { page.value = page.value.copy(items = (1..10).map { Message("old$it", "user", "更早消息 $it", now - it) } + rows) }
        compose.onNodeWithText(rows[24].text).assertIsDisplayed()
        compose.onNodeWithContentDescription("定位消息").performClick()
        compose.onNodeWithText(rows[19].text).assertIsDisplayed()
    }

    @Test fun editingMessageSearchHidesPreviousHitsAndPagingUntilTheQueryMatches() {
        val vm = model()
        val hit = Message("last", "user", "很长的开头".repeat(40) + "\n周末阅读计划", now)
        val state = ScreenState(bot = bot.copy(selected = "assistant", searchQuery = "阅读", searchDone = true,
            searchResults = listOf(hit), searchCursor = "next", capabilities = bot.capabilities + "messageContext"), destination = Destination.Search)
        compose.setContent { BotTheme { BotScreen(state, vm) } }
        compose.onNodeWithText("周末阅读计划", substring = true).assertIsDisplayed()
        val field = compose.onNodeWithContentDescription("搜索这个聊天的全部记录")
        field.performTextReplacement("运动")
        compose.onNodeWithText("周末阅读计划", substring = true).assertDoesNotExist()
        compose.onNodeWithText("更多结果").assertDoesNotExist()
        field.performTextReplacement("阅读 ")
        compose.onNodeWithText("更多结果").assertIsDisplayed()
        field.performTextClearance()
        compose.onNodeWithText("输入关键词，在当前聊天中查找消息。").assertIsDisplayed()
    }

    @Test fun returningFromContextPreservesSearchScrollPosition() {
        val rows = (1..40).map { Message("$it", "user", "搜索结果 $it：周末阅读。", now + it) }
        val vm = model()
        val state = mutableStateOf(ScreenState(bot = bot.copy(selected = "assistant", searchQuery = "阅读", searchDone = true,
            searchResults = rows, capabilities = bot.capabilities + "messageContext"), destination = Destination.Search))
        val restoration = androidx.compose.ui.test.junit4.StateRestorationTester(compose)
        restoration.setContent { BotTheme { BotScreen(state.value, vm) } }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(20)
        compose.onNodeWithText(rows[20].text).assertIsDisplayed()
        compose.onNode(hasText(rows[20].text) and hasClickAction()).assertIsDisplayed()
        compose.onNodeWithText("查看前后文").assertDoesNotExist()
        screenshot("history-search-context-393")
        compose.runOnIdle { state.value = state.value.copy(destination = Destination.MessageContext, bot = state.value.bot.copy(
            messageContext = MessageContextPage("host", "assistant", 0, MessageRef("21", "user"), rows, null, null))) }
        compose.onNodeWithText(rows[20].text).assertIsDisplayed()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(6)
        compose.runOnIdle { state.value = state.value.copy(destination = Destination.AttachmentPreview,
            attachmentOrigin = Destination.MessageContext) }
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle { state.value = state.value.copy(destination = Destination.MessageContext) }
        compose.onNodeWithText(rows[5].text).assertIsDisplayed()
        compose.onNodeWithText(rows[0].text).assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(destination = Destination.Search, bot = state.value.bot.copy(messageContext = null)) }
        compose.onNodeWithText(rows[20].text).assertIsDisplayed()
        compose.onNodeWithText(rows[0].text).assertDoesNotExist()
    }

    @Test @Config(sdk = [37]) fun localNetworkPermissionIsOptionalForPublicLogin() {
        val phone = org.robolectric.Shadows.shadowOf(compose.activity.application)
        phone.denyPermissions(android.Manifest.permission.ACCESS_LOCAL_NETWORK)
        val vm = model()
        val settings = ScreenState(destination = Destination.Settings, baseUrl = "https://example.com/dsh/")
        compose.setContent { BotTheme { BotScreen(settings, vm) } }
        compose.onNodeWithText("连接局域网服务时授权").performScrollTo().assertIsEnabled()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("使用统一账号登录"))
        compose.onNodeWithText("使用统一账号登录").assertIsEnabled()
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi") fun unifiedLoginIsPrimaryAndLegacySecretsStayCollapsed() {
        val vm = model()
        compose.setContent { BotTheme { BotScreen(ScreenState(destination = Destination.Settings, baseUrl = "https://example.com/dsh/"), vm) } }
        compose.onNodeWithText("连接局域网服务时授权").assertDoesNotExist()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("使用统一账号登录"))
        compose.onNodeWithText("使用统一账号登录").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText("当前启动口令").assertDoesNotExist()
        screenshot("oidc-login-320")
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("使用启动口令连接"))
        compose.onNodeWithText("使用启动口令连接").performClick()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("当前启动口令"))
        compose.onNodeWithText("当前启动口令").assertIsDisplayed()
    }

    @Test fun readOnlyGatewayWithdrawsSendAndWorkControls() {
        val vm = model()
        val state = ScreenState(destination = Destination.Chat, directGateway = true,
            bot = bot.copy(selected = "assistant", capabilities = setOf("messageHistory")))
        compose.setContent { BotTheme { BotScreen(state, vm) } }
        compose.onNodeWithContentDescription("发送消息").assertDoesNotExist()
        compose.onNodeWithContentDescription("搜索聊天记录").assertIsDisplayed()
        compose.onNodeWithContentDescription("聊天选项").performClick()
        compose.onNodeWithText("事项与成果").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi") fun gatewayFormUsesIndependentAddressAndCredential() {
        val vm = model()
        compose.setContent { BotTheme { BotScreen(ScreenState(destination = Destination.Settings, baseUrl = "https://example.com/dsh/"), vm) } }
        compose.onNodeWithText("助手网关").performClick()
        compose.onNodeWithText("使用统一账号登录").assertDoesNotExist()
        compose.onNodeWithText("https://example.com/dsh/").assertDoesNotExist()
        compose.onNodeWithText("Product API 根地址").performTextInput("https://example.com/bridge/")
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("网关访问令牌"))
        compose.onNodeWithText("网关访问令牌").performTextInput("synthetic")
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("连接"))
        compose.onNodeWithText("连接", useUnmergedTree = true).performScrollTo().assertIsEnabled()
        compose.onNodeWithText("Losna / DSH").performScrollTo().performClick()
        compose.onNodeWithText("网关访问令牌").assertDoesNotExist()
        compose.onNodeWithText("https://example.com/dsh/").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi") fun commitmentSearchShowsFullCountAndMoreWithoutClaimingLegacyWindow() {
        val item = Commitment("c", "assistant", "合成持续阅读目标", "active", "commitment", "ongoing", 1, "", false, "", "", null, null, setOf("commitment.pause"), "命中较早的阅读结果")
        val page = CommitmentPage("assistant", "host", 0, "revision", listOf(item), true, query = "阅读", status = "ongoing", next = "next", total = 123)
        val state = ScreenState(bot = bot.copy(selected = "assistant", capabilities = bot.capabilities + setOf("commitments", "commitmentDetails", "commitmentBrowse"),
            commitments = CommitmentState(active = true, page = page, query = "阅读")), destination = Destination.Commitments)
        compose.setContent { BotTheme { BotScreen(state, model()) } }
        compose.onNodeWithContentDescription("搜索目标、结果和等待条件").assertIsDisplayed()
        compose.onNodeWithText("共 123 项，已加载 1 项").performScrollTo().assertIsDisplayed()
        screenshot("commitments-search-320")
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("加载更多持续事项"))
        compose.onNodeWithText("加载更多持续事项").assertIsDisplayed()
    }

    private fun handoffState(view: Boolean = true): ScreenState {
        val session = BrowserSession("page", "work", "assistant", 2, "请核对合成资料并填写验证码")
        val page = BrowserView("page", "work", "assistant", "host", 0, 2, "handoff", "合成资料页面", "仅用于布局验证", controls = listOf(
            BrowserControl("e0", "验证码", "input", "password", true, false), BrowserControl("e1", "提交合成记录", "button", "", false, false)))
        return ScreenState(bot = bot.copy(selected = "assistant", capabilities = bot.capabilities + "browserHandoff",
            browser = BrowserHandoffState(active = true, sessions = listOf(session), view = if (view) page else null, loaded = true)), destination = Destination.Browser)
    }
    @Test @Config(qualifiers = "w320dp-h640dp-mdpi") fun browserHandoffNarrowControlsAndReturnRemainReachable() {
        val state = mutableStateOf(handoffState()); val vm = model()
        compose.setContent { BotTheme { BotScreen(state.value, vm) } }
        compose.onNodeWithText("交回伙伴").assertIsDisplayed()
        compose.onNodeWithText("仅用于布局验证").assertDoesNotExist()
        compose.onNodeWithContentDescription("查看页面文字").assertIsDisplayed().performClick()
        compose.onNodeWithText("仅用于布局验证").assertIsDisplayed()
        compose.onNodeWithText("完成").performClick()
        compose.onNodeWithText("选择页面控件").performScrollTo().performClick()
        compose.onNodeWithText("验证码").performClick()
        compose.onNodeWithText("填写内容（不保存）").performScrollTo().performTextInput("synthetic-code")
        compose.onNodeWithText("填写选中控件").performScrollTo().assertIsDisplayed()
        val click = compose.onNodeWithText("点击选中控件").assertIsDisplayed().getUnclippedBoundsInRoot()
        val fill = compose.onNodeWithText("填写选中控件").getUnclippedBoundsInRoot()
        assertEquals(click.top, fill.top)
        assertTrue(click.right < fill.left)
        screenshot("browser-controls-320")
        compose.onNodeWithText("交回伙伴").assertIsDisplayed()
        compose.onNodeWithContentDescription("刷新接手列表").assertDoesNotExist()
        compose.runOnIdle { state.value = handoffState(false) }
        compose.onNodeWithText("填写内容（不保存）").assertDoesNotExist()
        compose.onNodeWithText("查看并接手").assertIsDisplayed()
        compose.onNodeWithContentDescription("查看页面文字").assertDoesNotExist()
        compose.onNodeWithContentDescription("刷新接手列表").assertIsDisplayed()
        screenshot("browser-list-320")
    }
    @Test @Config(qualifiers = "w320dp-h640dp-mdpi") fun browserHandoffDoubleFontKeepsActionsAccessible() {
        val vm = model()
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f, 2f)) {
                BotTheme { BotScreen(handoffState(), vm) }
            }
        }
        compose.onNodeWithText("交回伙伴").assertIsDisplayed()
        screenshot("browser-large-font-320")
        compose.onNodeWithText("选择页面控件").performScrollTo().performClick()
        compose.onNodeWithText("验证码").performClick()
        compose.onNodeWithText("点击选中控件").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("填写选中控件").performScrollTo().assertIsDisplayed()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("打开原事项"))
        compose.onNodeWithText("打开原事项").assertIsDisplayed()
        compose.onNodeWithText("交回伙伴").assertIsDisplayed()
    }
    @Test fun browserUnknownOutcomeHasNoRetryButtonOrStaleControls() {
        val state = handoffState().let { it.copy(bot = it.bot.copy(browser = BrowserHandoffState(active = true, notice = "操作结果未知。请重新查看页面核对，不要重复点击。"))) }
        compose.setContent { BotTheme { BotScreen(state, model()) } }
        compose.onNode(hasRefreshAction("刷新接手列表")).assertExists()
        compose.onNodeWithText("点击选中控件").assertDoesNotExist()
        compose.onNodeWithText("交回伙伴").assertDoesNotExist()
    }

}
