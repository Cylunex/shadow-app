package com.shadow.app.life

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.ShadowApp
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ShadowApp::class, instrumentedPackages = ["androidx.security.crypto", "com.shadow.life"],
    shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class, JournalTestKeys::class])
class LifeWorkspaceNavigationTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun homeOpensDirectoryAndTimelineWithoutNewActivities() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        testLifeSession(app, "inline-navigation")
        ActivityScenario.launch<LifeWorkspaceActivity>(LifeWorkspaceActivity.intent(app, LifeWorkspacePage.Today)).use { scenario ->
            compose.waitUntil(8_000) { compose.onAllNodesWithText("常用服务").fetchSemanticsNodes().isNotEmpty() }
            lateinit var originalCards: MutableMap<HomeSection, HomeCard>
            scenario.onActivity {
                val journal = ViewModelProvider(it)[LifeJournalViewModel::class.java]
                originalCards = journal.homeCards(journal.state.value.date)
            }
            compose.onNodeWithText("全部功能").performClick()
            compose.waitUntil(8_000) { compose.onAllNodesWithText("全部功能").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("搜索功能或记录").assertExists()
            scenario.onActivity { assertNull(shadowOf(it).nextStartedActivity) }
            scenario.recreate()
            compose.waitUntil(8_000) { compose.onAllNodesWithContentDescription("搜索功能或记录").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("返回生活").performClick()
            compose.waitUntil(8_000) { compose.onAllNodesWithText("常用服务").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("生活账号").performClick()
            compose.onNodeWithText("全天记录").performClick()
            compose.onNodeWithText("生活时间线").assertIsDisplayed()
            scenario.onActivity {
                assertNull(shadowOf(it).nextStartedActivity)
                it.onBackPressedDispatcher.onBackPressed()
                val journal = ViewModelProvider(it)[LifeJournalViewModel::class.java]
                assertSame(originalCards, journal.homeCards(journal.state.value.date))
            }
            compose.onNodeWithText("常用服务").assertIsDisplayed()
        }
    }
}
