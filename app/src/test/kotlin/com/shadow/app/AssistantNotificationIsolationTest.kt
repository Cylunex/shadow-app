package com.shadow.app

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.work.Configuration
import androidx.work.WorkManager
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AssistantNotificationIsolationTest {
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
