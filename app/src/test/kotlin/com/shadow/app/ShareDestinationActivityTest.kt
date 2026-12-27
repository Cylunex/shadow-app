package com.shadow.app

import android.app.Application
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import org.junit.Assert.*
import org.junit.Rule
import org.robolectric.annotation.GraphicsMode
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShareDestinationActivityTest {
    @get:Rule val compose = createEmptyComposeRule()
    @Test fun sharedPageWithCommentaryIsStoredAsANote() {
        assertTrue(isLifeShareLink("https://example.com/生活?q=1"))
        assertFalse(isLifeShareLink("https://example.com/article\n这段文字也要保存。"))
        assertFalse(isLifeShareLink("https://"))
    }

    private fun open(intent: Intent) = ActivityScenario.launch<ShareDestinationActivity>(intent)

    private fun ActivityScenario<ShareDestinationActivity>.activity(): ShareDestinationActivity {
        lateinit var activity: ShareDestinationActivity
        onActivity { activity = it }
        return activity
    }

    @Test fun selectedTextSurvivesRecreationAndRoutesOnlyAfterSelection() {
        val original = " 第一行\n第二行 "
        val incoming = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")
            .putExtra(Intent.EXTRA_PROCESS_TEXT, original).putExtra("bot-entry", "untrusted")
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
        open(incoming).use { scenario ->
            scenario.recreate()
            val activity = scenario.activity()
            assertNull(shadowOf(activity).nextStartedActivity)
            compose.onNodeWithText("存入我的资料").performClick()
            val outgoing = shadowOf(activity).nextStartedActivity
            assertEquals(MainActivity::class.java.name, outgoing.component?.className)
            assertEquals(activity.packageName, outgoing.component?.packageName)
            assertEquals(ACTION_COLLECT_TEXT, outgoing.action)
            assertEquals(original, outgoing.getStringExtra(Intent.EXTRA_TEXT))
            assertEquals(setOf(Intent.EXTRA_TEXT), outgoing.extras!!.keySet())
            assertEquals(0, outgoing.flags)
            assertTrue(activity.isFinishing)
        }
    }

    @Test fun longTextKeepsLifeAvailableWithoutTruncatingItAndCancelSendsNothing() {
        val text = "文".repeat(PersonalLibraryFile.maxBody + 1)
        val incoming = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        open(incoming).use { scenario ->
            val activity = scenario.activity()
            compose.onNodeWithText("发给助手").assertIsNotEnabled()
            compose.onNodeWithText("存入我的资料").assertIsNotEnabled()
            compose.onNodeWithText("取消").performClick()
            assertTrue(activity.isFinishing)
            assertNull(shadowOf(activity).nextStartedActivity)
        }
        open(incoming).use { scenario ->
            val activity = scenario.activity()
            compose.onNodeWithText("收录到 Life").performClick()
            val outgoing = shadowOf(activity).nextStartedActivity
            assertEquals(LifeShareActivity::class.java.name, outgoing.component?.className)
            assertEquals(activity.packageName, outgoing.component?.packageName)
            assertEquals(Intent.ACTION_SEND, outgoing.action)
            assertEquals(text, outgoing.getStringExtra(Intent.EXTRA_TEXT))
        }
    }

    @Suppress("DEPRECATION")
    @Test fun clipOnlyFilesAndStreamsAreDeduplicatedWithReadOnlyGrantsToEachNativeTarget() {
        val first = Uri.parse("content://photos/one")
        val second = Uri.parse("content://photos/two")
        val incoming = Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*").apply {
            clipData = ClipData.newRawUri("photos", first).apply { addItem(ClipData.Item(second)) }
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(second))
            putExtra(Intent.EXTRA_TEXT, "配图说明")
            putExtra("bot-entry", "untrusted")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val granted = setOf(first, second)
        val share = ReceivedShare.read(incoming, granted::contains)
        open(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "文")).use { scenario ->
            val targetActivity = scenario.activity()
            for (target in listOf(ShareTarget.LIFE, ShareTarget.ASSISTANT)) {
                val outgoing = share.intentFor(targetActivity, target)
                val expected = if (target == ShareTarget.LIFE) LifeShareActivity::class.java.name else MainActivity::class.java.name
                assertEquals(expected, outgoing.component?.className)
                assertEquals(Intent.ACTION_SEND_MULTIPLE, outgoing.action)
                assertEquals("image/*", outgoing.type)
                assertEquals("配图说明", outgoing.getStringExtra(Intent.EXTRA_TEXT))
                assertEquals(listOf(first, second), outgoing.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM))
                assertEquals(listOf(first, second), (0 until outgoing.clipData!!.itemCount).map { outgoing.clipData!!.getItemAt(it).uri })
                assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, outgoing.flags)
                val keys = setOf(Intent.EXTRA_TEXT, Intent.EXTRA_STREAM)
                if (target == ShareTarget.LIFE) {
                    assertTrue(outgoing.getStringExtra(EXTRA_LIFE_SHARE_BATCH).orEmpty().matches(Regex("[a-f0-9]{32}")))
                    assertEquals(keys + EXTRA_LIFE_SHARE_BATCH, outgoing.extras!!.keySet())
                } else assertEquals(keys, outgoing.extras!!.keySet())
            }
            incoming.removeExtra(Intent.EXTRA_STREAM)
            incoming.clipData = ClipData.newRawUri("photos", first)
            val single = ReceivedShare.read(incoming, granted::contains).intentFor(targetActivity, ShareTarget.ASSISTANT)
            assertEquals(Intent.ACTION_SEND, single.action)
            assertEquals(first, single.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            assertThrows(IllegalArgumentException::class.java) { ReceivedShare.read(incoming) { false } }
            incoming.flags = 0
            assertThrows(IllegalArgumentException::class.java) { ReceivedShare.read(incoming) { true } }
        }
    }

    @Test fun malformedTextTypeOrPrivateFileIsRejectedBeforeChoosing() {
        val wrong = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_TEXT, "文字")
        open(wrong).use { scenario ->
            compose.onNodeWithText("文字分享需要文本类型。").assertIsDisplayed()
            assertNull(shadowOf(scenario.activity()).nextStartedActivity)
        }

        wrong.putExtra(Intent.EXTRA_STREAM, Uri.parse("file:///private/item"))
        assertThrows(IllegalArgumentException::class.java) { ReceivedShare.read(wrong) { true } }
    }
}
