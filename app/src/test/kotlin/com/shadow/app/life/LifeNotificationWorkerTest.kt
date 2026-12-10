package com.shadow.app.life

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.impl.utils.taskexecutor.WorkManagerTaskExecutor
import androidx.work.workDataOf
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.NotificationSyncWorker
import com.shadow.life.ShadowApp
import com.shadow.life.SyncScheduler
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ShadowApp::class, instrumentedPackages = ["androidx.security.crypto", "com.shadow.life"],
    shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class, JournalTestKeys::class])
class LifeNotificationWorkerTest {
    @SuppressLint("RestrictedApi")
    @Test fun failingLaterPageStillSchedulesTheFirstPageReceiptAndRetryDoesNotRepost() = withLifeTestServer(
        respond = { path ->
            if (path == "/api/notifications?limit=100") 200 to
                """{"items":[{"id":"notice_paged","state":"pending","delivery_state":"ready","read_state":"unread"}],"next_cursor":"second"}"""
            else 503 to "{}"
        },
    ) { base ->
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val workConfig = Configuration.Builder().build()
        if (!WorkManager.isInitialized()) WorkManager.initialize(app, workConfig)
        val owner = testLifeSession(app, "notice-paged").copy(apiBase = base)
        app.sessions.save(owner)
        val work = WorkManager.getInstance(app)
        val syncName = SyncScheduler.workName(owner.accountId)
        assertTrue(work.getWorkInfosForUniqueWork(syncName).get(5, TimeUnit.SECONDS).isEmpty())
        val executor = Executor { it.run() }
        fun worker() = NotificationSyncWorker(app, WorkerParameters(
            UUID.randomUUID(), workDataOf("account_id" to owner.accountId), emptyList(), WorkerParameters.RuntimeExtras(),
            0, 0, executor, Dispatchers.IO, WorkManagerTaskExecutor(executor), workConfig.workerFactory,
            { _, _, _ -> error("This worker does not report progress") },
            { _, _, _ -> error("This worker does not run in the foreground") },
        ))
        val notifications = app.getSystemService(NotificationManager::class.java)
        assertEquals(ListenableWorker.Result.retry(), runBlocking { worker().doWork() })
        assertEquals(1, notifications.activeNotifications.size)
        assertTrue(work.getWorkInfosForUniqueWork(syncName).get(5, TimeUnit.SECONDS).isNotEmpty())

        notifications.cancelAll()
        assertEquals(ListenableWorker.Result.retry(), runBlocking { worker().doWork() })
        assertEquals(0, notifications.activeNotifications.size)
    }
}
