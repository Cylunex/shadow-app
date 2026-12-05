package com.shadow.app

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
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
        compose.onNodeWithContentDescription("下一页目录").performClick()
        compose.onNodeWithText("远航").performClick()
        compose.onNodeWithText("进入大海。").assertIsDisplayed()
        compose.onNodeWithContentDescription("下页正文").performClick()
        compose.onNodeWithText("登上大陆。").assertIsDisplayed()
        assertTrue(requests.contains(listOf("v1", "c41", 1, "a".repeat(64))))
        compose.runOnIdle { visible.value = false }
        compose.onNodeWithText("登上大陆。").assertDoesNotExist()
        compose.onNodeWithText("连接恢复后可继续阅读。").assertIsDisplayed()
        compose.runOnIdle { visible.value = true }
        compose.onNodeWithContentDescription("返回目录").performClick()
        compose.onNodeWithText("远航").assertIsDisplayed()
        compose.onNodeWithText("序章").assertDoesNotExist()
        compose.onNodeWithContentDescription("上一页目录").performClick()
        compose.onNodeWithText("序章").assertIsDisplayed()
    }

    @Test fun chapterJumpAndPagerStayDistinctAtLargeTextSize() {
        val directory = ProjectDirectory("host", 1, emptyList())
        val requests = mutableListOf<Triple<String, Int, String?>>()
        val hash = "b".repeat(64)
        RuntimeEnvironment.setFontScale(1.6f)
        compose.setContent {
            BotTheme {
                NovelReaderDialog(directory, true, {}, { _, offset ->
                    NovelContents("v1", offset, 3, null, listOf(
                        NovelChapter("vol", "第一卷 · 海岸", false),
                        NovelChapter("first", "启程", true),
                        NovelChapter("second", "归来", true),
                    ))
                }, { _, chapter, part, expected ->
                    requests += Triple(chapter, part, expected)
                    if (chapter == "first") NovelText("启程", part, 2, hash,
                        if (part == 0) "风从海上吹来。" else "渡船已经靠岸。", null, "second")
                    else NovelText("归来", 0, 1, hash, "旧码头还亮着灯。", "first", null)
                }, bookTitle = "海岸手记")
            }
        }
        compose.onNodeWithText("第一卷 · 海岸").assertIsDisplayed().assertHasNoClickAction()
        captureReader("novel-contents-320")
        compose.onNodeWithText("启程").performClick()
        compose.onNodeWithText("风从海上吹来。").assertIsDisplayed()
        compose.onNodeWithText("正文 1 / 2").assertIsDisplayed()
        compose.onNodeWithContentDescription("下页正文").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithContentDescription("下一章").assertDoesNotExist()
        captureReader("novel-reading-320")
        val prefs = appearancePreferences(compose.activity)
        val previousAppearance = prefs.getString("theme", null)
        try {
            compose.runOnIdle { prefs.edit().putString("theme", "Dark").apply() }
            captureReader("novel-reading-dark-320")
        } finally {
            compose.runOnIdle { prefs.edit().putString("theme", previousAppearance).apply() }
        }
        compose.onNodeWithContentDescription("跳转章节").performClick()
        compose.onNodeWithText("下一章").performClick()
        compose.onNodeWithText("旧码头还亮着灯。").assertIsDisplayed()
        assertEquals(Triple("second", 0, null), requests.last())
        compose.onNodeWithContentDescription("上一章").performClick()
        compose.onNodeWithContentDescription("下页正文").performClick()
        compose.onNodeWithText("渡船已经靠岸。").assertIsDisplayed()
        assertEquals(Triple("first", 1, hash), requests.last())
        compose.onNodeWithContentDescription("下一章").assertIsEnabled().performClick()
        compose.onNodeWithText("旧码头还亮着灯。").assertIsDisplayed()
        assertEquals(Triple("second", 0, null), requests.last())
    }

    private fun captureReader(name: String) {
        val destination = System.getProperty("botScreenshots")?.let(::File) ?: return
        val bitmap = compose.runOnIdle {
            val view = checkNotNull(ShadowDialog.getLatestDialog()?.window?.decorView)
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        try {
            destination.mkdirs()
            File(destination, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            bitmap.recycle()
        }
    }

}
