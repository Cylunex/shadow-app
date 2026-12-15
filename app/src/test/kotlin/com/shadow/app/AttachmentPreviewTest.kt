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
import com.shadow.bot.Attachment
import com.shadow.bot.BotState
import com.shadow.bot.Message
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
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

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun previewHonorsExifRotationAndMirrorWithoutChangingOriginalBytes() {
        val file = java.io.File.createTempFile("preview-test-", ".jpg", compose.activity.cacheDir)
        try {
            val bitmap = android.graphics.Bitmap.createBitmap(160, 80, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            canvas.drawColor(android.graphics.Color.BLUE)
            canvas.drawRect(0f, 0f, 80f, 80f, android.graphics.Paint().apply { color = android.graphics.Color.RED })
            file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 98, it) }
            fun read(orientation: Int): android.graphics.Bitmap {
                android.media.ExifInterface(file.path).apply {
                    setAttribute(android.media.ExifInterface.TAG_ORIENTATION, orientation.toString())
                    saveAttributes()
                }
                val original = file.readBytes()
                val image = decodeAttachmentImage(80, file::inputStream)
                assertArrayEquals(original, file.readBytes())
                return image
            }
            val portrait = read(android.media.ExifInterface.ORIENTATION_ROTATE_90)
            assertEquals(40, portrait.width)
            assertEquals(80, portrait.height)
            assertTrue(android.graphics.Color.red(portrait.getPixel(20,10)) > 200)
            val mirror = read(android.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL)
            assertTrue(android.graphics.Color.blue(mirror.getPixel(10,20)) > 200)
        } finally { file.delete() }
    }

    @Test fun artifactPickerRejectsReplacementWithdrawalAndMismatchedWorkOrContact() {
        val artifact = com.shadow.bot.Artifact("item", "成果.txt", 30, "text/plain", true, "a".repeat(64), true)
        val target = WorkArtifactTarget("one", "work", artifact)
        val work = com.shadow.bot.Work("work", "one", "任务", "done", "", "", 1)
        val detail = com.shadow.bot.WorkDetail(work, emptyList(), emptyList(), listOf(artifact), emptySet(), false, false)
        val bot = BotState(selected = "one", workDetail = detail, capabilities = setOf("artifactDownload"))
        assertTrue(target.matches(bot))
        assertFalse(target.matches(bot.copy(selected = "two")))
        assertFalse(target.matches(bot.copy(needsLogin = true)))
        assertFalse(target.matches(bot.copy(capabilities = emptySet())))
        assertFalse(target.matches(bot.copy(workDetail = detail.copy(work = work.copy(id = "other")))))
        assertFalse(target.matches(bot.copy(workDetail = detail.copy(artifacts = emptyList()))))
        assertFalse(target.matches(bot.copy(workDetail = detail.copy(artifacts = listOf(artifact.copy(sha256 = "b".repeat(64)))))))
    }

    @Test fun saveCanFinishOnReturnToChatButNotAfterWithdrawalOrSwitchingContacts() = runBlocking<Unit> {
        val data = ByteArray(150_000) { it.toByte() }
        val attachment = Attachment("saved-doc", "附件.txt", "text/plain", data.size.toLong(), "a".repeat(64), "assetv_doc")
        val preview = AttachmentPreviewData.receive(compose.activity, attachment) { it.write(data) }
        val message = Message("m", "user", "", 1, attachments = listOf(attachment))
        val chat = ScreenState(destination = Destination.Chat, bot = BotState(selected = "one", messages = listOf(message)))
        preview.input().use { saving ->
            val prefix = ByteArray(65536)
            assertEquals(prefix.size, saving.read(prefix))
            preview.input().use { assertEquals(0, it.read()) }
            preview.close()
            assertThrows(IllegalStateException::class.java) { preview.input() }
            assertTrue(preview.canExport(chat, "one"))
            val changed = message.copy(attachments = listOf(attachment.copy(assetVersionId = "assetv_other")))
            assertFalse(preview.canExport(chat.copy(bot = chat.bot.copy(messages = listOf(changed))), "one"))
            assertFalse(preview.canExport(chat.copy(bot = chat.bot.copy(messages = emptyList())), "one"))
            assertFalse(preview.canExport(chat.copy(bot = chat.bot.copy(selected = "two")), "one"))
            assertFalse(preview.canExport(chat.copy(bot = chat.bot.copy(needsLogin = true)), "one"))
            assertArrayEquals(data, prefix + saving.readBytes())
        }
    }

    @Test fun sameSizedSecondPageCanPanAfterZooming() {
        val page = mutableIntStateOf(1)
        lateinit var marker: LayoutCoordinates
        compose.setContent {
            Box(Modifier.size(180.dp).testTag("preview")) {
                Box(Modifier.fillMaxSize().previewZoom(page.intValue), contentAlignment = Alignment.Center) {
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
