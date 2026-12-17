package com.shadow.app

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.work.Configuration
import androidx.work.WorkManager
import com.shadow.bot.InboxItem
import com.shadow.bot.AttentionItem
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AssistantNotificationIsolationTest {
    @Test fun attentionChangesWakeOnlyOnceAndAreIndependentOfMessageReadMarks() {
        val item = InboxItem("one", "", 0, 0, "reply", "assistant", 12, 14)
        assertEquals("attention", notificationKind(item, "reply", 12, "reply", 20, 13))
        assertNull(notificationKind(item, "reply", 12, "reply", 20, 14))
        val viewed = item.copy(attentionKey = "commitments:one", attentionVersion = 4)
        assertNull(notificationKind(viewed, "reply", 12, "reply", 20, 13, 4))
        assertEquals("attention", notificationKind(viewed, "reply", 12, "reply", 20, 13, 3))
        val both = viewed.copy(attentionItems = listOf(AttentionItem("commitments:one", 14, 4), AttentionItem("commitments:two", 13, 2)))
        val marks = JSONObject().put("commitments:one", 4)
        assertEquals("attention", notificationKind(both, "reply", 12, "reply", 20, 12, 4, marks))
        marks.put("commitments:two", 2)
        assertNull(notificationKind(both, "reply", 12, "reply", 20, 12, 4, marks))
        val old = changedNotificationEntries(null, listOf(item))
        val reduced = changedNotificationEntries(old, listOf(item.copy(attentionSequence = 13)))
        assertEquals(14L, reduced!!.getJSONObject("one").getLong("attentionHigh"))
        assertNull(changedNotificationEntries(old, listOf(item)))
        check(changedNotificationEntries(old, listOf(item.copy(attentionSequence = 15))) != null)
    }

    private val context get() = RuntimeEnvironment.getApplication()
    private val manager get() = context.getSystemService(NotificationManager::class.java)
    private val lifeChannel = "shadow_life_reminders"

    @Before fun createChannels() {
        for (channel in listOf(ASSISTANT_NOTIFICATION_CHANNEL, lifeChannel)) {
            manager.createNotificationChannel(NotificationChannel(channel, channel, NotificationManager.IMPORTANCE_DEFAULT))
        }
    }

    private fun notification(channel: String, title: String) = Notification.Builder(context, channel)
        .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(title).build()

    private fun visibleTitles() = manager.activeNotifications.map {
        it.notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
    }.sorted()

    @Test fun unchangedPollSkipsLedgerWritesRegardlessOfOrderAndRefreshesOnChanges() {
        val first = InboxItem("one", "text", 4, 0, "reply", "assistant", 12)
        val second = first.copy(entryId = "two", messageId = "other")
        val original = requireNotNull(changedNotificationEntries(null, listOf(first, second)))
        assertNull(changedNotificationEntries(original, listOf(second, first)))
        val changed = requireNotNull(changedNotificationEntries(original, listOf(first.copy(workSequence = 13), second)))
        assertEquals(13L, changed.getJSONObject("one").getLong("workSequence"))
        val reply = requireNotNull(changedNotificationEntries(original, listOf(first, second.copy(messageId = "new"))))
        assertEquals("new", reply.getJSONObject("two").getString("message"))
        assertEquals(1, changedNotificationEntries(original, listOf(first))?.length())
        assertEquals(0, changedNotificationEntries(null, emptyList())?.length())
    }

    @Test fun postingAnAssistantUpdateLeavesLifeWithTheSameOldIdIntact() {
        val entry = "test-entry"
        manager.notify(entry.hashCode(), notification(lifeChannel, "Life"))
        manager.postAssistantUpdate(entry, notification(ASSISTANT_NOTIFICATION_CHANNEL, "first"))
        manager.postAssistantUpdate(entry, notification(ASSISTANT_NOTIFICATION_CHANNEL, "second"))
        assertEquals(listOf("Life", "second"), visibleTitles())

        manager.cancel(entry.hashCode())
        assertEquals(listOf("second"), visibleTitles())
    }

    @Test fun newEntriesSurviveHashCollisionsAndReplaceTheirLegacyNotification() {
        val first = "FB"
        val second = "Ea"
        assertEquals(first.hashCode(), second.hashCode())
        manager.notify(first.hashCode(), notification(ASSISTANT_NOTIFICATION_CHANNEL, "old"))
        manager.postAssistantUpdate(first, notification(ASSISTANT_NOTIFICATION_CHANNEL, "first"))
        manager.postAssistantUpdate(second, notification(ASSISTANT_NOTIFICATION_CHANNEL, "second"))
        assertEquals(listOf("first", "second"), visibleTitles())
    }

    @Test fun disablingAssistantChecksClearsNewAndLegacyUpdatesAndPreservesLife() {
        manager.notify(45, notification(ASSISTANT_NOTIFICATION_CHANNEL, "legacy bot"))
        manager.notify(0, notification(lifeChannel, "Life"))
        manager.postAssistantUpdate("entry", notification(ASSISTANT_NOTIFICATION_CHANNEL, "new bot"))

        if (!WorkManager.isInitialized()) WorkManager.initialize(context, Configuration.Builder().build())
        BackgroundChecks.configure(context, false)
        assertEquals(listOf("Life"), visibleTitles())
    }
}
