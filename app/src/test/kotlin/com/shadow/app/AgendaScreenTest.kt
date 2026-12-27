package com.shadow.app

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.shadow.bot.*
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgendaScreenTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val day = AgendaPage.day(System.currentTimeMillis())
    private fun clock(h: Int, m: Int) = day.atTime(h, m).atZone(AgendaPage.zone).toInstant().toEpochMilli()
    private val page = AgendaPage("losna", day, listOf(
        AgendaItem("a", AgendaKind.Reminder, "出门前带上相机和充电器", clock(19, 10)),
        AgendaItem("b", AgendaKind.Commitment, "核对周末出行的改签邮件", clock(19, 30)),
        AgendaItem("c", AgendaKind.Reminder, "整理今天的阅读笔记", clock(21, 15)),
    ), false)
    private val bot = BotState(connected = true, selected = "losna",
        roles = listOf(BotRole("losna", "a", "小影"), BotRole("book", "b", "阅读伙伴")),
        capabilities = setOf("agenda", "chat", "workDetails", "commitmentDetails"),
        agenda = AgendaState("losna", page),
        works = listOf(Work("w", "losna", "整理行程清单", "running", "", ""),
            Work("private", "book", "其他伙伴的工作", "completed", "", "")))

    @Test fun remainingTimeRoundsUpUntilTheDueInstant() {
        assertEquals("1 小时 1 分钟后", agendaDueLabel(3_600_001))
        assertEquals("1 小时后", agendaDueLabel(3_600_000))
        assertEquals("2 分钟后", agendaDueLabel(60_001))
        assertEquals("1 分钟内", agendaDueLabel(60_000))
        assertEquals("1 分钟内", agendaDueLabel(1))
        assertEquals("已到时间", agendaDueLabel(0))
        assertEquals("已到时间", agendaDueLabel(-1))
    }

    @Test fun dailyPageExpandsTheRightEntryAndWithdrawsOnLostGrant() {
        val vm = testBotViewModel(ui.activity.application)
        val model = mutableStateOf(bot)
        ui.setContent { BotTheme { BotScreen(ScreenState(bot = model.value, destination = Destination.Agenda), vm) } }
        ui.onNodeWithText("19:10").assertIsDisplayed()
        ui.onNodeWithText("带到对话").assertHasClickAction()
        ui.onNodeWithText("其他伙伴的工作").assertDoesNotExist()
        ui.onNodeWithText("整理行程清单").assertHasClickAction()
        ui.onNodeWithText("核对周末出行的改签邮件").performClick()
        ui.onNodeWithText("查看持续事项").assertHasClickAction()
        ui.onAllNodesWithText("带到对话").assertCountEquals(1)
        ui.captureUiPage("losna-agenda-dark")
        ui.onNodeWithText("核对周末出行的改签邮件").performClick()
        ui.onNodeWithText("带到对话").assertDoesNotExist()
        ui.runOnIdle {
            val remaining = page.copy(items = page.items.drop(1))
            model.value = bot.copy(agenda = AgendaState("losna", remaining))
        }
        ui.onNodeWithText("查看持续事项").assertHasClickAction()
        ui.onNodeWithText("出门前带上相机和充电器").assertDoesNotExist()
        ui.runOnIdle { model.value = bot.copy(capabilities = emptySet()) }
        ui.onNodeWithText("核对周末出行的改签邮件").assertDoesNotExist()
        ui.onNodeWithText("当前伙伴服务尚未开放今日安排。").assertExists()
    }

    @Test fun readOnlyAgendaHasNoEmptyExpandControls() {
        val vm = testBotViewModel(ui.activity.application)
        val readOnly = bot.copy(capabilities = setOf("agenda"))
        ui.setContent { BotTheme { AgendaScreen(ScreenState(bot = readOnly, directGateway = true), vm) } }
        ui.onNodeWithText("核对周末出行的改签邮件").assertIsDisplayed().assertHasNoClickAction()
        ui.onNodeWithText("工作动态").assertDoesNotExist()
        ui.onNodeWithText("带到对话").assertDoesNotExist()
        ui.onNodeWithText("查看持续事项").assertDoesNotExist()
    }

    @Test fun previewShowsOnlyTwoAndNeverLeaksAcrossPartners() {
        val vm = testBotViewModel(ui.activity.application)
        val model = mutableStateOf(bot.copy(selected = null))
        ui.setContent {
            BotTheme {
                Surface(color = MaterialTheme.colorScheme.background) {
                    Column(Modifier.padding(16.dp)) { AgendaPreview(ScreenState(bot = model.value), vm) {} }
                }
            }
        }
        ui.onNodeWithText("出门前带上相机和充电器").assertIsDisplayed()
        ui.onNodeWithText("整理今天的阅读笔记").assertDoesNotExist()
        ui.onNodeWithText("北京时间 · 共 3 项").assertIsDisplayed()
        ui.captureUiPage("losna-agenda-preview-dark")
        ui.onNodeWithText("阅读伙伴").performClick()
        ui.onNodeWithText("出门前带上相机和充电器").assertDoesNotExist()
        ui.runOnIdle { model.value = model.value.copy(agenda = AgendaState("book", AgendaPage("book", day, emptyList(), false))) }
        ui.onNodeWithText("今天没有待办提醒或定时跟进。").assertIsDisplayed()
    }

    @Test fun chatAllowsQuotingAnExistingMessageWithoutSendingIt() {
        val vm = testBotViewModel(ui.activity.application)
        val msg = Message("q", "assistant", "周末可以去海边", System.currentTimeMillis(), version = 1)
        val chat = bot.copy(messages = listOf(msg), capabilities = bot.capabilities + "scopedMaterial")
        ui.setContent { BotTheme { BotScreen(ScreenState(bot = chat, destination = Destination.Chat), vm) } }
        ui.onNodeWithContentDescription("消息操作").performClick()
        ui.onNodeWithText("引用到草稿").assertHasClickAction()
    }
}
