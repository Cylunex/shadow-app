package com.shadow.life

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAccessibilityService
import org.robolectric.shadows.ShadowWindowManagerImpl
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime

@Implements(EncryptedStorage::class, isInAndroidSdk = false)
class TakeoutTestPreferences {
    @Implementation fun preferences(context: Context, name: String): SharedPreferences =
        context.getSharedPreferences(name, Context.MODE_PRIVATE)
}

class TakeoutFixtureApp : ShadowApp() {
    override suspend fun fetchTakeoutContext(owner: ProductSession, date: String, zone: String) =
        TakeoutContextDto(1, defaultTakeoutRule().copy(enabled = true), date, zone, Instant.now().toString(), null)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TakeoutFixtureApp::class, shadows = [TakeoutTestPreferences::class],
    qualifiers = "w360dp-h720dp-mdpi")
class TakeoutControllerTest {
    @Test fun dwellCancelsOnExitAndOneDecisionCoversTheOtherAppsEvenAfterReentry() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val owner = ProductSession("person", "subject", "https://life.example.com", "{}")
        app.sessions.save(owner)
        app.sessions.activate(owner.accountId)
        runBlocking { app.takeoutReminders.refresh(owner) }
        val builder = Robolectric.buildService(LifeScreenCaptureService::class.java).create()
        val service = builder.get()
        val simulated = Shadow.extract<ShadowAccessibilityService>(service)
        val manager = Shadow.extract<ShadowWindowManagerImpl>(service.getSystemService(WindowManager::class.java))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val clock = { LocalDateTime.parse("2026-12-28T21:00") }
        val controller = TakeoutController(service, scope, { true }, clock)
        val ui = shadowOf(Looper.getMainLooper())
        fun settle(ready: () -> Boolean) {
            repeat(120) {
                ui.idle()
                if (ready()) return
                Thread.sleep(5)
            }
            fail("未进入预期的提醒状态")
        }
        fun visit(pkg: String, text: String, grant: Boolean = true) {
            val root = AccessibilityNodeInfo().apply { packageName = pkg }
            simulated.setRootInActiveWindow(root)
            CaptureAppPermissions.save(app, owner, pkg, shake = false, screen = grant)
            controller.window(owner, pkg, root.windowId)
            controller.prepare(owner, pkg, root.windowId)
            val controls = requireNotNull(controller.controls(owner, pkg, root.windowId))
            text.lines().forEach { controls.visit(it, true, false) }
            controller.page(text, controls)
        }
        val mt = "com.sankuai.meituan"
        val ele = "me.ele"
        val checkout = "淘宝闪购\n米饭 ×1\n立即配送\n确认订单\n合计 ¥15\n提交订单"
        val menu = "奶茶 ¥18\n配送费¥1\n选择规格\n加入购物车"
        val prefs = app.takeoutReminders.prefs
        val key = owner.takeoutKey()
        try {
            visit(mt, menu)
            settle { prefs.getInt("$key.meituan.candidate", 0) == 1 }
            ui.idleFor(Duration.ofMillis(7999))
            assertTrue(manager.views.isEmpty())
            controller.window(owner, "other", 9)
            ui.idleFor(Duration.ofSeconds(2))
            assertTrue(manager.views.isEmpty())
            visit(ele, checkout)
            settle { manager.views.size == 1 }
            val card = manager.views.single() as ViewGroup
            (card.getChildAt(2) as ViewGroup).getChildAt(1).performClick()
            assertTrue(manager.views.isEmpty())
            assertEquals(1, prefs.getInt("$key.eleme.allow", 0))
            visit(mt, checkout)
            settle { prefs.getInt("$key.meituan.quiet", 0) == 1 }
            visit("com.taobao.taobao", checkout)
            settle { prefs.getInt("$key.taobao.quiet", 0) == 1 }
            assertTrue(manager.views.isEmpty())
            assertEquals(1, prefs.rounds(key, "2026-12-28").count)
            assertTrue(simulated.globalActionsPerformed.isEmpty())
            prefs.storeRounds(key, TakeoutRounds("2026-12-28"))
            visit(mt, checkout, grant = false)
            settle { controller.controls(owner, mt, -1) == null }
            assertTrue(manager.views.isEmpty())
            visit(ele, checkout)
            settle { manager.views.size == 1 }
            controller.changed(owner.copy(generation = 27))
            assertTrue(manager.views.isEmpty())
        } finally {
            controller.leave()
            scope.cancel()
            builder.destroy()
        }
    }
}
