package com.shadow.app.life

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.shadow.app.BotTheme
import com.shadow.app.captureUiPage
import com.shadow.life.ProductSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LifeInboxScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun aQueuedMarkShowsItsActualStateAndTheArticleOpensWithItsOwner() {
        val owner = ProductSession("account", "subject", "https://life.example.com", "{}")
        val receipt = MutableStateFlow<String?>("pending")
        val store = object : LifeNoticeStore {
            override fun active() = owner
            override suspend fun page(owner: ProductSession, cursor: String?, filter: NoticeFilter) =
                if (filter.read == NoticeRead.Unread) LifeNoticePage(emptyList(), null) else LifeNoticePage(listOf(
                LifeNotice("notice_one", "重试资料处理", "原始正文", "11-28 10:00", false, NoticeDestination("library_item","library_original",null))),
                null, InboxPreferences(true, "22:00", "07:00", "Asia/Shanghai"))
            override suspend fun preferences(owner: ProductSession, value: InboxPreferences) = "cmd_preferences"
            override suspend fun update(owner: ProductSession, item: String, action: NoticeAction, until: java.time.Instant?) = "cmd_one"
            override fun observe(owner: ProductSession, commandId: String) = receipt
        }
        val inbox = LifeInboxController(store, CoroutineScope(Dispatchers.Unconfined))
        var opened: Pair<String, String>? = null
        inbox.open(owner.accountId)
        compose.setContent { BotTheme { InboxContent(inbox, {}, {}, {}, { target, account -> opened = target.id to account.accountId }) } }
        compose.onNodeWithText("原始正文").assertIsDisplayed()
        compose.captureUiPage("life-inbox-reminders")
        compose.onNodeWithText("设置").performClick()
        compose.onNodeWithText("保存设置").assertExists()
        compose.captureUiPage("life-inbox-quiet-hours")
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("查看资料").performClick()
        assertEquals("library_original" to owner.accountId, opened)
        compose.onNodeWithContentDescription("更多提醒操作").performClick()
        compose.onNodeWithText("标为已读").performClick()
        compose.onNodeWithText("已保存在本机，等待同步", substring = true).assertIsDisplayed()
        compose.runOnIdle { receipt.value = "committed" }
        compose.onNodeWithText("11-28 10:00 · 已读").assertIsDisplayed()
        compose.onNodeWithText("标为已读").assertDoesNotExist()
        compose.onNodeWithText("未读").performClick()
        compose.onNodeWithText("没有符合筛选条件的提醒。").assertIsDisplayed()
    }

    @Test fun swipesQueueReadAndSnoozeWithoutRemovingTheNoticeBeforeSync() {
        val owner = ProductSession("account", "subject", "https://life.example.com", "{}")
        val actions = mutableListOf<NoticeAction>()
        val read = MutableStateFlow<String?>("pending")
        val snooze = MutableStateFlow<String?>("pending")
        val store = object : LifeNoticeStore {
            override fun active() = owner
            override suspend fun page(owner: ProductSession, cursor: String?, filter: NoticeFilter) = LifeNoticePage(listOf(
                LifeNotice("notice_one", "核对明细", "", "11-28 10:00", false,
                    NoticeDestination("library_item", "library_original", null))),
                null, InboxPreferences(true, "22:00", "07:00", "Asia/Shanghai"))
            override suspend fun preferences(owner: ProductSession, value: InboxPreferences) = "cmd_preferences"
            override suspend fun update(owner: ProductSession, item: String, action: NoticeAction, until: java.time.Instant?): String {
                actions += action
                return action.wire
            }
            override fun observe(owner: ProductSession, commandId: String) =
                if (commandId == NoticeAction.Read.wire) read else snooze
        }
        val inbox = LifeInboxController(store, CoroutineScope(Dispatchers.Unconfined))
        inbox.open(owner.accountId)
        compose.setContent { BotTheme { InboxContent(inbox, {}, inbox::refresh, {}, { _, _ -> }) } }
        val card = compose.onNode(hasClickAction() and hasText("核对明细"))
        card.performTouchInput { swipeRight() }
        compose.onNodeWithText("已保存在本机，等待同步", substring = true).assertIsDisplayed()
        compose.runOnIdle { read.value = "committed" }
        compose.onNodeWithText("11-28 10:00 · 已读").assertIsDisplayed()
        card.performTouchInput { swipeLeft() }
        compose.onNodeWithText("已保存在本机，等待同步", substring = true).assertIsDisplayed()
        compose.runOnIdle { snooze.value = "committed" }
        val local = requireNotNull(inbox.state.items.single().snoozeUntil).atZone(java.time.ZoneId.systemDefault())
        compose.onNodeWithText(local.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm")) + " · 已推迟").assertIsDisplayed()
        assertEquals(listOf(NoticeAction.Read, NoticeAction.Snooze), actions)
    }

    @Test fun localPreviewRemainsEditableWhenPreferencesFail() {
        val owner = ProductSession("account", "subject", "https://life.example.com", "{}")
        val receipt = MutableStateFlow<String?>("pending")
        val store = object : LifeNoticeStore {
            override fun active() = owner
            override suspend fun page(owner: ProductSession, cursor: String?, filter: NoticeFilter): LifeNoticePage = throw java.io.IOException()
            override suspend fun preferences(owner: ProductSession, value: InboxPreferences) = "cmd_preferences"
            override suspend fun update(owner: ProductSession, item: String, action: NoticeAction, until: java.time.Instant?) = "cmd_one"
            override fun observe(owner: ProductSession, commandId: String) = receipt
        }
        val inbox = LifeInboxController(store, CoroutineScope(Dispatchers.Unconfined))
        inbox.open(owner.accountId)
        assertEquals(owner, inbox.state.session)
        compose.setContent { BotTheme { InboxContent(inbox, {}, {}, {}, { _, _ -> }) } }
        compose.onNodeWithText("重新读取").assertExists()
        compose.onNodeWithText("设置").performClick()
        compose.onNodeWithText("本机新通知显示内容").assertExists()
        compose.onNodeWithText("类别").performClick()
        compose.onNodeWithText("示例 · 到期提醒").assertExists()
        compose.onNodeWithText("保存设置").assertDoesNotExist()
        compose.captureUiPage("inbox-offline-preview")
    }
}
