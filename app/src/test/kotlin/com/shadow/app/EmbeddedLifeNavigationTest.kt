package com.shadow.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import androidx.work.Configuration
import androidx.work.WorkManager
import com.shadow.life.HealthPermissionsActivity
import com.shadow.life.LifeEntry
import com.shadow.life.LifeRecordingService
import com.shadow.life.MainActivity as LifeActivity
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.TokenRequest
import net.openid.appauth.TokenResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.ClassName
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

// The JVM has no AndroidKeyStore. Substitute only the encrypted-preferences boundary
// so AppAuth, Life's session lifecycle, its activity and its Compose navigation run together.
@Implements(className = "androidx.security.crypto.MasterKeys", isInAndroidSdk = false)
class TestLifeMasterKeys {
    companion object {
        @JvmStatic @Implementation
        fun getOrCreate(spec: KeyGenParameterSpec): String = spec.keystoreAlias
    }
}

@Implements(className = "androidx.security.crypto.EncryptedSharedPreferences", isInAndroidSdk = false)
class TestLifeEncryptedPreferences {
    companion object {
        @JvmStatic @Implementation
        @Suppress("UNUSED_PARAMETER")
        fun create(
            context: Context, name: String,
            @ClassName("androidx.security.crypto.MasterKey") key: Any,
            @ClassName("androidx.security.crypto.EncryptedSharedPreferences\$PrefKeyEncryptionScheme") keyScheme: Any,
            @ClassName("androidx.security.crypto.EncryptedSharedPreferences\$PrefValueEncryptionScheme") valueScheme: Any
        ): SharedPreferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34], qualifiers = "w420dp-h820dp",
    instrumentedPackages = ["androidx.security.crypto"],
    shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class]
)
class EmbeddedLifeNavigationTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = RuntimeEnvironment.getApplication()

    @Test fun homeOpensLifeLoginInsideTheHostPackage() {
        val intent = LifeEntry.Home.intent(context)
        assertEquals(ComponentName(context, LifeActivity::class.java), intent.component)
        ActivityScenario.launch<LifeActivity>(intent).use {
            compose.onNodeWithText("Shadow Life").assertIsDisplayed()
            compose.onNodeWithText("使用 Shadow 账号继续").assertIsDisplayed()
        }
    }

    @Test fun quickRecordOpensTheNativeMealAndWeightActions() {
        installOfflineTestSession()
        ActivityScenario.launch<LifeActivity>(LifeEntry.QuickRecord.intent(context)).use {
            compose.onNodeWithText("记一餐").assertIsDisplayed()
            compose.onNodeWithText("记体重").assertIsDisplayed()
        }
    }

    @Test fun servicesOpensTheNativeFeatureDirectory() {
        installOfflineTestSession()
        ActivityScenario.launch<LifeActivity>(LifeEntry.Services.intent(context)).use {
            compose.onNodeWithText("服务中心").assertIsDisplayed()
            compose.onNodeWithText("搜索功能或记录").assertIsDisplayed()
        }
    }

    private fun installOfflineTestSession() {
        // Robolectric can omit provider startup. Require the real Startup registration
        // in the merged manifest before initializing this test process.
        val startup = context.packageManager.resolveContentProvider(
            "${context.packageName}.androidx-startup", PackageManager.GET_META_DATA
        )
        assertEquals("androidx.startup", startup?.metaData?.getString("androidx.work.WorkManagerInitializer"))
        if (!WorkManager.isInitialized()) {
            WorkManager.initialize(context, Configuration.Builder().build())
        }
        // UI routing needs a valid, unexpired synthetic session. All requests stay on loopback.
        val api = "http://127.0.0.1:1"
        val endpoint = Uri.parse("$api/oidc")
        val config = AuthorizationServiceConfiguration(endpoint, endpoint)
        val request = TokenRequest.Builder(config, "test-client")
            .setGrantType("refresh_token").setRefreshToken("test-refresh").build()
        val token = TokenResponse.Builder(request).setTokenType("Bearer")
            .setAccessToken("test-access").setAccessTokenExpiresIn(3600L).build()
        val state = AuthState(config).apply { update(token, null) }
        val account = "test-environment|test-person"
        val session = JSONObject().put("account", account).put("subject", "test-person")
            .put("api", api).put("auth_state", state.jsonSerializeString()).put("generation", 1)
        assertTrue(context.getSharedPreferences("shadow_life_sessions", Context.MODE_PRIVATE).edit()
            .putLong("session_generation", 1).putString("active_account", account)
            .putString("session:$account", session.toString()).commit())
    }

    @Test fun mergedManifestHasOneLauncherAndOneRecipientForEachSharedType() {
        val pm = context.packageManager
        fun targets(intent: Intent) = pm.queryIntentActivities(intent.setPackage(context.packageName), 0)
            .map { it.activityInfo.name }
        assertEquals(listOf(MainActivity::class.java.name),
            targets(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)))
        for (action in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) {
            for (type in listOf("text/plain", "image/jpeg", "application/pdf")) {
                assertEquals("$action $type", listOf("com.shadow.app.ShareDestinationActivity"),
                    targets(Intent(action).addCategory(Intent.CATEGORY_DEFAULT).setType(type)))
            }
        }
        assertEquals(listOf(ShareDestinationActivity::class.java.name),
            targets(Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")))
        val info = pm.getActivityInfo(ComponentName(context, LifeActivity::class.java), 0)
        assertFalse(info.exported)
        val systemEntry = pm.getActivityInfo(ComponentName(context, LifeSystemEntry::class.java), 0)
        assertTrue(systemEntry.exported)
        assertEquals(listOf(HealthPermissionsActivity::class.java.name), targets(Intent("androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE")))
        val usage = targets(Intent("android.intent.action.VIEW_PERMISSION_USAGE").addCategory("android.intent.category.HEALTH_PERMISSIONS"))
        val alias = pm.getActivityInfo(ComponentName(context, usage.single()), 0)
        assertEquals(HealthPermissionsActivity::class.java.name, alias.targetActivity)
        assertEquals("android.permission.START_VIEW_PERMISSION_USAGE", alias.permission)
        assertTrue(alias.exported)
        assertEquals(listOf("com.shadow.life.LibraryReferenceActivity"),
            targets(Intent(Intent.ACTION_VIEW, Uri.parse("shadow://life/library/test-item?revision=1"))
                .addCategory(Intent.CATEGORY_BROWSABLE)))
    }

    @Test fun publicSystemEntryForwardsOnlyTheHomeDestination() {
        val external = Intent(Intent.ACTION_VIEW, Uri.parse("https://life.example.com/app"))
            .setClass(context, LifeSystemEntry::class.java)
            .putExtra(Intent.EXTRA_TEXT, "external content")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val activity = Robolectric.buildActivity(LifeSystemEntry::class.java, external).create().get()
        val forwarded = requireNotNull(shadowOf(activity).nextStartedActivity)
        val expected = LifeEntry.Home.intent(context)
        assertEquals(expected.component, forwarded.component)
        assertEquals(expected.extras?.keySet(), forwarded.extras?.keySet())
        assertNull(forwarded.data)
        assertEquals(0, forwarded.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    @Test fun lifeAssetsAndServicesAreInstalledWithTheHost() {
        val pm = context.packageManager
        fun service(name: String) = pm.getServiceInfo(ComponentName(context, "com.shadow.life.$name"), 0)
        assertTrue(context is com.shadow.life.ShadowApp)
        assertEquals("android.permission.BIND_ACCESSIBILITY_SERVICE", service("LifeScreenCaptureService").permission)
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", service("LifeScreenshotTile").permission)
        for (name in listOf("LifeLocationService", "LifeRecordingService", "ScaleScanService")) {
            assertFalse(service(name).exported)
        }
        fun asset(name: String) = context.assets.open(name).bufferedReader().use { it.readText() }
        val personalRecords = JSONArray(asset("personal-records.json"))
        assertTrue((0 until personalRecords.length()).any { personalRecords.getJSONObject(it).getString("title") == "体检项目对照" })
        val workouts = JSONObject(asset("home-workout.json"))
        assertTrue(workouts.getJSONArray("days").length() > 0)
        assertTrue(workouts.getJSONArray("exercises").length() > 0)
        val provider = pm.resolveContentProvider("${context.packageName}.results", PackageManager.GET_META_DATA)
        assertEquals(false, provider?.exported)
        assertEquals(true, provider?.grantUriPermissions)
    }

    @Test fun recordingNotificationOpensLifeAndItsActionsReachItsOwnService() {
        val controller = Robolectric.buildService(LifeRecordingService::class.java).create()
        try {
            val service = controller.get()
            service.onStartCommand(Intent().setAction("pause"), 0, 1)
            val notification = requireNotNull(shadowOf(service).lastForegroundNotification)
            assertEquals(ComponentName(context, LifeActivity::class.java),
                shadowOf(notification.contentIntent).savedIntent.component)
            val actions = notification.actions.map { shadowOf(it.actionIntent).savedIntent }
            assertEquals(listOf("start", "stop"), actions.map { it.action })
            assertTrue(actions.all { it.component == ComponentName(context, LifeRecordingService::class.java) })
        } finally {
            controller.destroy()
        }
    }
}
