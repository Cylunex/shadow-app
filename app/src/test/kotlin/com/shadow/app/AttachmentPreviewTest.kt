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
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import com.shadow.bot.Attachment
import com.shadow.bot.AttachmentSource
import com.shadow.bot.MessageContextPage
import com.shadow.bot.MessageRef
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
    @Test fun pinchRespectsTheCentroidAndClampsWhenZoomingOut() {
        val focus = Offset(75f, 25f)
        val pan = Offset.Zero.previewPan(focus, Offset.Zero, 100f, 100f, 1f, 2f)
        org.junit.Assert.assertEquals(Offset(-25f, 25f), pan)
        val edge = pan.previewPan(Offset.Unspecified, Offset(200f, -200f), 100f, 100f, 2f, 2f)
        org.junit.Assert.assertEquals(Offset(50f, -50f), edge)
        val reset = edge.previewPan(focus, Offset.Zero, 100f, 100f, 2f, 1f)
        org.junit.Assert.assertEquals(0f, reset.getDistance(), 0f)
    }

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
        val preview = AttachmentPreviewData.receive(compose.activity, attachment, PreviewSource("one")) { it.write(data) }
        val message = Message("m", "user", "", 1, attachments = listOf(attachment))
        val chat = ScreenState(destination = Destination.Chat, bot = BotState(selected = "one", messages = listOf(message)))
        preview.input().use { saving ->
            val prefix = ByteArray(65536)
            assertEquals(prefix.size, saving.read(prefix))
            preview.input().use { assertEquals(0, it.read()) }
            preview.close()
            assertThrows(IllegalStateException::class.java) { preview.input() }
            assertTrue(preview.canExport(chat))
            val changed = message.copy(attachments = listOf(attachment.copy(assetVersionId = "assetv_other")))
            assertFalse(preview.canExport(chat.copy(bot = chat.bot.copy(messages = listOf(changed)))))
            assertFalse(preview.canExport(chat.copy(bot = chat.bot.copy(messages = emptyList()))))
            assertFalse(preview.canExport(chat.copy(bot = chat.bot.copy(selected = "two"))))
            assertFalse(preview.canExport(chat.copy(bot = chat.bot.copy(needsLogin = true))))
            assertArrayEquals(data, prefix + saving.readBytes())
        }
    }

    @Test fun returningToTheSameContextAllowsSavingButReplacingItsAnchorOrEpochStopsIt() = runBlocking<Unit> {
        val file = Attachment("saved-doc", "附件.txt", "text/plain", 3, "a".repeat(64), "assetv_doc")
        val message = Message("m", "user", "", 1, attachments = listOf(file))
        val page = MessageContextPage("host", "one", 2, MessageRef("m", "user"), listOf(message), null, null)
        val state = ScreenState(destination = Destination.MessageContext,
            bot = BotState(selected = "one", messages = listOf(message), messageContext = page))
        val source = PreviewSource("one", page.identity)
        AttachmentPreviewData.receive(compose.activity, file, source) { it.write(byteArrayOf(1, 2, 3)) }.use { preview ->
            val opened = state.copy(destination = Destination.AttachmentPreview,
                attachmentOrigin = Destination.MessageContext, attachmentPreview = preview)
            assertTrue(preview.canExport(opened))
            assertEquals(Destination.MessageContext, opened.reconnectPage())
            assertEquals(Destination.Chat, opened.copy(attachmentOrigin = Destination.Chat).reconnectPage())
            assertEquals(Destination.Search, opened.copy(messageContextOrigin = Destination.Search,
                bot = opened.bot.copy(selected = "other")).reconnectPage())
            assertFalse(preview.canExport(opened.copy(attachmentPreview = null)))
            preview.input().use { reader ->
                assertEquals(1, reader.read())
                preview.close()
                fun allowed(context: MessageContextPage?) = preview.canExport(state.copy(bot = state.bot.copy(messageContext = context)))
                assertTrue(allowed(page.copy(before = "older")))
                assertFalse(allowed(null))
                assertFalse(allowed(page.copy(items = emptyList())))
                assertFalse(allowed(page.copy(anchor = MessageRef("other", "user"))))
                assertFalse(allowed(page.copy(generation = "other")))
                assertFalse(allowed(page.copy(epoch = 3)))
                assertFalse(preview.canExport(state.copy(destination = Destination.Chat)))
                assertArrayEquals(byteArrayOf(2, 3), reader.readBytes())
            }
        }
    }

    @Test fun uploadedDraftUsesVerifiedLocalBytesAndDiscardsPartialOrCorruptCopiesBeforeDownload() = runBlocking<Unit> {
        val bytes = ByteArray(90000) { it.toByte() }
        val valid = AttachmentSource { bytes.inputStream() }
        val file = Attachment("local-doc", "原件.jpg", "image/jpeg", bytes.size.toLong(), valid.inspect().second, "assetv_doc")
        val source = PreviewSource("one")
        AttachmentPreviewData.receive(compose.activity, file, source, valid) { error("unexpected download") }.use {
            assertArrayEquals(bytes, it.input().use { stream -> stream.readBytes() })
        }
        val invalid = listOf(AttachmentSource { ByteArray(bytes.size).inputStream() },
            AttachmentSource { bytes.copyOf(200).inputStream() }, AttachmentSource { throw java.io.FileNotFoundException() })
        for (local in invalid) {
            var downloads = 0
            AttachmentPreviewData.receive(compose.activity, file, source, local) {
                downloads++
                it.write(bytes)
            }.use {
                assertEquals(1, downloads)
                assertArrayEquals(bytes, it.input().use { stream -> stream.readBytes() })
            }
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
