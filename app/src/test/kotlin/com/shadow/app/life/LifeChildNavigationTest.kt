package com.shadow.app.life

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import com.shadow.app.MainActivity
import com.shadow.bot.ResourceRef
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

class LifeChildNavigationHost : ComponentActivity() {
    lateinit var open: (Intent) -> Unit
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val child = rememberLifeChildLauncher(this)
            SideEffect { open = child }
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LifeChildNavigationTest {
    @Test fun aShellDestinationReturnsThroughBrowsePagesWithoutAnAssistantGateway() {
        val app = RuntimeEnvironment.getApplication()
        val input = Intent(app, LifeChildNavigationHost::class.java).putExtra(LIFE_SHELL_NAVIGATION, true)
        val controller = Robolectric.buildActivity(LifeChildNavigationHost::class.java, input)
        val host = controller.get()
        shadowOf(host).setCallingActivity(ComponentName(app, MainActivity::class.java))
        controller.setup()
        try {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
            fun open(): Int {
                host.open(Intent(host, LifeDayDetailActivity::class.java))
                val request = requireNotNull(shadowOf(host).nextStartedActivityForResult)
                assertTrue(request.intent.getBooleanExtra(LIFE_SHELL_NAVIGATION, false))
                assertNull(request.intent.getStringExtra(LifeWorkspaceActivity.GATEWAY_SESSION))
                return request.requestCode
            }
            host.activityResultRegistry.dispatchResult(open(), Activity.RESULT_CANCELED, null)
            assertFalse(host.isFinishing)
            host.activityResultRegistry.dispatchResult(open(), LifeShellDestination.Assistant.resultCode, null)
            assertTrue(host.isFinishing)
            assertEquals(LifeShellDestination.Assistant.resultCode, shadowOf(host).resultCode)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun navigatingBackPreservesTheListAndOnlyAMatchingCardClosesIt() {
        val app = RuntimeEnvironment.getApplication()
        val input = Intent(app, LifeChildNavigationHost::class.java)
            .putExtra(LifeWorkspaceActivity.GATEWAY_SESSION, "first")
            .putExtra(LifeWorkspaceActivity.RECORD_CARDS, true)
            .putStringArrayListExtra(LifeWorkspaceActivity.CARD_FEATURES, arrayListOf("lifeKitchenCards"))
        val controller = Robolectric.buildActivity(LifeChildNavigationHost::class.java, input)
        val host = controller.get()
        shadowOf(host).setCallingActivity(ComponentName(app, MainActivity::class.java))
        controller.setup()
        try {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
            fun open(): Int {
                host.open(Intent(host, LifeDayDetailActivity::class.java))
                val request = requireNotNull(shadowOf(host).nextStartedActivityForResult)
                assertEquals("first", request.intent.getStringExtra(LifeWorkspaceActivity.GATEWAY_SESSION))
                assertTrue(request.intent.getBooleanExtra(LifeWorkspaceActivity.RECORD_CARDS, false))
                assertEquals(listOf("lifeKitchenCards"),request.intent.getStringArrayListExtra(LifeWorkspaceActivity.CARD_FEATURES))
                return request.requestCode
            }
            host.activityResultRegistry.dispatchResult(open(), Activity.RESULT_CANCELED, null)
            assertFalse(host.isFinishing)
            val ref = ResourceRef("life.visit", "visit_fixture", "a".repeat(64), "trip_weekend")
            host.activityResultRegistry.dispatchResult(open(), Activity.RESULT_OK, lifeCardResult(ref, ref.lifeSourceScope!!, "other"))
            assertFalse(host.isFinishing)
            host.activityResultRegistry.dispatchResult(open(), Activity.RESULT_OK, lifeCardResult(ref, ref.lifeSourceScope!!, "first"))
            assertTrue(host.isFinishing)
            assertEquals(Activity.RESULT_OK, shadowOf(host).resultCode)
            assertEquals("trip_weekend", shadowOf(host).resultIntent.getStringExtra(LifeWorkspaceActivity.CARD_PARENT))
        } finally { controller.pause().stop().destroy() }
    }
}
