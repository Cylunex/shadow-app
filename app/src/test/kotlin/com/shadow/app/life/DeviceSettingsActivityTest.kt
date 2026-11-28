package com.shadow.app.life

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.enqueueLifeCommand
import com.shadow.life.LifeRecordingService
import com.shadow.life.ProductSession
import com.shadow.life.ScaleScanService
import com.shadow.life.ShadowApp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], instrumentedPackages = ["androidx.security.crypto"],
    shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class])
class DeviceSettingsActivityTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as ShadowApp

    @Test fun nearbyPermissionsFollowAndroidVersionAndApproximateLocationCanStartAStay() {
        assertFalse(DeviceCapture.Scale.allowed(33) { it == Manifest.permission.BLUETOOTH_SCAN })
        assertTrue(DeviceCapture.Scale.allowed(33) { it in setOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT) })
        assertTrue(DeviceCapture.Scale.allowed(30) { it == Manifest.permission.ACCESS_FINE_LOCATION })
        assertTrue(DeviceCapture.Location.allowed(34) { it == Manifest.permission.ACCESS_COARSE_LOCATION })
        assertFalse(DeviceCapture.Recording.allowed(34) { it == Manifest.permission.ACCESS_COARSE_LOCATION })
    }

    private fun login(id: String): DeviceOwner {
        val owner = testLifeSession(app, id)
        return DeviceOwner(owner.accountId, owner.generation, owner.subjectId)
    }

    @Test fun bodyProfileUsesOnlyTheCurrentSubjectAndTheBluetoothPairingKeyStaysWithTheScale() {
        val store = com.shadow.life.ScalePreferences(app)
        val legacy = com.shadow.life.ScaleProfileSettings("male", "1980-03-17", "172", "a".repeat(32))
        store.save(legacy)
        val first = ProductSession("same-login", "first-person", "https://life.example.com", "{}")
        val second = first.copy(subjectId = "second-person")
        assertEquals("", store.bodyProfile(first).sex)
        assertEquals("", store.bodyProfile(second).sex)
        val profile = com.shadow.life.ScaleProfileSettings("female", "1995-05-12", "168")
        store.saveBodyProfile(first, profile)
        assertEquals(profile, store.bodyProfile(first))
        assertEquals("", store.bodyProfile(second).sex)
        store.saveS400Bindkey("b".repeat(32))
        assertEquals(profile, store.bodyProfile(first))
        assertEquals("b".repeat(32), store.s400Bindkey())
        assertEquals("male", store.current().sex)
        store.saveBodyProfile(first, com.shadow.life.ScaleProfileSettings())
        assertEquals("", store.bodyProfile(first).sex)
        assertTrue(runCatching { store.saveBodyProfile(first, profile.copy(birthDate = "9999-07-09")) }.isFailure)
    }

    @Test fun standaloneStillUsesItsExistingBodyProfileWhenTheHostOptInIsAbsent() {
        val pm = app.packageManager
        val pkg = pm.getPackageInfo(app.packageName, android.content.pm.PackageManager.GET_META_DATA)
        val metadata = requireNotNull(pkg.applicationInfo).metaData
        val setting = "com.shadow.life.ACCOUNT_SCALE_PROFILES"
        val previously = metadata.getBoolean(setting)
        try {
            metadata.remove(setting)
            shadowOf(pm).installPackage(pkg)
            val store = com.shadow.life.ScalePreferences(app)
            val legacy = com.shadow.life.ScaleProfileSettings("male", "1988-02-16", "175")
            store.save(legacy)
            val owner = ProductSession("legacy", "same", "https://life.example.com", "{}")
            assertEquals(legacy, store.bodyProfile(owner))
        } finally {
            metadata.putBoolean(setting, previously)
            shadowOf(pm).installPackage(pkg)
        }
    }

    @Test fun nativeBodyProfileFormSavesOnlyTheCurrentPersonsFields() {
        login("first")
        val owner = checkNotNull(app.sessions.active())
        fun go(label: String): SemanticsNodeInteraction {
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label))
            return compose.onNodeWithText(label)
        }
        ActivityScenario.launch(DeviceSettingsActivity::class.java).use {
            go("设置本账号档案").performClick()
            go("女").performClick()
            go("出生日期").performTextInput("1993-07-05")
            go("身高（厘米）").performTextInput("165")
            go("保存档案").performClick()
            compose.onNodeWithText("已保存本账号的体成分档案。").assertIsDisplayed()
            assertEquals("165", com.shadow.life.ScalePreferences(app).bodyProfile(owner).heightCm)
            go("编辑本账号档案").performClick()
            login("second")
            go("身高（厘米）").performTextReplacement("180")
            go("保存档案").performClick()
            compose.onNodeWithText("生活账号已变化，请在当前账号重新操作。").assertIsDisplayed()
            assertEquals("", com.shadow.life.ScalePreferences(app).bodyProfile(checkNotNull(app.sessions.active())).heightCm)
            assertEquals("165", com.shadow.life.ScalePreferences(app).bodyProfile(owner).heightCm)
        }
    }

    @Test fun previousReadingIsOnlyShownForTheMeasuringSubject() {
        val owner = login("shared-login")
        app.deviceSync.recordScale(owner.id, "53.8", "scale", 1, subjectId = "different-subject")
        runBlocking { withTimeout(5_000) { app.deviceSync.observe(owner.id).first { it.scaleLastWeight == "53.8" } } }
        ActivityScenario.launch(DeviceSettingsActivity::class.java).use {
            compose.onNodeWithText("蓝牙体脂秤").assertIsDisplayed()
            compose.onNodeWithText("上次读数  53.8 kg").assertDoesNotExist()
            app.deviceSync.recordScale(owner.id, "63.2", "scale", 2, subjectId = owner.subject)
            compose.waitUntil(5_000) { compose.onAllNodesWithText("上次读数  63.2 kg").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("上次读数  63.2 kg").assertIsDisplayed()
        }
    }

    @Test fun enqueueKeepsItsBoundBusinessSubjectAndRequiresTheOriginalSessionGeneration() = runBlocking {
        val owner = testLifeSession(app, "shared")
        val other = owner.copy(subjectId = "remapped")
        app.sessions.save(other)
        app.sessions.activate(other.accountId)
        val input = org.json.JSONObject().put("items", org.json.JSONArray())
        for (stale in listOf(owner, other.copy(generation = other.generation - 1))) {
            assertTrue(runCatching {
                app.enqueueLifeCommand(app, "life.ingest_activity", input, "cmd_test_stay_scope",
                    expectedAccountId = stale.accountId, expectedOwner = stale)
            }.exceptionOrNull() is IllegalStateException)
        }
        assertNull(app.database.commands().command("cmd_test_stay_scope"))
    }

    @Test
    @Config(instrumentedPackages = ["androidx.security.crypto", "com.shadow.life"],
        shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class, JournalTestKeys::class])
    fun onlyTheOriginalPersonCanRecoverAnEncryptedStayAndRetryUsesOneCommand() = runBlocking {
        if (!androidx.work.WorkManager.isInitialized()) androidx.work.WorkManager.initialize(app, androidx.work.Configuration.Builder().build())
        val first = testLifeSession(app, "capture")
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(
            (first.accountId + "\u0000" + first.subjectId).toByteArray()).joinToString("") { "%02x".format(it) }
        val directory = java.io.File(app.filesDir, "recording-capture/$hash").also { it.mkdirs() }
        val file = java.io.File(directory, "location-sample.pending")
        fun point(at: Long) = org.json.JSONObject().put("at", at).put("lat", 30.5).put("lon", 110.5).put("accuracy", 5.0)
        val data = org.json.JSONObject().put("source_id", "stay_subject_fixture").put("samples", 5)
            .put("start", point(1_750_000_000_000)).put("last", point(1_750_000_400_000)).put("label", "测试停留").put("time_zone", "UTC")
        val encrypted = com.shadow.life.QueueCrypto().encryptLocal(first.accountId, first.subjectId, "location_checkpoint", data.toString())
        file.writeText(encrypted)
        val other = first.copy(subjectId = "remapped")
        app.sessions.save(other)
        assertTrue(runCatching { com.shadow.life.recoverLocationCheckpoint(app, app, first) }.isFailure)
        assertTrue(file.isFile)
        com.shadow.life.recoverLocationCheckpoint(app, app, other)
        assertTrue(file.isFile)
        app.sessions.save(first)
        repeat(2) {
            file.writeText(encrypted)
            assertTrue(com.shadow.life.recoverLocationCheckpoint(app, app, first).contains("已恢复 1 份"))
            assertFalse(file.exists())
        }
        val dao = app.database.commands()
        assertEquals(1, dao.inFlight(first.accountId, first.subjectId, "life.ingest_activity"))
        assertEquals(0, dao.inFlight(other.accountId, other.subjectId, "life.ingest_activity"))
    }

    @Test fun recordingStartsOnlyAfterTheUserTapsAndAChangedAccountCannotStartCapture() {
        com.shadow.life.LifeRecordingState.status = "idle"
        com.shadow.life.LifeRecordingState.accountId = null
        val owner = login("first")
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val intent = Intent(app, DeviceSettingsActivity::class.java)
        ActivityScenario.launch<DeviceSettingsActivity>(intent).use {
            val button = hasText("开始录音")
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(button)
            assertNull(shadowOf(app).nextStartedService)
            compose.onNode(button).assertIsEnabled().performClick()
            val started = requireNotNull(shadowOf(app).nextStartedService)
            assertEquals(ComponentName(app, LifeRecordingService::class.java), started.component)
            assertEquals(owner.id, started.getStringExtra(ScaleScanService.EXTRA_ACCOUNT_ID))
            assertEquals(owner.generation, started.getLongExtra("account_generation", -1))
            login("second")
            compose.onNode(button).assertIsEnabled().performClick()
            assertNull(shadowOf(app).nextStartedService)
            compose.onNodeWithText("生活账号已变化，请在当前账号重新操作。").assertIsDisplayed()
        }
    }
}
