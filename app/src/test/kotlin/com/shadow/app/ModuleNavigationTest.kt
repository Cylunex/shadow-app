package com.shadow.app

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import com.shadow.app.life.HomeHealthPreferences
import com.shadow.app.life.HomeHealthRange
import com.shadow.app.life.JournalTestKeys
import com.shadow.app.life.testLifeSession
import com.shadow.app.life.withLifeTestServer
import com.shadow.life.Appearance
import com.shadow.life.ShadowApp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ModuleNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun tab(name: String) = compose.onNode(hasText(name) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi")
    fun moduleSearchResultReturnsToTheQueryThenToTheOriginalTab() {
        val vm = BotViewModel(compose.activity.application)
        compose.runOnIdle { vm.navigate(Destination.Module(ShadowModule.Health)) }
        compose.setContent { BotTheme { BotScreen(vm.state.collectAsState().value, vm) } }
        tab("趋势").performClick()
        compose.onNodeWithContentDescription("搜索功能和记录").performClick()
        val functions = tab("功能")
        functions.performClick().assertIsSelected()
        val input = compose.onNodeWithContentDescription("搜索功能或模块")
        input.performTextInput("投资")
        compose.onNodeWithText("持仓 · 研究").assertIsDisplayed()
        compose.onNodeWithText("生活记录").assertDoesNotExist()
        compose.captureUiPage("narrow-function-search")
        repeat(2) { pass ->
            compose.onNodeWithText("持仓 · 研究").performClick()
            tab("组合").assertIsSelected()
            if (pass == 0) compose.onNodeWithContentDescription("返回搜索结果").performClick()
            else compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            input.assertTextContains("投资").assertIsNotFocused()
            functions.assertIsSelected()
        }
        compose.onNodeWithContentDescription("返回").performClick()
        tab("趋势").assertIsSelected()
        compose.onNodeWithContentDescription("返回概览").performClick()
        compose.onNodeWithText("今日概览").assertIsDisplayed()
    }

    @Test fun lifeFiltersAreVisibleAndDoNotApplyToOtherScopes() {
        val vm = BotViewModel(compose.activity.application)
        compose.runOnIdle { vm.navigate(Destination.OverviewSearch) }
        compose.setContent { BotTheme { BotScreen(vm.state.collectAsState().value, vm) } }
        fun scope(label: String) = tab(label)
        compose.onNodeWithText("全部日期").performClick()
        compose.onNodeWithText("近七天").performClick()
        scope("生活").assertIsSelected()
        compose.onNodeWithContentDescription("搜索生活记录").performTextInput("退款")
        compose.onNodeWithText("功能与模块").assertDoesNotExist()
        scope("功能").performClick()
        compose.onNodeWithText("近七天").assertDoesNotExist()
        compose.onNodeWithText("记录退款").assertIsDisplayed()
        scope("生活").performClick()
        compose.onNodeWithText("近七天").assertIsDisplayed()
        compose.onNodeWithContentDescription("搜索生活记录").assertTextContains("退款")
        scope("全部").performClick()
        compose.onNodeWithText("记录退款").assertIsDisplayed()
        compose.onNodeWithText("全部日期").assertIsDisplayed()
        scope("事项").assertIsDisplayed().performClick()
        compose.onNodeWithText("连接助手后可搜索事项。").assertIsDisplayed()
        compose.onNodeWithContentDescription("搜索助手事项").assertTextContains("退款")
    }

    @Test fun darkIsTheDefaultAndExistingAppearanceChoicesTakePrecedence() {
        val context = compose.activity
        val prefs = appearancePreferences(context)
        prefs.edit().remove("theme").apply()
        assertEquals(Appearance.Dark, appearance(context))
        for (mode in Appearance.entries) {
            prefs.edit().putString("theme", mode.name).apply()
            assertEquals(mode, appearance(context))
        }
    }

    @Test fun everyModuleOffersItsOwnTabsAndReturnsToTheOverview() {
        val vm = BotViewModel(compose.activity.application)
        appearancePreferences(compose.activity).edit().putString("theme", Appearance.Dark.name).apply()
        compose.setContent { BotTheme { BotScreen(vm.state.collectAsState().value, vm) } }
        for ((module, layout) in moduleLayouts) {
            compose.runOnIdle { vm.navigate(Destination.Module(module)) }
            tab(layout.tabs.first().title).assertIsSelected()
            if (module in setOf(ShadowModule.Money, ShadowModule.Health, ShadowModule.Food, ShadowModule.Travel,
                    ShadowModule.Daily, ShadowModule.Capture)) {
                compose.onAllNodesWithText("连接生活账号").assertCountEquals(1)
                compose.onNodeWithText("连接生活账号").assertHasClickAction()
                compose.onNodeWithText("连接生活账号后查看").assertDoesNotExist()
            }
            compose.captureUiPage("module-dark-" + module.name.lowercase())
            layout.tabs.drop(1).forEach { target ->
                tab(target.title).performClick().assertIsSelected()
                val key = target.keys.first()
                val action = if (key in defaultPins) "从首页移除" else "固定到首页"
                compose.onNodeWithContentDescription(action + vm.features.getValue(key).title)
                    .assertExists()
            }
            compose.onNodeWithContentDescription("返回概览").performClick()
            compose.onNodeWithText("今日概览").assertIsDisplayed()
        }
    }

    @Test fun moduleDirectoryFiltersAllTabsAndPinsWithoutLeavingCurrentTab() {
        val vm = BotViewModel(compose.activity.application)
        compose.runOnIdle { vm.navigate(Destination.Module(ShadowModule.Investment)) }
        compose.setContent { BotTheme { BotScreen(vm.state.collectAsState().value, vm) } }
        tab("基金").performClick()
        compose.onNodeWithText("全部功能").performClick()
        val search = compose.onNodeWithContentDescription("搜索投资功能")
        search.performTextInput("投资研究选股")
        compose.onNodeWithText("投资 · 研究").assertIsDisplayed()
        compose.onNodeWithContentDescription("固定到首页选股复盘").performClick()
        compose.onNodeWithContentDescription("从首页移除选股复盘").assertIsDisplayed()
        compose.onNodeWithContentDescription("关闭功能目录").performClick()
        tab("基金").assertIsSelected()
        compose.onNodeWithContentDescription("返回概览").performClick()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("选股复盘"))
        compose.onNodeWithText("选股复盘").assertHasClickAction()
        compose.onNodeWithText("模块").performClick()
        compose.onNodeWithText("全部功能").performClick()
        compose.onNodeWithContentDescription("搜索功能").performTextInput("采集设备同步")
        compose.onNodeWithText("采集 · 来源").assertIsDisplayed()
        compose.onNodeWithContentDescription("清除搜索").performClick()
        compose.onNodeWithContentDescription("搜索功能").performTextInput("本机笔记")
        compose.onAllNodesWithText("本机笔记").onLast().performClick()
        compose.runOnIdle { assertEquals(Destination.Library, vm.state.value.destination) }
    }

    @Test fun homeEditorReordersPinsAndAddsFunctionsWithoutLeavingTheSheet() {
        val vm = BotViewModel(compose.activity.application)
        val prefs = compose.activity.getSharedPreferences("shadow_overview_layout", 0)
        prefs.edit().putString("pins", "meal,training,invest/plans").apply()
        compose.setContent { BotTheme { BotScreen(vm.state.collectAsState().value, vm) } }
        compose.onNodeWithText("编辑首页").performClick()
        compose.onNode(hasText("快捷操作") and hasClickAction()).performClick()
        compose.onNodeWithContentDescription("上移训练计划").performClick()
        compose.onNodeWithContentDescription("移除记一餐").performClick()
        compose.onNodeWithText("添加快捷操作").performClick()
        compose.onNodeWithContentDescription("搜索快捷操作").performTextInput("投资 研究 选股")
        compose.onNodeWithText("投资 · 研究").assertIsDisplayed()
        compose.onNodeWithContentDescription("添加选股复盘").performClick()
        compose.onNodeWithContentDescription("移除选股复盘").assertExists()
        compose.onNodeWithContentDescription("返回排序").performClick()
        compose.onNodeWithContentDescription("下移选股复盘").assertIsNotEnabled()
        compose.onNodeWithText("完成").performClick()
        compose.onNodeWithText("选股复盘").assertIsDisplayed()
        compose.onNodeWithText("记一餐").assertDoesNotExist()
        assertEquals("training,invest/plans,invest/research", prefs.getString("pins", null))
    }

    @Test fun newFeatureShortcutsCanBeFoundAndPinnedAcrossModules() {
        val vm = BotViewModel(compose.activity.application)
        compose.setContent { BotTheme { BotScreen(vm.state.collectAsState().value, vm) } }
        compose.onNodeWithContentDescription("搜索记录或事项").performClick()
        compose.onNodeWithText("记录月历").assertIsDisplayed()
        compose.onNodeWithText("常用查找").assertIsDisplayed()
        compose.captureUiPage("shadow-search-shortcuts")
        for (title in listOf("模拟组合", "七天安排", "今日安排")) {
            compose.onNodeWithContentDescription("搜索记录或事项").performTextReplacement(title)
            compose.onNodeWithContentDescription("固定到首页$title").performClick()
            compose.onNodeWithContentDescription("从首页移除$title").assertExists()
        }
        compose.onNodeWithContentDescription("返回").performClick()
        for (title in listOf("模拟组合", "七天安排", "今日安排")) {
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(title))
            compose.onNodeWithText(title).assertIsDisplayed().assertHasClickAction()
        }
    }

    @Test fun switchingModulesAndSearchingKeepsEachTabAndUpdatesTheHomeShortcuts() {
        val vm = BotViewModel(compose.activity.application)
        compose.setContent { BotTheme { BotScreen(vm.state.collectAsState().value, vm) } }
        compose.onNodeWithText("今日概览").assertIsDisplayed()
        compose.onNodeWithText("记录退款").assertDoesNotExist()
        fun select(module: ShadowModule) {
            compose.onNodeWithText("模块").performClick()
            compose.onNodeWithText("切换模块").assertIsDisplayed()
            compose.onNodeWithText(module.subtitle).performScrollTo().performClick()
            compose.runOnIdle { assertEquals(Destination.Module(module), vm.state.value.destination) }
        }
        select(ShadowModule.Health)
        tab("今日").assertIsSelected()
        tab("趋势").performClick().assertIsSelected()
        compose.captureUiPage("module-health-trends")
        select(ShadowModule.Money)
        tab("概况").assertIsSelected()
        compose.captureUiPage("module-ledger")
        select(ShadowModule.Health)
        tab("趋势").assertIsSelected()
        compose.onNodeWithContentDescription("搜索功能和记录").performClick()
        compose.onNodeWithContentDescription("搜索记录或事项").assertIsFocused().performTextInput("退款")
        compose.onNodeWithText("功能与模块").assertIsDisplayed()
        compose.onNodeWithContentDescription("固定到首页记录退款").performClick()
        compose.onNodeWithContentDescription("从首页移除记录退款").assertIsDisplayed()
        compose.captureUiPage("module-search-refund")
        compose.onNodeWithContentDescription("返回").performClick()
        compose.runOnIdle { assertEquals(Destination.Module(ShadowModule.Health), vm.state.value.destination) }
        tab("趋势").assertIsSelected()
        compose.onNodeWithContentDescription("返回概览").performClick()
        compose.runOnIdle { assertEquals(Destination.Ecosystem, vm.state.value.destination) }
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("记录退款"))
        compose.onNodeWithText("快捷操作").assertIsDisplayed()
        compose.onNodeWithText("记录退款").assertIsDisplayed().assertHasClickAction()
        compose.captureUiPage("module-pinned-refund")
    }

    @Test
    @Config(application = ShadowApp::class, instrumentedPackages = ["androidx.security.crypto", "com.shadow.life"],
        shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class, JournalTestKeys::class])
    fun healthModuleAndHomeRespectTheSameSavedReadingsAndPersonalTargets() = withLifeTestServer(
        respond = { path ->
            val day = LocalDate.now()
            when {
                path.startsWith("/api/health/daily/$day") -> 200 to """{"occurred_on":"$day","result":{
                    "facts":[{"kind":"measurement","id":"weight_module","key":"weight","value":"65.3","unit":"kg"}],
                    "workouts":[],"activity":{"steps":8572,"active_minutes":45,"calories_kcal":340},
                    "sleep":{"id":"sleep_module","total_minutes":375,"total_day_minutes":375,"naps":[]}}}"""
                path.startsWith("/api/health?q=workout_plan") -> 200 to """{"items":[]}"""
                path.startsWith("/api/health/week?to=$day") -> {
                    val minutes = listOf(355, 460, 496, 556, 398, 484, 375)
                    val steps = listOf(7112, 9125, 5321, 10750, 8560, 6432, 8572)
                    val days = minutes.indices.joinToString(",") { index ->
                        """{"occurred_on":"${day.minusDays(6L - index)}","result":{
                            "sleep":{"total_day_minutes":${minutes[index]}},"activity":{"steps":${steps[index]}}}}"""
                    }
                    200 to """{"to":"$day","days":[$days]}"""
                }
                path.startsWith("/api/life/day?") -> 200 to """{"date":"$day","time_zone":"${ZoneId.systemDefault().id}",
                    "authorized_domains":["health"],"as_of":"fixture","total":1,"items":[{"domain":"health",
                    "kind":"measurement","id":"weight_module","title":"体脂秤测量记录","related":[]}]}"""
                path.startsWith("/api/today?") -> 200 to """{"date":"$day","domains":{}}"""
                else -> 404 to "{}"
            }
        },
    ) { base ->
        val app = compose.activity.application as ShadowApp
        val session = testLifeSession(app, "module-health").copy(apiBase = base)
        app.sessions.save(session)
        appearancePreferences(app).edit().putString("theme", Appearance.Light.name).apply()
        app.getSharedPreferences("shadow_overview_layout", 0).edit().putString("visible", "Scale,Steps,Sleep").apply()
        val health = HomeHealthPreferences(app, session)
        health.update("steps", health.read(), true, HomeHealthRange(8000.0, null, "步", "自定目标"))
        health.update("weight", health.read(), true, HomeHealthRange(60.0, 64.0, "kg", "自定范围"))
        health.update("sleep_minutes", health.read(), true, HomeHealthRange(420.0, 540.0, "分钟", "自定范围"))
        app.deviceSync.recordScale(session.accountId, "65.3", "XMTZC05HM", System.currentTimeMillis(),
            subjectId = session.subjectId)
        val vm = BotViewModel(app)
        compose.runOnIdle { vm.navigate(Destination.Module(ShadowModule.Health)) }
        compose.setContent { BotTheme { BotScreen(vm.state.collectAsState().value, vm) } }
        tab("今日").assertIsSelected()
        fun awaitText(value: String) = compose.waitUntil(10_000) {
            compose.onAllNodesWithText(value, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        fun checkColor(text: String, tone: ShadowTone, darkBackground: Boolean = false) {
            val readings = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(text, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(readings) }
            assertEquals(tone.inkFor(darkBackground), readings.single().layoutInput.style.color)
        }
        awaitText("8,572 步")
        compose.onNodeWithText("今日步数").assertIsDisplayed()
        compose.onNodeWithText("100%").assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithText("已达目标").assertIsDisplayed()
        checkColor("8,572 步", ShadowTone.Green, darkBackground = true)
        awaitText("6小时15分")
        checkColor("6小时15分", ShadowTone.Blue)
        compose.captureUiPage("module-health-today")
        fun changeTheme(mode: Appearance) = compose.runOnIdle {
            appearancePreferences(app).edit().putString("theme", mode.name).apply()
        }
        changeTheme(Appearance.Dark)
        checkColor("6小时15分", ShadowTone.Blue, darkBackground = true)
        checkColor("已达目标", ShadowTone.Green, darkBackground = true)
        compose.captureUiPage("module-health-today-dark")
        changeTheme(Appearance.Light)
        tab("趋势").performClick().assertIsSelected()
        awaitText("身体分析")
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToIndex(2)
        awaitText("近七天 · 分钟")
        list.performScrollToNode(hasText("过多"))
        for (status in listOf("不足", "正常", "过多")) compose.onNodeWithText(status).assertIsDisplayed()
        checkColor("355", ShadowTone.Blue)
        checkColor("460", ShadowTone.Green)
        checkColor("556", ShadowTone.Orange)
        compose.captureUiPage("module-health-week")
        changeTheme(Appearance.Dark)
        checkColor("355", ShadowTone.Blue, darkBackground = true)
        checkColor("460", ShadowTone.Green, darkBackground = true)
        checkColor("556", ShadowTone.Orange, darkBackground = true)
        compose.captureUiPage("module-health-week-dark")
        changeTheme(Appearance.Light)
        compose.onNodeWithContentDescription("返回概览").performClick()
        awaitText("8,572 步")
        awaitText("65.3 kg")
        compose.onNodeWithText("偏高").assertIsDisplayed()
        compose.onNodeWithText("已达目标").assertIsDisplayed()
        compose.onNodeWithText("不足").assertIsDisplayed()
        checkColor("8,572 步", ShadowTone.Green)
        checkColor("6小时15分", ShadowTone.Blue)
        awaitText("体脂秤测量记录")
        compose.onNodeWithText("暂时无法读取，点击重试").assertDoesNotExist()
        compose.captureUiPage("module-health-dashboard")
        changeTheme(Appearance.Dark)
        checkColor("偏高", ShadowTone.Orange, darkBackground = true)
        checkColor("8,572 步", ShadowTone.Green, darkBackground = true)
        compose.captureUiPage("module-health-dashboard-dark")
    }
}
