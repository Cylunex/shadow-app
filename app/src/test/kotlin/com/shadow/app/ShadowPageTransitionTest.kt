package com.shadow.app

import android.app.Application
import android.graphics.RenderNode
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShadowPageTransitionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun outgoingPageDisposesBeforeItsExitAnimationCompletes() {
        val target = mutableStateOf("概览")
        val active = mutableSetOf<String>()
        val disposed = mutableMapOf<String, Long>()
        compose.setContent {
            BotTheme {
                val page = target.value
                ShadowPageTransition(page, if (page == "概览") null else 1, Modifier.fillMaxSize()) {
                    DisposableEffect(Unit) {
                        active.add(page)
                        onDispose {
                            active.remove(page)
                            disposed[page] = compose.mainClock.currentTime
                        }
                    }
                    Text(page)
                }
            }
        }

        compose.onNodeWithText("概览").assertIsDisplayed()
        drawHardwareFrame()
        val firstChange = compose.mainClock.currentTime
        compose.runOnIdle { target.value = "事项" }
        compose.onNodeWithText("概览").assertDoesNotExist()
        compose.onNodeWithText("事项").assertIsDisplayed()
        drawHardwareFrame()
        compose.runOnIdle {
            assertEquals(setOf("事项"), active)
            assertTrue(disposed.getValue("概览") - firstChange < 220)
        }

        val secondChange = compose.mainClock.currentTime
        compose.runOnIdle { target.value = "资料" }
        compose.onNodeWithText("事项").assertDoesNotExist()
        compose.onNodeWithText("资料").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(setOf("资料"), active)
            assertTrue(disposed.getValue("事项") - secondChange < 220)
        }
    }

    private fun drawHardwareFrame() {
        compose.runOnIdle {
            val view = compose.activity.window.decorView
            val frame = RenderNode("Shadow page transition test")
            frame.setPosition(0, 0, view.width, view.height)
            try {
                val canvas = frame.beginRecording()
                assertTrue(canvas.isHardwareAccelerated)
                view.draw(canvas)
            } finally {
                frame.endRecording()
                frame.discardDisplayList()
            }
        }
    }
}
