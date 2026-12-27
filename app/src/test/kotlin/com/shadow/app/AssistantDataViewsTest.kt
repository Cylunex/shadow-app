package com.shadow.app

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import com.shadow.bot.*
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-mdpi", application = Application::class)
class AssistantDataViewsTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private fun render(content: @Composable () -> Unit) = ui.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.55f)) {
            BotTheme { Surface { content() } }
        }
    }

    private fun show(text: String) {
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text))
        ui.onNodeWithText(text).performScrollTo().assertIsDisplayed()
    }

    private fun capture(name: String) {
        val folder = System.getProperty("botScreenshots")?.let(::File) ?: return
        val image = ui.runOnIdle {
            val view = ui.activity.window.decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        folder.mkdirs()
        File(folder, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }

    @Test fun projectCardGroupsMoneyAndDatesWhilePreservingUnknownEvidenceAndSelection() {
        val page = ResourcePage(ResourceRef("foliant.trade", "17"), "示例证券", "2026-11-21T01:50:00Z", listOf(
            ResourceField("成交金额", "52.30"), ResourceField("方向", "买入"), ResourceField("成交时间", "2026-11-21T01:50:00Z"),
            ResourceField("来源说明", "按原文件记录"), ResourceField("佣金", "0")))
        var selections = 0
        render { ResourcePageContent(page, true, { selections++ }, {}, {}, onBack = {}) }
        show("成交量价")
        show("¥52.3")
        capture("助手卡片成交依据")
        show("0")
        show("2026-11-21 09:50:00")
        ui.onNodeWithText("2026-11-21T01:50:00Z").assertDoesNotExist()
        show("按原文件记录")
        assertEquals(0, selections)
        ui.onNodeWithText("问助手").assertIsDisplayed()
        ui.onNodeWithText("问助手").performClick()
        assertEquals(1, selections)
    }

    @Test fun followUpCalendarUsesTheScheduledDateAndPreservesUnscheduledWork() {
        val vm = testBotViewModel(ui.activity.application)
        val day = java.time.LocalDate.of(2026, 12, 3)
        val due = day.atTime(10, 30).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val task = Commitment("read", "entry", "询问验收结果", "waiting", "commitment", "ongoing", 1,
            "", false, "user_input", "收到回执后复核", due, null, emptySet())
        val page = CommitmentPage("entry", "source", 1, "r1", listOf(task, task.copy(id = "later", nextCheckAt = null, goal = "等待排期", waitReason = "等伙伴给出可用时间")), false)
        val bot = BotState(selected = "entry", capabilities = setOf("commitmentDetails"),
            commitments = CommitmentState(active = true, page = page))
        render { CommitmentScreen(ScreenState(bot = bot), vm) }
        show("2026年12月 · 星期四")
        show("下次检查 · 10:30")
        show("收到回执后复核")
        capture("助手检查日程")
        show("未约定检查时间 · 已载入 1 项")
        show("等待排期")
    }

    @Test fun timelineKeepsExecutionOutcomeSeparateFromDeliveryAndCanBeCollapsed() {
        val vm = testBotViewModel(ui.activity.application)
        val work = Work("w", "entry", "核对报告", "waiting", "", "", outcomeStatus = "partial",
            paused = true, waitingReason = "background_running", waitDetail = "核对已生成的报告", nativeActivity = listOf(WorkActivity(ActivityKind.Jobs, 0, 1, 1, 0)))
        val timeline = WorkTimeline(listOf(
            WorkEvent(1797638401000, "pause", "部分完成，等待跟进", 2, 1200, 0, 1,
                listOf(WorkActivity(ActivityKind.Research, 0, 0, 0, 2))),
            WorkEvent(1797638402000, "delivery", "正文已送达")), truncated = true)
        val detail = WorkDetail(work, emptyList(), emptyList(), emptyList(), emptySet(), false, false, timeline = timeline)
        val state = ScreenState(bot = BotState(selected = "entry", workDetail = detail), viewedWorkId = "w")
        render { WorkDetailScreen(state, vm) }
        show("部分完成")
        show("已暂停")
        show("核对已生成的报告")
        show("后台作业 完成 1，失败 1")
        show("后台作业结果待核对")
        val title = "执行时间线 · 2 条记录"
        show(title)
        ui.onNodeWithText("正文已送达").assertDoesNotExist()
        ui.onNodeWithText(title).performClick()
        show("仅显示近期记录")
        for (fact in listOf("第 2 版", "1.2 秒", "0 步", "1 个成果")) show(fact)
        show("研究调用 中断 2")
        show("正文已送达")
        capture("助手执行时间线")
        show(title)
        ui.onNodeWithText(title).performClick()
        ui.onNodeWithText("正文已送达").assertDoesNotExist()
    }

    @Test fun unboundEventsDoNotPromiseAnAutomaticCheckOrOfferResume() {
        val vm = testBotViewModel(ui.activity.application)
        val task = Commitment("event", "entry", "等更新", "paused", "commitment", "ongoing", 1,
            "", false, "external_event", "", 1000, null, setOf("commitment.cancel"), eventBinding = "unbound")
        val page = CommitmentPage("entry", "host", 0, "r", listOf(task), false)
        val bot = BotState(selected = "entry", capabilities = setOf("commitmentDetails"),
            commitments = CommitmentState(active = true, page = page))
        render { CommitmentScreen(ScreenState(bot = bot), vm) }
        show("入口未绑定")
        ui.onNodeWithText("下次检查", substring = true).assertDoesNotExist()
        ui.onNodeWithText("入口未绑定").performClick()
        ui.onNodeWithText("事件入口未绑定，当前不会自动触发。").assertExists()
        ui.onNodeWithText("继续跟进").assertDoesNotExist()
    }

    @Test fun groupCountsIncludeOnlyLoadedWorkAndAllOriginalGoalsRemainReachable() {
        val vm = testBotViewModel(ui.activity.application)
        val rows = listOf(Work("a", "entry", "核对附件", "running", "", "读原始照片"),
            Work("b", "entry", "归档出行记录", "completed", "已入库", ""),
            Work("c", "entry", "整理下一次清单", "running", "", "收集条目"))
        val browser = WorkBrowserState(items = rows, total = 150, loaded = true, next = "cursor")
        render { Progress(BotState(selected = "entry", workBrowser = browser, capabilities = setOf("workBrowse")), vm) }
        show("${workState("running")} · 已载入 2 项")
        capture("助手事项状态分组")
        ui.onNodeWithText("${workState("running")} · 已载入 2 项").performClick()
        ui.onNodeWithText("核对附件").assertDoesNotExist()
        ui.onNodeWithText("${workState("running")} · 已载入 2 项").performClick()
        show("整理下一次清单")
        show("归档出行记录")
        show("已显示 3 / 150 项")
        show("加载更多事项")
    }
}
