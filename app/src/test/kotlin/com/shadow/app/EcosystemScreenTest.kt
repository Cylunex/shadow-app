package com.shadow.app

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.shadow.bot.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EcosystemScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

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
        compose.onNodeWithText("我的书房").performClick()
        val intent = shadowOf(compose.activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(note.body, intent.dataString)
        assertNull(intent.extras)
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi")
    fun localAppsRemainVisibleWhenProjectServiceIsMissingOrWithdrawn() {
        val vm = BotViewModel(compose.activity.application)
        val entry = EcosystemProject("novel", "Novel", "书架", "", "阅读", "我的书架")
        val initial = ScreenState(baseUrl = "https://example.com/", bot = BotState(connected = true))
        val state = mutableStateOf(initial)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                BotTheme { EcosystemScreen(state.value, vm) }
            }
        }
        val list = compose.onAllNodes(hasScrollToIndexAction())[0]
        compose.onNodeWithText("Life").assertIsDisplayed()
        list.performScrollToNode(hasText("当前服务未提供项目目录。"))
        compose.onNodeWithText("当前服务未提供项目目录。").assertIsDisplayed()
        val connected = initial.copy(bot = initial.bot.copy(projectDirectory = ProjectDirectory("host", 0, listOf(entry))))
        compose.runOnIdle { state.value = connected }
        list.performScrollToIndex(0)
        compose.onNodeWithText("近期记录").assertIsDisplayed()
        compose.onNodeWithText("我的书架").assertIsDisplayed().performClick()
        compose.runOnIdle { state.value = connected.copy(bot = connected.bot.copy(syncIssue = "网络中断")) }
        compose.onNodeWithText("返回项目目录").assertIsDisplayed()
        compose.onNodeWithText("连接恢复后会重新读取项目记录。").assertIsDisplayed()
        compose.runOnIdle { state.value = connected }
        compose.onNodeWithText("我的书架").assertIsDisplayed()
        compose.runOnIdle { state.value = initial.copy(bot = initial.bot.copy(needsLogin = true)) }
        compose.onNodeWithText("返回项目目录").assertDoesNotExist()
        compose.runOnIdle { state.value = initial.copy(bot = initial.bot.copy(offline = true)) }
        compose.onNodeWithText("查看我的书架").assertDoesNotExist()
        list.performScrollToIndex(0)
        compose.onNodeWithText("Media").assertIsDisplayed()
        list.performScrollToNode(hasText("暂时无法读取项目目录。"))
        compose.onNodeWithText("暂时无法读取项目目录。").assertIsDisplayed()
    }

    @Test fun commuteResolvesOnlyToTheInstalledMediaApplication() {
        val context = compose.activity
        val packages = shadowOf(context.packageManager)
        fun register(packageId: String) {
            val component = ComponentName(packageId, "$packageId.MainActivity")
            packages.addActivityIfNotPresent(component).exported = true
            packages.addIntentFilterForActivity(component, IntentFilter(Intent.ACTION_VIEW).apply {
                addCategory(Intent.CATEGORY_DEFAULT); addCategory(Intent.CATEGORY_BROWSABLE)
                addDataScheme("shadowmedia"); addDataAuthority("commute", null)
            })
        }
        register("com.example.other")
        assertNull(LocalShadowApp.Media.launchIntent(context, commute = true))
        register("com.shadow.media")
        val intent = requireNotNull(LocalShadowApp.Media.launchIntent(context, commute = true))
        assertEquals("com.shadow.media", intent.`package`)
        assertEquals("shadowmedia://commute?minutes=20", intent.dataString)
        assertNull(intent.extras)
    }

    @Test fun onlyTheChosenRecordIsPassedWithItsSourceAndActionsAreExplicit() {
        var collected = ""
        var discussed = ""
        val item = ProjectRecord("合成午餐", "11 月 27 日")
        compose.setContent { BotTheme { ProjectRecordCard("Life · 近期餐食", item, { collected = it }, { discussed = it }) } }
        val expected = "Life · 近期餐食\n合成午餐\n11 月 27 日"
        compose.onNodeWithText("存入资料").performClick()
        compose.runOnIdle { assertEquals(expected, collected); assertEquals("", discussed) }
        compose.onNodeWithText("带到助手草稿").performClick()
        compose.runOnIdle { assertEquals(expected, discussed) }
    }
}
