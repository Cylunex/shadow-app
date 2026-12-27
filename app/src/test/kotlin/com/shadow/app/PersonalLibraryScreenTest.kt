package com.shadow.app

import android.app.Application
import android.net.Uri
import java.io.File
import java.util.UUID
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h670dp-mdpi", application = Application::class)
class PersonalLibraryScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var disk: String? = null
    private var draft: String? = null
    private fun model() = PersonalLibraryViewModel(compose.activity.application,
        PersonalLibraryStore({ disk }, { disk = it }), { draft }, { draft = it })

    private fun awaitState(condition: () -> Boolean) {
        compose.waitUntil(5000) {
            compose.waitForIdle()
            condition()
        }
    }

    @Test fun quickCaptureAcknowledgesAnExistingDraftWithoutOpeningAnotherAfterSave() {
        val model = model()
        val incoming = mutableStateOf<String?>("原来的草稿")
        compose.setContent { BotTheme {
            PersonalLibraryContent(model, {}, incoming.value, onIncomingHandled = { incoming.value = null })
        } }
        awaitState { incoming.value == null && model.editor != null && !model.busy }
        compose.runOnIdle { incoming.value = "" }
        awaitState { incoming.value == null && model.notice == "已恢复未保存草稿" && !model.busy }
        compose.runOnIdle {
            val editor = requireNotNull(model.editor)
            assertEquals("原来的草稿", editor.note.body)
            model.save(editor.copy(note = editor.note.copy(title = "原笔记")))
        }
        awaitState { model.editor == null && model.notes.size == 1 && !model.busy }
        assertEquals("原笔记", model.notes.single().title)
    }

    @Test fun aNoteOpenedFromSearchReturnsToTheCallerImmediately() {
        val note = PersonalNote(UUID.randomUUID().toString(), "搜索命中的笔记", "正文")
        PersonalLibraryStore({ disk }, { disk = it }).save(null, note)
        val model = model()
        var backs = 0
        compose.setContent { BotTheme {
            PersonalLibraryContent(model, {}, null, {}, onBack = { backs++ }, initialNoteId = note.id)
        } }
        awaitState { model.notes.singleOrNull()?.id == note.id }
        compose.onNodeWithText("编辑笔记").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.runOnIdle { assertEquals(1, backs) }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) fun offlineCaptureRestoresEditorAndOnlyHandsOffTheSelectedNote() {
        var model = model()
        val active = mutableStateOf(model)
        val share = mutableStateOf<String?>("分享进来的原文")
        var handoff: String? = null
        var backs = 0
        compose.setContent { BotTheme {
            PersonalLibraryContent(active.value, { handoff = it }, share.value, onIncomingHandled = { share.value = null }, onBack = { backs++ })
        } }
        awaitState { share.value == null && draft?.contains("分享进来的原文") == true }
        compose.onNodeWithContentDescription("正文").assert(hasSetTextAction())
        compose.onNodeWithText("保存").assertIsEnabled()
        compose.onNodeWithContentDescription("标题").performTextInput("摘录")
        awaitState { draft?.contains("摘录") == true }
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("放弃这次编辑？").assertIsDisplayed()
        compose.onNodeWithText("继续编辑").performClick()
        compose.runOnIdle { assertEquals(0, backs); assertNotNull(model.editor) }
        compose.runOnIdle { model = model(); active.value = model }
        awaitState { model.ready || model.notice != null }
        assertTrue(model.notice, model.ready)
        compose.onNodeWithText("摘录").assertExists()
        compose.captureUiPage("personal-note-editor-320")
        compose.onNodeWithText("保存").assertIsDisplayed().performClick()
        awaitState { model.editor == null && model.notes.size == 1 && draft.isNullOrEmpty() }
        compose.onNodeWithText("笔记已保存到本机。").assertExists()
        compose.captureUiPage("personal-library-320")
        compose.onNodeWithContentDescription("搜索标题或正文").performTextInput("不匹配")
        compose.waitUntil(5000) { compose.onAllNodesWithText("没有找到匹配的笔记。").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("搜索标题或正文").performTextClearance()
        assertNull(handoff)
        compose.onNodeWithText("摘录").performClick()
        compose.onNodeWithText("编辑笔记").assertIsDisplayed()
        compose.captureUiPage("personal-note-reading-320")
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithContentDescription("摘录的操作").performClick()
        compose.onNodeWithText("加入助手草稿").performClick()
        assertEquals("摘录\n\n分享进来的原文", handoff)
        compose.onNodeWithContentDescription("新建笔记").performClick()
        compose.onNodeWithContentDescription("返回").performClick()
        awaitState { model.editor == null && draft.isNullOrEmpty() }
        compose.onNodeWithText("放弃这次编辑？").assertDoesNotExist()
        compose.onNodeWithContentDescription("新建笔记").performClick()
        compose.onNodeWithContentDescription("标题").performTextInput("不保存的草稿")
        compose.onNodeWithContentDescription("正文")
            .performTouchInput { click(Offset(width / 2f, height * .75f)) }
            .assertIsFocused().performTextInput("写在空白处")
        awaitState { draft?.contains("写在空白处") == true }
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("放弃这次编辑？").assertIsDisplayed()
        compose.onNodeWithText("继续编辑").performClick()
        compose.onNodeWithText("写在空白处").assertExists()
        compose.onNodeWithContentDescription("笔记操作").performClick()
        compose.onNodeWithText("放弃编辑").performClick()
        compose.onNodeWithText("放弃这次编辑？").assertIsDisplayed()
        compose.onNodeWithText("放弃编辑").performClick()
        awaitState { model.editor == null && draft.isNullOrEmpty() }
        assertEquals(1, model.notes.size)
        compose.onNodeWithContentDescription("摘录的操作").performClick()
        compose.onNodeWithText("移除笔记").performClick()
        compose.onNodeWithText("取消").performClick()
        assertEquals(1, model.notes.size)
        compose.onNodeWithContentDescription("摘录的操作").performClick()
        compose.onNodeWithText("移除笔记").performClick()
        compose.onNodeWithText("移除").performClick()
        awaitState { model.notes.isEmpty() }
    }

    @Test fun filePickerResultDuringScreenRestoreIsMergedAndExported() {
        val item = PersonalNote(UUID.randomUUID().toString(), "拾取资料", "离线导入")
        val input = File(compose.activity.cacheDir, "library-import.json")
        input.writeText(PersonalLibraryFile.encode(listOf(item)))
        val output = File(compose.activity.cacheDir, "library-export.json")
        val vm = model()
        compose.setContent { BotTheme { PersonalLibraryContent(vm, {}, null, {}) } }
        compose.runOnIdle {
            vm.load()
            vm.importFile(Uri.fromFile(input))
            vm.exportFile(Uri.fromFile(output))
        }
        awaitState { !vm.busy && output.exists() }
        assertEquals(listOf(item), vm.notes)
        assertEquals(listOf(item), PersonalLibraryFile.decode(output.readText()))
    }
}
