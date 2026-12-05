package com.shadow.app

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w320dp-h640dp-mdpi")
class AttachmentPreviewTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun sameSizedSecondPageCanPanAfterZooming() {
        val page = mutableIntStateOf(1)
        lateinit var marker: LayoutCoordinates
        compose.setContent {
            Box(Modifier.size(180.dp).testTag("preview")) {
                Box(Modifier.fillMaxSize().then(rememberPreviewZoom(page.intValue)), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(4.dp).onGloballyPositioned { marker = it })
                }
            }
        }
        val preview = compose.onNodeWithTag("preview")
        fun markerX() = compose.runOnIdle { marker.localToRoot(Offset.Zero).x }
        fun pan() = preview.performTouchInput { swipe(center, center + Offset(60f, 0f)) }

        preview.performTouchInput { doubleClick(center) }
        val firstStart = markerX()
        pan()
        assertTrue(markerX() > firstStart + 10f)

        compose.runOnIdle { page.intValue = 2 }
        preview.performTouchInput { doubleClick(center) }
        val secondStart = markerX()
        pan()
        assertTrue(markerX() > secondStart + 10f)
    }
}
