package com.shadow.app

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.shadow.bot.ApiFailure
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NovelReaderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun longChapterRendersOnlyVisibleBlocksAndKeepsThePagerDuringARead() {
        val directory = ProjectDirectory("host", 1, emptyList())
        val nextPage = CompletableDeferred<NovelText>()
        val hash = "c".repeat(64)
        val chapter = "首段内容".padEnd(899, '岸') + "\n" + ("海".repeat(899) + "\n").repeat(50) + "末段内容"
        val blocks = runBlocking { novelTextBlocks(chapter) }
        compose.setContent {
            BotTheme {
                NovelReaderDialog(directory, true, {}, { _, offset ->
                    NovelContents("v1", offset, 1, null, listOf(NovelChapter("chapter", "远航", true)))
                }, { _, _, part, _ ->
                    if (part == 0) NovelText("远航", 0, 2, hash, chapter, null, null) else nextPage.await()
                })
            }
        }
        compose.onNodeWithText("远航").performClick()
        awaitBody("首段内容", substring = true)
        compose.onNodeWithText("末段内容", substring = true).assertDoesNotExist()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(blocks.size)
        compose.onNodeWithText("末段内容", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("下页正文").performClick().assertIsNotEnabled()
        compose.onNodeWithText("末段内容", substring = true).assertIsDisplayed()
        compose.onNodeWithText("正文 1 / 2").assertIsDisplayed()
        compose.runOnIdle { nextPage.complete(NovelText("远航", 1, 2, hash, "下一页的开头", null, null)) }
        awaitBody("下一页的开头")
        compose.onNodeWithText("正文 2 / 2").assertIsDisplayed()
    }

    @Test fun failedPageTurnCanStayOnTheCurrentPageAndTurnAgain() {
        val directory = ProjectDirectory("host", 1, emptyList())
        val hash = "d".repeat(64)
        val requested = mutableListOf<Int>()
        var failNext = true
        compose.setContent { BotTheme {
            NovelReaderDialog(directory, true, {}, { _, offset ->
                NovelContents("v1", offset, 1, null, listOf(NovelChapter("chapter", "远航", true)))
            }, { _, _, part, _ ->
                requested += part
                if (part == 1 && failNext) throw java.io.IOException("offline")
                NovelText("远航", part, 2, hash, if (part == 0) "仍在当前页" else "成功翻页", null, null)
            })
        } }
        compose.onNodeWithText("远航").performClick()
        awaitBody("仍在当前页")
        compose.onNodeWithContentDescription("下页正文").performClick()
        awaitBody("留在当前页")
        compose.onNodeWithText("仍在当前页").assertIsDisplayed()
        compose.onNodeWithText("留在当前页").performClick()
        compose.onNodeWithContentDescription("下页正文").assertIsEnabled()
        assertEquals(listOf(0, 1), requested)

        compose.runOnIdle { failNext = false }
        compose.onNodeWithContentDescription("下页正文").performClick()
        awaitBody("成功翻页")
    }

    @Test fun chapterBlocksKeepAllCharactersWithoutSplittingSurrogatesOrCrLf() = runBlocking {
        for (boundary in listOf("🚢", "\r\n")) {
            val text = "海".repeat(899) + boundary + "浪".repeat(2_000)
            val blocks = novelTextBlocks(text)
            assertEquals(text, blocks.joinToString("") { text.substring(it) })
            assertEquals(898, blocks.first().last)
            assertTrue(blocks.all { it.last - it.first < 900 })
        }
        val tinyParagraphs = novelTextBlocks("字\n".repeat(50_000))
        assertTrue(tinyParagraphs.size < 170)
    }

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
        awaitBody("进入大海。")
        compose.onNodeWithContentDescription("下页正文").performClick()
        awaitBody("登上大陆。")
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

    @Test fun backingOutOfAnExpiredSavedChapterLoadsTheLatestDirectory() {
        val directory = ProjectDirectory("host", 1, emptyList())
        val saved = NovelReadingPosition("old", "old_chapter", 2, "e".repeat(64), 40, 6, 42)
        val requests = mutableListOf<Pair<String?, Int>>()
        val forgotten = mutableSetOf<String>()
        compose.setContent { BotTheme {
            NovelReaderDialog(directory, true, {}, { version, offset ->
                requests += version to offset
                NovelContents("current", offset, 1, null, listOf(NovelChapter("current_chapter", "新版章节", true)))
            }, { _, _, _, _ -> throw ApiFailure(410, "版本已撤下") },
                initialPosition = saved, forgetPosition = { forgotten.add(it) })
        } }
        awaitBody("重新读取")
        compose.onNodeWithContentDescription("返回目录").performClick()
        awaitBody("新版章节")
        assertEquals(listOf(null to 0), requests)
        assertEquals(setOf("old"), forgotten)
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
        awaitBody("风从海上吹来。")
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
        awaitBody("旧码头还亮着灯。")
        assertEquals(Triple("second", 0, null), requests.last())
        compose.onNodeWithContentDescription("上一章").performClick()
        awaitBody("风从海上吹来。")
        compose.onNodeWithContentDescription("下页正文").performClick()
        awaitBody("渡船已经靠岸。")
        assertEquals(Triple("first", 1, hash), requests.last())
        compose.onNodeWithContentDescription("下一章").assertIsEnabled().performClick()
        awaitBody("旧码头还亮着灯。")
        assertEquals(Triple("second", 0, null), requests.last())
    }

    private fun awaitBody(text: String, substring: Boolean = false) {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(text, substring = substring).assertIsDisplayed()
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
