package com.shadow.app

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
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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
