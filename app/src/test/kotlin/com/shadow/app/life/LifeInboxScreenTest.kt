package com.shadow.app.life

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.shadow.app.BotTheme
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w320dp-h640dp-mdpi")
class LifeInboxScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun aQueuedMarkShowsItsActualStateAndTheArticleOpensWithItsOwner() {
        val owner = ProductSession("account", "subject", "https://life.example.com", "{}")
        val receipt = MutableStateFlow<String?>("pending")
        val store = object : LifeNoticeStore {
            override fun active() = owner
            override suspend fun page(owner: ProductSession, cursor: String?) = LifeNoticePage(listOf(
                LifeNotice("notice_one", "重试资料处理", "原始正文", "11-28 10:00", false, NoticeDestination("library_item","library_original",null))), null)
            override suspend fun preferences(owner: ProductSession, value: InboxPreferences) = "cmd_preferences"
        override suspend fun update(owner: ProductSession, item: String, action: NoticeAction) = "cmd_one"
            override fun observe(owner: ProductSession, commandId: String) = receipt
        }
        val inbox = LifeInboxController(store, CoroutineScope(Dispatchers.Unconfined))
        var opened: Pair<String, String>? = null
        inbox.open(owner.accountId)
        compose.setContent { BotTheme { InboxContent(inbox, {}, {}, {}, { target, account -> opened = target.id to account.accountId }) } }
        compose.onNodeWithText("原始正文").assertIsDisplayed()
        compose.onNodeWithText("查看资料").performClick()
        assertEquals("library_original" to owner.accountId, opened)
        compose.onNodeWithText("标为已读").performClick()
        compose.onNodeWithText("已保存在本机，等待同步", substring = true).assertIsDisplayed()
        compose.runOnIdle { receipt.value = "committed" }
        compose.onNodeWithText("11-28 10:00 · 已读").assertIsDisplayed()
        compose.onNodeWithText("标为已读").assertDoesNotExist()
    }
}
