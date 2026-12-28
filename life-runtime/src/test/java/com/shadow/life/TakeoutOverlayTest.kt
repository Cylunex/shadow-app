package com.shadow.life

import android.app.Application
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowWindowManagerImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h720dp-mdpi")
class TakeoutOverlayTest {
    @Test fun upgradeKeepsOneOverlayAndDismissalDoesNotChooseForTheUser() {
        val service = Robolectric.buildService(OrderCaptureOverlayTest.CaptureService::class.java).create().get()
        val choices = mutableListOf<TakeoutChoice>()
        val card = TakeoutOverlay(service) { choices += it }
        card.update(TakeoutStage.Menu, false, 1200)
        assertTrue(card.show())
        val manager = Shadow.extract<ShadowWindowManagerImpl>(service.getSystemService(WindowManager::class.java))
        val view = manager.views.single() as ViewGroup
        assertTrue((view.layoutParams as WindowManager.LayoutParams).flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
        card.update(TakeoutStage.Checkout, true, 1200)
        assertSame(view, manager.views.single())
        assertTrue("夜宵" in (view.getChildAt(0) as TextView).text)
        assertTrue(choices.isEmpty())
        (view.getChildAt(2) as ViewGroup).getChildAt(2).performClick()
        assertTrue(choices.isEmpty())
        (view.getChildAt(3) as ViewGroup).getChildAt(2).performClick()
        assertEquals(listOf(TakeoutChoice.Wrong), choices)
        card.close()
        assertTrue(manager.views.isEmpty())
    }

    @Test fun pauseSurvivesRestartAndIsScopedByOwnerServerAndNight() {
        val prefs = org.robolectric.RuntimeEnvironment.getApplication().getSharedPreferences("rounds", 0)
        val owner = ProductSession("a", "person", "https://life.example.com", "test")
        val key = owner.takeoutKey()
        val night = "2026-12-28"
        val state = TakeoutRounds(night, 1, 123, true)
        prefs.storeRounds(key, state)
        assertEquals(state, prefs.rounds(owner.copy(generation = 2).takeoutKey(), night))
        assertEquals(TakeoutRounds(night), prefs.rounds(owner.copy(subjectId = "other").takeoutKey(), night))
        assertEquals(TakeoutRounds(night), prefs.rounds(owner.copy(apiBase = "https://other.example.com").takeoutKey(), night))
        assertFalse(prefs.rounds(key, "2026-12-29").paused)
    }
}
