package com.shadow.app

import android.app.Application
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.CompletableDeferred
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.shadow.bot.*
import com.shadow.app.life.JournalTestKeys
import com.shadow.app.life.LocalLifeLaunch
import com.shadow.app.life.LifeWorkspaceActivity
import com.shadow.app.life.LifeWorkspacePage
import com.shadow.app.life.testLifeSession
import com.shadow.app.life.withLifeTestServer
import com.shadow.life.ShadowApp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EcosystemScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi")
    fun scopedAssistantResultsLoadAfterPartnerRefreshAndReturnToTheRightSearch() {
        val roles = listOf(BotRole("a", "first", "甲"), BotRole("b", "second", "乙"))
        val calls = mutableListOf<Triple<String, String, Int>>()
        val api = java.lang.reflect.Proxy.newProxyInstance(ProductApi::class.java.classLoader,
            arrayOf(ProductApi::class.java)) { _, method, args ->
            when (method.name) {
                "handshake" -> Handshake("test", roles, setOf("workBrowse"))
                "snapshot" -> Snapshot("test", roles.single { it.id == args[0] }.conversationId, emptyList(), emptyList(), 1)
                "workPage" -> {
                    val entry = args[0] as String
                    val query = args[1] as String
                    val limit = args[5] as Int
                    calls.add(Triple(entry, query, limit))
                    val items = (1..minOf(limit, 4)).map {
                        Work("$entry$it", entry, "$entry 事项 $it", "waiting", "", "")
                    }
                    WorkPage("test", 0, entry, query, "", "r", items, if (limit < 4) "next" else null, 4)
                }
                else -> error(method.name)
            }
        } as ProductApi
        val repo = BotRepository(api, object : StateStore {
            override fun read() = SavedState()
            override fun write(state: SavedState) = Unit
        })
        kotlinx.coroutines.runBlocking { repo.refresh() }
        val vm = BotViewModel(compose.activity.application)
        BotViewModel::class.java.getDeclaredField("repository").apply { isAccessible = true }.set(vm, repo)
        compose.runOnIdle { vm.navigate(Destination.OverviewSearch) }
        compose.setContent { BotTheme {
            BotScreen(vm.state.collectAsState().value.copy(bot = repo.state.collectAsState().value), vm)
        } }
        compose.onNodeWithText("事项").performClick()
        compose.onNodeWithContentDescription("搜索助手事项").performTextInput("复盘")
        compose.onNodeWithText("全部伙伴").performClick()
        compose.onNodeWithText("乙").performClick()
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("b 事项 1").assertIsDisplayed()
        compose.onNodeWithText("a 事项 1").assertDoesNotExist()
        compose.onNodeWithText("查看全部事项结果").performScrollTo().performClick()
        compose.waitUntil(5_000) {
            compose.waitForIdle()
            repo.state.value.workBrowser.loaded || !repo.state.value.busy && repo.state.value.error != null
        }
        assertTrue(repo.state.value.workBrowser.loaded)
        compose.onNodeWithContentDescription("搜索全部事项").assertTextContains("复盘")
        assertEquals(Triple("b", "复盘", 50), calls.last())
        assertEquals(4, repo.state.value.workBrowser.items.size)
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithContentDescription("搜索助手事项").assertTextContains("复盘")
        compose.onNodeWithText("全部伙伴").assertDoesNotExist()
        compose.onNode(hasText("乙") and hasClickAction()).assertIsDisplayed()

        // A selection queued behind a refresh must not steal a newer tap.
        compose.runOnIdle {
            vm.openOverviewWorks(roles.first(), "first")
            vm.openOverviewWorks(roles.last(), "second")
        }
        compose.waitUntil(5_000) {
            compose.waitForIdle()
            repo.state.value.workBrowser.run { loaded && query == "second" }
        }
        assertEquals("b", repo.state.value.selected)
        assertEquals(Triple("b", "second", 50), calls.last())
        compose.runOnIdle {
            vm.navigate(Destination.OverviewSearch)
            vm.openOverviewWorks(roles.first(), "stale")
            vm.navigate(Destination.Ecosystem)
        }
        compose.waitUntil(5_000) {
            compose.waitForIdle()
            !repo.state.value.busy && repo.state.value.selected == null
        }
        assertEquals(Destination.Ecosystem, vm.state.value.destination)
        assertFalse(calls.any { it.second == "stale" })
    }

    @Test fun interruptingADomainReadClearsProgressAndAllowsAReadAfterReconnect() {
        val readable = mutableStateOf(true)
        val response = CompletableDeferred<String>()
        compose.setContent {
            BotTheme {
                val result = readDomainData(null, "test-record", 0, readable.value) { response.await() }
                Text(if (result.loading) "正在读取" else result.value ?: "等待连接")
            }
        }
        compose.onNodeWithText("正在读取").assertIsDisplayed()
        compose.runOnIdle { readable.value = false }
        compose.onNodeWithText("等待连接").assertIsDisplayed()
        compose.onNodeWithText("正在读取").assertDoesNotExist()

        compose.runOnIdle { readable.value = true }
        compose.onNodeWithText("正在读取").assertIsDisplayed()
        compose.runOnIdle { response.complete("已读取") }
        compose.onNodeWithText("已读取").assertIsDisplayed()
    }

    @Test fun overviewSearchIsSeparateAndWorksWithoutConnectingTheAssistant() {
        val vm = BotViewModel(compose.activity.application)
        compose.setContent { BotTheme { BotScreen(vm.state.collectAsState().value, vm) } }
        compose.onNodeWithContentDescription("搜索记录或事项").performClick()
        compose.onNodeWithContentDescription("搜索记录或事项").assertIsFocused().performTextInput("工资")
        compose.onNodeWithText("生活记录").assertIsDisplayed()
        compose.captureUiPage("overview-search")
        compose.runOnIdle { vm.navigate(Destination.Profile) }
        compose.runOnIdle { assertEquals(Destination.Profile, vm.state.value.destination) }
        compose.runOnIdle { vm.navigate(Destination.OverviewSearch) }
        compose.onNodeWithContentDescription("搜索记录或事项").assertTextContains("工资").assertIsNotFocused()
        compose.onNodeWithContentDescription("清除搜索").performClick()
        compose.onNodeWithText("生活记录").assertDoesNotExist()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("今日概览").assertIsDisplayed()
    }

    @Test
    @Config(application = ShadowApp::class, instrumentedPackages = ["androidx.security.crypto", "com.shadow.life"],
        shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class, JournalTestKeys::class])
    fun openingFullLifeResultsClearsFocusWithoutLosingTheSearchTerm() = withLifeTestServer(
        respond = { path ->
            if (path.startsWith("/api/search?")) 200 to
                """{"items":[{"id":"library_book","domain":"library","kind":"library_item","title":"书店记录"}],"next_cursor":"next"}"""
            else 404 to "{}"
        },
    ) { base ->
        val app = compose.activity.application as ShadowApp
        val owner = testLifeSession(app, "overview-search").copy(apiBase = base)
        app.sessions.save(owner)
        val vm = BotViewModel(app)
        val launched = mutableListOf<Intent>()
        compose.setContent {
            CompositionLocalProvider(LocalLifeLaunch provides { intent, _ -> launched += intent }) {
                BotTheme { OverviewSearchScreen(ScreenState(), vm) }
            }
        }
        val input = compose.onNodeWithContentDescription("搜索记录或事项")
        input.assertIsFocused().performTextInput("书店")
        compose.waitUntil(8_000) {
            compose.onAllNodesWithText("查看全部生活结果").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("查看全部生活结果").performClick()
        input.assertIsNotFocused().assertTextContains("书店")
        assertEquals("书店", launched.single().getStringExtra("query"))
    }

    @Test fun portfolioCardShowsLastValuationDateAndKeepsCostWhenNoSnapshotExists() {
        val value = mutableStateOf(org.json.JSONObject("""{"total_cost":80,"valuation":{"snap_date":"2026-11-20","total_mv":90}}"""))
        compose.setContent { BotTheme { InvestmentValuation(value.value) } }
        compose.onNodeWithText("组合快照 ${shortDay("2026-11-20")}").assertIsDisplayed()
        compose.onNodeWithText("¥90.00").assertIsDisplayed()
        compose.runOnIdle { value.value = org.json.JSONObject("""{"total_cost":80,"valuation":{"snap_date":"2026-11-20","total_mv":90},
            "holdings":[{"mv":100,"pnl":20,"valuation_basis":"quote","quote_as_of":"2026-11-23T07:00:00Z"}]}""") }
        compose.onNodeWithText("¥100.00").assertIsDisplayed()
        compose.onNodeWithText("+20.00 元").assertIsDisplayed()
        compose.runOnIdle { value.value = org.json.JSONObject("""{"total_cost":80,"valuation":null}""") }
        compose.onNodeWithText("暂无估值").assertIsDisplayed()
        compose.onNodeWithText("当前持仓成本 · 80 元").assertIsDisplayed()
        compose.onNodeWithText("¥90.00").assertDoesNotExist()
    }

    @Test fun websiteAddedOnTheHomeScreenIsPortableAndOpensTheSavedPage() {
        var saved: String? = null
        val store = PersonalLibraryStore({ saved }, { saved = it })
        compose.setContent { BotTheme { PersonalSites(store) { fail(it) } } }
        val add = compose.onNodeWithText("添加站点")
        compose.waitUntil(5000) { compose.waitForIdle(); compose.onAllNodes(hasText("添加站点") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        add.performClick()
        compose.onNodeWithText("站点名称").performTextInput("我的书房")
        compose.onNodeWithText("网址").performTextInput("https://example.com/library")
        compose.onNodeWithText("保存").performClick()
        compose.waitUntil(5000) { compose.waitForIdle(); compose.onAllNodesWithText("example.com").fetchSemanticsNodes().isNotEmpty() }
        val note = PersonalLibraryFile.decode(requireNotNull(saved)).single()
        assertEquals("我的书房", note.title)
        compose.captureUiPage("personal-sites")
        compose.onNodeWithText("我的书房").performClick()
        val intent = shadowOf(compose.activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(note.body, intent.dataString)
        assertNull(intent.extras)
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi")
    fun overviewKeepsLifeAvailableAndWithdrawsInvestmentOnDisconnect() {
        val vm = BotViewModel(compose.activity.application)
        val entry = EcosystemProject("foliant", "Foliant", "投资", "", "投资", "近期成交")
        val initial = ScreenState(baseUrl = "https://example.com/", bot = BotState(connected = true))
        val state = mutableStateOf(initial)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                BotTheme { EcosystemScreen(state.value.copy(destination = vm.state.collectAsState().value.destination), vm) }
            }
        }
        val list = compose.onAllNodes(hasScrollToIndexAction())[0]
        for ((label, target) in listOf("生活首页" to LifeWorkspacePage.Today, "体重趋势" to LifeWorkspacePage.Weight)) {
            list.performScrollToNode(hasText("模块"))
            compose.onNodeWithText("模块").performClick()
            compose.onNodeWithText(label).performScrollTo().performClick()
            val launched = shadowOf(compose.activity).nextStartedActivity
            val expected = LifeWorkspaceActivity.intent(compose.activity, target)
            assertEquals(expected.component, launched.component)
            assertEquals(target.name, launched.extras?.getString(LifeWorkspaceActivity.PAGE))
        }
        val connected = initial.copy(bot = initial.bot.copy(projectDirectory = ProjectDirectory("host", 0, listOf(entry))))
        compose.runOnIdle { state.value = connected }
        compose.onNodeWithText("快速记录").assertDoesNotExist()
        list.performScrollToNode(hasText("近期成交"))
        compose.onNodeWithText("近期成交").assertIsDisplayed().performClick()
        compose.runOnIdle { state.value = connected.copy(bot = connected.bot.copy(syncIssue = "网络中断")) }
        compose.onNodeWithContentDescription("返回项目目录").assertIsDisplayed()
        compose.onNodeWithText("连接恢复后会重新读取项目记录。").assertIsDisplayed()
        compose.runOnIdle { state.value = connected }
        compose.onNodeWithText("近期成交").assertIsDisplayed()
        compose.runOnIdle { state.value = initial.copy(bot = initial.bot.copy(needsLogin = true)) }
        compose.onNodeWithText("当前连接已失效，重新连接后可查看此项目。").assertIsDisplayed()
        compose.onNodeWithText("我的项目").assertDoesNotExist()
        compose.onNodeWithContentDescription("返回项目目录").performClick()
        compose.runOnIdle { state.value = initial.copy(bot = initial.bot.copy(offline = true)) }
        compose.onNodeWithText("查看近期成交").assertDoesNotExist()
        list.performScrollToNode(hasText("快捷操作"))
        compose.onNodeWithText("我的卡片").assertDoesNotExist()
        compose.onNodeWithText("Losna").assertDoesNotExist()
        compose.onNodeWithText("Media").assertDoesNotExist()
        list.performScrollToNode(hasText("模块"))
        compose.onNodeWithText("模块").performClick()
        compose.onNodeWithText("暂时无法读取项目目录。").performScrollTo()
        compose.onNodeWithText("暂时无法读取项目目录。").assertIsDisplayed()
    }

    @Test fun onlyTheChosenRecordIsPassedWithItsSourceAndActionsAreExplicit() {
        var collected = ""
        var discussed = ""
        val item = ProjectRecord("合成午餐", "11 月 27 日")
        compose.setContent { BotTheme { ProjectRecordCard("Life · 近期餐食", item, { collected = it }, { discussed = it }) } }
        val expected = "Life · 近期餐食\n合成午餐\n11 月 27 日"
        compose.onNodeWithContentDescription("记录操作").performClick()
        compose.onNodeWithText("存入资料").performClick()
        compose.runOnIdle { assertEquals(expected, collected); assertEquals("", discussed) }
        compose.onNodeWithContentDescription("记录操作").performClick()
        compose.onNodeWithText("带到助手草稿").performClick()
        compose.runOnIdle { assertEquals(expected, discussed) }
    }

    @Test fun nativeRowsOpenOriginalDetailsAndShareOnlyOnTheExplicitAction() {
        val ref = ResourceRef("novel.book", "book_18")
        val page = ResourcePage(ref, "合成藏书", "阅读中", listOf(ResourceField("阅读进度", "三十章")))
        val opened = mutableStateOf(false)
        var selected: ResourceRef? = null
        var collected = ""
        compose.setContent {
            BotTheme {
                if (opened.value) ResourcePageContent(page, true, { selected = page.ref }, {}, { collected = it }, onBack = { opened.value = false })
                else NativeRecordRow(ref, ProjectRecord(page.title, page.subtitle, ref)) { opened.value = true }
            }
        }
        compose.onNodeWithText("合成藏书").performClick()
        compose.onNodeWithText("三十章").assertIsDisplayed()
        compose.captureUiPage("project-record-detail")
        assertNull(selected)
        compose.onNodeWithContentDescription("更多操作").performClick()
        compose.onNodeWithText("收藏摘要").performClick()
        assertEquals("合成藏书\n来源  Novel · 书架藏书摘要\n记录编号  book_18\n阅读中\n阅读进度  三十章", collected)
        assertNull(selected)
        compose.onNodeWithText("问助手").performClick()
        assertEquals(ref, selected)
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithContentDescription("更多操作").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi")
    fun trendProvidesRealPointsAsAccessibleRowsAndSupportsAnEmptyResult() {
        val points = listOf(ResourcePoint(java.time.LocalDate.of(2026, 11, 1), 63.8),
            ResourcePoint(java.time.LocalDate.of(2026, 11, 7), 63.1), ResourcePoint(java.time.LocalDate.of(2026, 11, 12), 63.4),
            ResourcePoint(java.time.LocalDate.of(2026, 11, 17), 62.5))
        val page = mutableStateOf(ResourcePage(ResourceRef.weightTrend, "近 30 天体重", "", emptyList(), points))
        compose.setContent { BotTheme { androidx.compose.material3.Surface { ResourcePageContent(page.value, false, {}, {}, {}, onBack = {}) } } }
        compose.onNodeWithContentDescription("体重趋势，4 天有测量，最低 62.5 kg，最高 63.8 kg").assertExists()
        compose.captureUiPage("weight-trend-320")
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("每日测量"))
        compose.onNode(hasText(shortDay("2026-11-17")!!) and hasText("62.5 kg")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("问助手").assertDoesNotExist()
        compose.runOnIdle { page.value = page.value.copy(points = emptyList()) }
        list.performScrollToIndex(0)
        compose.onNodeWithText("近 30 天暂无体重测量。").assertIsDisplayed()
    }

    @Test fun pickerShowsAvailableProjectsAndOmitsLocalLaunchersAndLinks() {
        val vm = BotViewModel(compose.activity.application)
        val project = EcosystemProject("life", "Life", "生活记录", "", "", "近期餐食", weightTrend = true)
        val directory = ProjectDirectory("host", 0, listOf(project), nativeResources = true)
        compose.setContent { BotTheme { EcosystemScreen(ScreenState(destination = Destination.ResourcePicker,
            bot = BotState(connected = true, capabilities = setOf("nativeResources"), projectDirectory = directory)), vm) } }
        compose.onNodeWithText("选择来源项目").assertIsDisplayed()
        compose.captureUiPage("project-picker")
        compose.onNodeWithText("本机应用").assertDoesNotExist()
        compose.onNodeWithText("进入生活").assertDoesNotExist()
        compose.onNodeWithText("查看近期餐食").performClick()
        assertEquals(Destination.Project("life", true), vm.state.value.destination)
    }

    @Test fun pickerPagesRetryTheSameCursorAndOpenOlderRowsWithoutMixingConnections() {
        val project = EcosystemProject("novel", "Novel", "藏书", "", "", "我的书架")
        val directory = mutableStateOf(ProjectDirectory("host", 1, listOf(project), "first", true, true))
        val first = ProjectRecord("新书", "在读", ResourceRef("novel.book", "book1"))
        val older = ProjectRecord("以前读过的书", "已读", ResourceRef("novel.book", "book2"))
        val calls = mutableListOf<String?>()
        var failOnce = true
        val route = Destination.Project(project.id, picking = true)
        val destination = mutableStateOf<Destination>(route)
        val newer = listOf(first) + List(15) { ProjectRecord("书架记录 $it", "", ResourceRef("novel.book", "middle_$it")) }
        var memory: ProjectBrowseMemory? = null
        compose.setContent { BotTheme {
            val current = directory.value
            val state = ScreenState(destination = destination.value, bot = BotState(connected = true, projectDirectory = current))
            val browser = rememberProjectBrowseMemory(state)
            androidx.compose.runtime.SideEffect { memory = browser }
            if (destination.value is Destination.Resource) {
                androidx.compose.material3.TextButton(onClick = { destination.value = route }) { androidx.compose.material3.Text("返回书架") }
            } else ProjectRecords(current, project, true, true, true, read = { cursor ->
                calls += cursor
                if (cursor == "second" && failOnce) { failOnce = false; throw ApiFailure(503, "暂不可读") }
                ResourceListPage(project.id, "我的书架",
                    if (current.connectionId != "first") emptyList() else if (cursor == null) newer else listOf(first, older),
                    if (cursor == null && current.connectionId == "first") "second" else null)
            }, onBack = {}, onRefreshConnection = {}, onOpen = { destination.value = Destination.Resource(it, route) }, onCollect = {}, onDiscuss = {}, memory = browser)
        } }
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("加载更多"))
        compose.onNodeWithText("加载更多").performClick()
        list.performScrollToNode(hasText("重试此页"))
        compose.onNodeWithText("重试此页").performClick()
        list.performScrollToNode(hasText("以前读过的书"))
        val original = compose.runOnIdle { requireNotNull(memory).list.firstVisibleItemIndex }
        assertTrue(original > 0)
        compose.onNodeWithText("以前读过的书").performClick()
        assertEquals(older.ref, (destination.value as Destination.Resource).ref)
        compose.onNodeWithText("返回书架").performClick()
        compose.onNodeWithText("以前读过的书").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(original, requireNotNull(memory).list.firstVisibleItemIndex)
            assertEquals(listOf(null, "second", "second"), calls)
        }
        list.performScrollToNode(hasText("新书"))
        compose.onAllNodesWithText("新书").assertCountEquals(1)
        compose.captureUiPage("project-records")
        compose.runOnIdle { directory.value = directory.value.copy(connectionId = "second account") }
        list.performScrollToNode(hasText("项目中暂时没有可显示的记录。"))
        compose.onNodeWithText("以前读过的书").assertDoesNotExist()
        assertNull(calls.last())
    }

    @Test fun overviewOffersOnlyCurrentSourcesEvenWhenTheServerListsOlderProjects() {
        val vm = BotViewModel(compose.activity.application)
        val garden = EcosystemProject("garden", "Garden", "私人创作", "", "", null)
        val directory = ProjectDirectory("host", 1, listOf(garden), projectActivity = true)
        compose.setContent { BotTheme { EcosystemScreen(ScreenState(bot = BotState(connected = true, projectDirectory = directory)), vm) } }
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("快捷操作"))
        compose.onNodeWithText("我的卡片").assertDoesNotExist()
        compose.onNodeWithText("Losna").assertDoesNotExist()
        compose.onNodeWithText("Garden · 私人创作").assertDoesNotExist()
        compose.onNodeWithText("进行中的事项").assertDoesNotExist()
    }

    @Test fun lifeDirectoryKeepsBothTheWorkspaceAndActivityOnlyGatewayAccessible() {
        val vm = BotViewModel(compose.activity.application)
        val life = EcosystemProject("life", "Life", "生活记录", "", "", null)
        val directory = ProjectDirectory("host", 1, listOf(life), projectActivity = true)
        compose.setContent { BotTheme {
            EcosystemScreen(ScreenState(bot = BotState(connected = true, projectDirectory = directory)), vm)
        } }
        val list = compose.onAllNodes(hasScrollToIndexAction())[0]
        list.performScrollToNode(hasText("模块"))
        compose.onNodeWithText("模块").performClick()
        compose.onNodeWithText("生活首页").performScrollTo().performClick()
        assertEquals(LifeWorkspaceActivity.intent(compose.activity, LifeWorkspacePage.Today).component, shadowOf(compose.activity).nextStartedActivity.component)
        compose.onNodeWithText("模块").performClick()
        compose.onNodeWithText("项目记录与对话").performScrollTo()
        compose.onNodeWithText("项目记录与对话").performClick()
        assertEquals(Destination.Project("life"), vm.state.value.destination)
    }

    @Test fun nativeActivityOpensEachPartnersContentAndFreshEmptyResultsWithdrawIt() {
        val project = EcosystemProject("garden", "Garden", "私人创作", "", "", null)
        val directory = ProjectDirectory("host", 1, listOf(project), projectActivity = true)
        val message = ProjectMessage("source", "user", "writer", "写作伙伴", "提纲和原文", 0)
        val work = ProjectWork("work", "reader", "阅读伙伴", "交叉核对", "completed", "已核对原始材料")
        var current = ProjectActivity("garden", "host", 1, listOf(message), listOf(work))
        compose.setContent { BotTheme { ProjectActivityView(directory, project, true, { current }, {}, {}) } }
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("与写作伙伴的对话"))
        compose.onNodeWithText("展开消息内容").performClick()
        compose.onNodeWithText("消息内容").assertIsDisplayed()
        compose.onNodeWithText("提纲和原文").assertExists()
        list.performScrollToNode(hasText("交叉核对"))
        compose.onNodeWithText("交叉核对").performClick()
        list.performScrollToNode(hasText("已核对原始材料"))
        compose.onNodeWithText("已核对原始材料").assertIsDisplayed()
        compose.captureUiPage("project-activity")
        compose.runOnIdle { current = current.copy(messages = emptyList(), works = emptyList()) }
        list.performScrollToIndex(0)
        compose.onNodeWithContentDescription("重新读取").performClick()
        compose.onNodeWithText("这个项目还没有对话或事项。").assertIsDisplayed()
        compose.onNodeWithText("已核对原始材料").assertDoesNotExist()
    }
    @Test fun profileOpensTheAuthorizedInvestmentProjectWithItsOwnReturnRoute() {
        val vm = BotViewModel(compose.activity.application)
        val project = EcosystemProject("foliant", "Foliant", "投资", "", "投资", "近期成交")
        val bot = BotState(connected = true, projectDirectory = ProjectDirectory("host", 0, listOf(project)))
        compose.setContent { BotTheme { AccountSources(ScreenState(destination = Destination.Profile, bot = bot), vm) } }
        compose.onNodeWithText("通过助手连接").performClick()
        assertEquals(Destination.Project("foliant", origin = Destination.Profile), vm.state.value.destination)
    }

    @Test @Config(qualifiers = "w320dp-h420dp-mdpi")
    fun recentTradeSurvivesScrollingAndNavigationAndRefreshesForANewGrant() {
        val entry = EcosystemProject("foliant","Foliant","投资","","投资","近期成交")
        val dir = ProjectDirectory("host", 0, listOf(entry), resourceLists=true)
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val api = java.lang.reflect.Proxy.newProxyInstance(ProductApi::class.java.classLoader,arrayOf(ProductApi::class.java)) { _, method, _ ->
            check(method.name == "resourceList")
            calls.incrementAndGet()
            ResourceListPage("foliant","近期成交",listOf(ProjectRecord("同一笔测试成交","买入")),null)
        } as ProductApi
        val store = java.lang.reflect.Proxy.newProxyInstance(StateStore::class.java.classLoader,arrayOf(StateStore::class.java)) { _, method, _ ->
            check(method.name == "read")
            SavedState()
        } as StateStore
        val repo = BotRepository(api,store)
        val connected = BotState(connected=true,projectDirectory=dir)
        @Suppress("UNCHECKED_CAST")
        val bot = BotRepository::class.java.getDeclaredField("mutable").apply { isAccessible = true }.get(repo) as kotlinx.coroutines.flow.MutableStateFlow<BotState>
        bot.value = connected
        val vm = BotViewModel(compose.activity.application)
        BotViewModel::class.java.getDeclaredField("repository").apply { isAccessible=true }.set(vm,repo)
        val state = mutableStateOf(ScreenState(bot=connected))
        val visible = mutableStateOf(true)
        compose.setContent { BotTheme { if (visible.value) EcosystemScreen(state.value,vm) } }
        fun showCard() {
            compose.onAllNodes(hasScrollToIndexAction())[0].performScrollToNode(hasText("近期成交"))
            compose.onNodeWithText("同一笔测试成交").assertExists()
        }
        showCard()
        assertEquals(1,calls.get())
        compose.runOnIdle { state.value=state.value.copy(notice="无关界面更新") }
        compose.mainClock.advanceTimeBy(60_000)
        compose.waitForIdle()
        assertEquals(1,calls.get())
        val list = compose.onAllNodes(hasScrollToIndexAction())[0]
        list.performScrollToIndex(0)
        compose.waitForIdle()
        showCard()
        assertEquals(1,calls.get())
        compose.runOnIdle { visible.value = false }
        compose.waitForIdle()
        compose.runOnIdle { visible.value = true }
        showCard()
        assertEquals(1,calls.get())
        list.performScrollToIndex(0)
        list.performTouchInput { swipeDown(startY = height * .08f, endY = height * .95f) }
        showCard()
        assertEquals(2,calls.get())
        compose.runOnIdle {
            val changed = connected.copy(projectDirectory = dir.copy(epoch = 1))
            bot.value = changed
            state.value = state.value.copy(bot = changed)
        }
        showCard()
        assertEquals(3,calls.get())
    }
}
