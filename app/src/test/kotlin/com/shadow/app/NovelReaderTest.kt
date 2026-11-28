package com.shadow.app

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.shadow.bot.NovelChapter
import com.shadow.bot.NovelContents
import com.shadow.bot.NovelText
import com.shadow.bot.ProjectDirectory
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NovelReaderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun returningToDirectoryKeepsItsPageAndWithdrawnAccessHidesTheBody() {
        val visible = mutableStateOf(true)
        val requests = mutableListOf<List<Any?>>()
        val directory = ProjectDirectory("host", 1, emptyList())
        compose.setContent { BotTheme {
            NovelReaderDialog(directory, visible.value, {}, { version, offset ->
                requests += listOf(version, offset)
                NovelContents("v1", offset, 42, if (offset == 0) 40 else null,
                    if (offset == 0) listOf(NovelChapter("c0", "序章", true)) else listOf(NovelChapter("c41", "远航", true)))
            }, { version, chapter, part, hash ->
                requests += listOf(version, chapter, part, hash)
                NovelText("远航", part, 2, "a".repeat(64), if (part == 0) "进入大海。" else "登上大陆。", null, null)
            })
        } }
        compose.onNodeWithText("下一页目录").performClick()
        compose.onNodeWithText("远航").performClick()
        compose.onNodeWithText("进入大海。").assertIsDisplayed()
        compose.onNodeWithText("下页正文").performClick()
        compose.onNodeWithText("登上大陆。").assertIsDisplayed()
        assertTrue(requests.contains(listOf("v1", "c41", 1, "a".repeat(64))))
        compose.runOnIdle { visible.value = false }
        compose.onNodeWithText("登上大陆。").assertDoesNotExist()
        compose.onNodeWithText("连接恢复后可继续阅读。").assertIsDisplayed()
        compose.runOnIdle { visible.value = true }
        compose.onNodeWithText("返回目录").performClick()
        compose.onNodeWithText("远航").assertIsDisplayed()
        compose.onNodeWithText("序章").assertDoesNotExist()
        compose.onNodeWithText("上一页目录").performClick()
        compose.onNodeWithText("序章").assertIsDisplayed()
    }
}
