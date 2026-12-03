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
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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
        val vm = BotViewModel(ui.activity.application)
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

    @Test fun groupCountsIncludeOnlyLoadedWorkAndAllOriginalGoalsRemainReachable() {
        val vm = BotViewModel(ui.activity.application)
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
