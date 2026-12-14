package com.shadow.app.life

import android.os.Looper
import androidx.compose.ui.test.*
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.ShadowApp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ShadowApp::class, instrumentedPackages = ["androidx.security.crypto", "com.shadow.life"],
    shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class, JournalTestKeys::class])
class RecentLifeReadTest {
    @get:Rule val compose = androidx.compose.ui.test.junit4.createComposeRule()
    @Test fun recentFailureIsNotAnEmptyThreeDayWindow() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val day=java.time.LocalDate.parse("2026-12-14")
        val count=java.util.concurrent.atomic.AtomicInteger()
        withLifeTestServer({ path ->
            if (path.startsWith("/api/life/day")) count.incrementAndGet()
            if (path.contains("date=$day&")) 200 to """{"date":"$day","time_zone":"${java.time.ZoneId.systemDefault().id}","authorized_domains":["money"],"items":[],"total":0,"as_of":"2026-12-14"}"""
            else 503 to "{}"
        }) { server ->
            val owner = testLifeSession(app, "recent-test").copy(apiBase = server)
            app.sessions.save(owner)
            val vm = com.shadow.app.BotViewModel(app)
            compose.setContent {
                com.shadow.app.BotTheme {
                    com.shadow.app.LocalLifeOverview("",vm,com.shadow.app.ScreenState(),com.shadow.app.OverviewOwner(0,Result.success(owner)),{},day) {}
                }
            }
            compose.waitUntil(6000) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25))
                compose.onAllNodesWithText("暂时无法读取，点击重试").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(2,count.get())
            compose.onNodeWithText("近三天暂无生活记录").assertDoesNotExist()
        }
    }
}
