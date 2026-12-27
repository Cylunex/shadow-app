package com.shadow.app

import org.junit.Assert.assertTrue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.semantics.SemanticsActions
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.input.ImeAction
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShadowFormKeyboardTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun controlledFieldNormalizesRejectsAndResetsWithoutEchoingExternalEdits() {
        val value = mutableStateOf("原文")
        val edits = mutableListOf<String>()
        compose.setContent {
            BotTheme {
                ShadowTextField(value.value, { input ->
                    edits.add(input)
                    if (input.length <= 5) value.value = input.trim()
                }, Modifier.testTag("input"))
            }
        }
        val input = compose.onNodeWithTag("input")
        input.performTextReplacement("  中文 ")
        input.assertTextEquals("中文")
        input.performTextReplacement("不能接受过长的内容")
        input.assertTextEquals("中文")
        compose.runOnIdle { value.value = "" }
        input.assertTextEquals("")
        input.performTextInput("下一条")
        input.assertTextEquals("下一条")
        compose.runOnIdle { assertEquals(listOf("  中文 ", "不能接受过长的内容", "下一条"), edits) }
    }

    @Test fun passwordVisibilityKeepsTheSameBufferAndBlocksCopying() {
        val value = mutableStateOf("")
        val reveal = mutableStateOf(false)
        compose.setContent {
            BotTheme {
                ShadowTextField(value.value, { value.value = it }, Modifier.testTag("secret"),
                    password = true, revealPassword = reveal.value, singleLine = true)
            }
        }
        val secret = compose.onNodeWithTag("secret")
        secret.performClick().performTextInput("abc123")
        // Secure fields mask glyphs at layout time. EditableText still exposes the input to tests.
        fun displayed(): String {
            val layouts = mutableListOf<TextLayoutResult>()
            secret.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
            return layouts.single().layoutInput.text.text
        }
        assertEquals(6, displayed().length)
        assertFalse(displayed().contains("abc123"))
        secret.performTextInputSelection(TextRange(0, 6))
        assertFalse(secret.fetchSemanticsNode().config.contains(SemanticsActions.CopyText))
        compose.runOnIdle { reveal.value = true }
        secret.assertIsFocused()
        assertEquals("abc123", displayed())
        compose.runOnIdle { reveal.value = false }
        assertFalse(displayed().contains("abc123"))
        compose.runOnIdle { assertEquals("abc123", value.value) }
    }

    @Test fun nextSkipsADisabledFieldAcrossListItemsAndDoneClearsFocus() {
        compose.setContent {
            BotTheme {
                var first by remember { mutableStateOf("") }
                var last by remember { mutableStateOf("") }
                LazyColumn {
                    item { ShadowTextField(first, { first = it }, Modifier.testTag("first"), singleLine = true, imeAction = ImeAction.Next) }
                    item { ShadowTextField("", {}, Modifier.testTag("disabled"), singleLine = true, enabled = false) }
                    item { ShadowTextField(last, { last = it }, Modifier.testTag("last"), singleLine = true) }
                }
            }
        }
        val first = compose.onNodeWithTag("first")
        val last = compose.onNodeWithTag("last")
        first.performClick().assertIsFocused().performTextInput("资料")
        first.performImeAction()
        last.assertIsFocused().performTextInput("https://example.com")
        last.performImeAction()
        last.assertIsNotFocused().assertTextContains("https://example.com")
        first.assertTextContains("资料")
    }

    @Test fun nextReachesMultilineBodyAndNewlinesStayInTheText() {
        compose.setContent {
            BotTheme {
                var title by remember { mutableStateOf("") }
                var body by remember { mutableStateOf("") }
                Column {
                    ShadowTextField(title, { title = it }, Modifier.fillMaxWidth().testTag("title"),
                        singleLine = true, imeAction = ImeAction.Next)
                    ShadowTextField(body, { body = it }, Modifier.fillMaxWidth().testTag("body"))
                    Text(body, Modifier.testTag("draft"))
                }
            }
        }
        compose.onNodeWithTag("title").performClick().performImeAction()
        compose.onNodeWithTag("body").assertIsFocused().performTextInput("第一段\n第二段")
        compose.onNodeWithTag("draft").assertTextEquals("第一段\n第二段")
    }
}
