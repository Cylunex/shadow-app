package com.shadow.app.life

import android.net.Uri
import androidx.work.Configuration
import androidx.work.WorkManager
import com.shadow.app.ShadowApplication
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.life.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ShadowApplication::class,
    shadows = [TestLifeEncryptedPreferences::class, JournalTestKeys::class])
class TakeoutSettingsTest {
    @Test fun eventBurstsShareOneContextAndAConflictReloadsWithoutGrantingScreenPermission() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        if (!WorkManager.isInitialized()) WorkManager.initialize(app, Configuration.Builder().build())
        val requests = AtomicInteger()
        withLifeTestServer({ path ->
            requests.incrementAndGet()
            val url = Uri.parse(path)
            if (url.path != "/api/life/capture/takeout") 404 to "{}" else
                200 to JSONObject("""{"revision":4,"rule":{"enabled":false,"platforms":["meituan","eleme","taobao"],
                    "start_minute":1200,"end_minute":120,"weekdays":[1,2,3,4,5],"china_holidays":true,
                    "work_dates":[],"rest_dates":[]},"dinner_recorded":null}""")
                    .put("date", url.getQueryParameter("date")).put("time_zone", url.getQueryParameter("time_zone"))
                    .put("as_of", Instant.now().toString()).toString()
        }) { api ->
            val owner = testLifeSession(app, "reminder").copy(apiBase = api)
            app.sessions.save(owner)
            val store = app.takeoutReminders
            val pkg = "me.ele"
            CaptureAppPermissions.save(app, owner, pkg, shake = true, screen = false)
            runBlocking {
                val values = (1..30).map { async { store.refresh(owner, force = false) } }.awaitAll()
                assertEquals(1, requests.get())
                assertTrue(values.all { it.revision == 4L && it.rule == defaultTakeoutRule() })
                val next = store.save(owner, values.first(), defaultTakeoutRule().copy(enabled = true))
                assertFalse(CaptureAppPermissions.screen(app, owner, pkg))
                assertTrue(store.local(owner).rule.enabled)
                assertFalse(store.local(owner.copy(subjectId = "other")).rule.enabled)
                val id = requireNotNull(next.pending)
                val row = app.database.commands().command(id)!!
                assertEquals("life.set_takeout_reminder", row.capability)
                assertTrue(row.body.startsWith("slq1."))
                val input = JSONObject(app.queue.commandBody(row)).getJSONObject("input")
                assertEquals(4, input.getInt("expected_revision"))
                assertTrue(input.getJSONObject("rule").getBoolean("enabled"))
                assertEquals(id, store.refresh(owner).pending)
                app.database.commands().mark(id, "blocked")
                val latest = store.refresh(owner)
                assertFalse(latest.rule.enabled)
                assertNull(latest.pending)
                assertEquals(2, requests.get())
            }
        }
    }
}
