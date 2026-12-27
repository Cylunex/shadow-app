package com.shadow.app.life

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import java.io.File
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.work.Configuration
import androidx.work.WorkManager
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.life.enqueueLifeCommand
import com.shadow.life.DeviceSyncStatus
import org.json.JSONObject
import com.shadow.life.LifeRecordingService
import com.shadow.life.ProductSession
import com.shadow.life.ScaleScanService
import com.shadow.life.ShadowApp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34],
    shadows = [TestLifeEncryptedPreferences::class])
class DeviceSettingsActivityTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as ShadowApp

    @Test fun connectedSamsungResumesWithoutAuthorizationAndWaitsForFreshReadStatus() {
        val status = androidx.compose.runtime.mutableStateOf(DeviceSyncStatus(samsungConnected = true,
            samsungMessage = "上次已完成", samsungUpdatedAt = 1, samsungLastUploadedAt = 60_000))
        val requests = mutableListOf<Boolean>()
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { com.shadow.app.BotTheme {
                SamsungHealthSection(status.value) { resume -> requests.add(resume) }
            } } }
            compose.onNodeWithText("立即同步").performClick()
            assertEquals(listOf(true), requests)
            compose.onNodeWithText("立即同步").assertIsNotEnabled()
            compose.onNodeWithText("上次已完成").assertDoesNotExist()
            compose.runOnIdle { status.value = status.value.copy(samsungUpdatedAt = 2, samsungLastReadAt = 180_000,
                samsungMessage = "本次已完成") }
            compose.onNodeWithText("立即同步").assertIsEnabled()
            compose.onNodeWithText("本次已完成").assertExists()
            compose.onNodeWithText("最近读取  ${com.shadow.app.time(180_000)}").assertExists()
            compose.onNodeWithText("最近上传  ${com.shadow.app.time(60_000)}").assertExists()
        }
    }

    @Test fun sourceProgressShowsReadableStateWithoutExposingTheOpaqueCursor() {
        val json = org.json.JSONObject("""{"items":[{"id":"hc","source_type":"health_connect","instance_key":"手机","permission_state":"granted","sync_epoch":3,"fingerprint":"sensitive fingerprint","cursors":[{"device_id":"手表","record_type":"步数","cursor":"sensitive cursor","state":"active","sync_epoch":3,"updated_at":"2026-12-01T00:02:00Z"}]}]}""")
        val source = deviceSources(json, java.time.ZoneOffset.UTC).single()
        assertEquals("Health Connect · 手机", source.title)
        assertEquals("已授权 · 第 3 轮", source.state)
        assertEquals(DeviceCheckpoint("步数","手表","有效","已有同步位置",3,"2026-12-01 00:02"), source.checkpoints.single())
        assertFalse(source.toString().contains("sensitive"))
    }

    @Test fun pauseAndResumeRequireTheSameRunningRecordingAndGeneration() {
        val owner = login("recorder")
        com.shadow.life.LifeRecordingState.apply {
            accountId = owner.id; subjectId = owner.subject; generation = owner.generation; status = "recording"
        }
        try {
            changeRecordingPause(app, owner, true)
            assertEquals("pause", shadowOf(app).nextStartedService.action)
            assertThrows(IllegalStateException::class.java) { changeRecordingPause(app, owner, false) }
            com.shadow.life.LifeRecordingState.status = "paused"
            changeRecordingPause(app, owner, false)
            assertEquals("resume", shadowOf(app).nextStartedService.action)
            val fresh = login("recorder")
            assertFalse(fresh.hasRecording())
            assertThrows(IllegalStateException::class.java) { changeRecordingPause(app, owner, false) }
            assertThrows(IllegalStateException::class.java) { changeRecordingPause(app, fresh, false) }
            assertNull(shadowOf(app).nextStartedService)
        } finally { com.shadow.life.LifeRecordingState.status = "idle" }
    }

    @Test fun healthQueueReportsOnlyTheCurrentSubjectsLatestDataBatchAndCountsEachState() = runBlocking<Unit> {
        val owner = testLifeSession(app, "health_queue")
        val dao = app.database.commands()
        suspend fun status() = withTimeout(5_000) { app.queue.observeStatus(owner).first() }
        assertEquals(com.shadow.life.QueueSummary(0, 0, 0, 0, 0), status())
        suspend fun command(id: String, state: String, at: Long, capability: String = "health.ingest_batch",
            subject: String = owner.subjectId, account: String = owner.accountId) {
            dao.enqueue(com.shadow.life.PendingCommand(id, account, subject, capability, "body", state, createdAt = at))
        }
        command("cmd_hc_a", "failed", 100)
        command("cmd_hc_b", "unknown", 100)
        command("cmd_hc_state_c", "committed", 200, "health.set_source_state")
        command("cmd_hc_foreign", "pending", 300, subject = "other")
        command("cmd_hc_other", "pending", 300, account = "other")
        command("cmd_scale_first", "committed", 120, "health.ingest_raw")
        command("cmdXscaleXsimilar", "pending", 130, "fixture")
        command("cmd_samsung_one", "uploading", 140, "health.ingest_raw")
        for (state in listOf("committed", "unknown", "blocked", "pending")) {
            dao.enqueueAttachment(com.shadow.life.PendingAttachment("file_$state", owner.accountId, owner.subjectId,
                "attachment_$state", "fixture", "image/png", state))
        }
        val summary = status()
        assertEquals(listOf(2, 2, 2, 3, 2), listOf(summary.waiting, summary.reconciling, summary.failed,
            summary.completed, summary.attachments))
        assertEquals("reconciling", summary.latestHealthConnectState)
        assertEquals(100L, summary.latestHealthConnectAt)
        assertEquals("committed", summary.latestScaleState)
        assertEquals(120L, summary.latestScaleAt)
        assertEquals("pending", summary.latestSamsungState)
        val lines = summary.healthSubmissions()
        assertTrue(lines.first().endsWith("服务端已接收"))
        assertTrue(lines.last().startsWith("Health Connect · "))
        assertTrue(lines.last().endsWith("核对中"))
        assertEquals("步数", syncLabel("steps_interval"))
    }

    @Test fun deviceQueueRequiresConfirmationAndKeepsTheOpenFormsReceipt() {
        if (!WorkManager.isInitialized()) WorkManager.initialize(app, Configuration.Builder().build())
        val owner = testLifeSession(app, "confirm_queue")
        val dao = app.database.commands()
        for (id in listOf("working_form", "finished_form")) runBlocking {
            dao.enqueue(com.shadow.life.PendingCommand(id, owner.accountId, owner.subjectId, "fixture", "body", "failed"))
        }
        val store = AndroidLifeJournalStore(app)
        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            store.submission(owner, "working_form").collect {}
        }
        try {
            runBlocking { withTimeout(5_000) {
                while (!LifeQueueReceipts.duringCleanup { "working_form" in it }) kotlinx.coroutines.delay(5)
            } }
            ActivityScenario.launch(DeviceSettingsActivity::class.java).use {
                compose.onNodeWithText("同步状态与离线队列").performClick()
                compose.waitUntil(6_000) { compose.onAllNodesWithText("清理已结束记录").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("清理已结束记录").performClick()
                compose.onNodeWithText("取消").performClick()
                assertNotNull(runBlocking { dao.command("finished_form") })
                compose.onNodeWithText("清理已结束记录").performClick()
                compose.onNodeWithText("确认清理").performClick()
                compose.waitUntil(6_000) { compose.onAllNodesWithText("已清理 1 项本机记录。").fetchSemanticsNodes().isNotEmpty() }
                assertNull(runBlocking { dao.command("finished_form") })
                assertNotNull(runBlocking { dao.command("working_form") })
                compose.runOnIdle { login("next_device_owner") }
                compose.waitUntil(6_000) { compose.onAllNodesWithText("本机队列").fetchSemanticsNodes().isEmpty() }
                compose.onNodeWithText("已清理 1 项本机记录。").assertDoesNotExist()
            }
        } finally { job.cancel() }
    }

    @Test fun terminalCleanupKeepsActiveJobsOtherSubjectsAndFilesStillInUse() = runBlocking {
        val owner = testLifeSession(app, "queue")
        val dao = app.database.commands()
        suspend fun command(id: String, state: String, subject: String = owner.subjectId) {
            dao.enqueue(com.shadow.life.PendingCommand(id, owner.accountId, subject, "fixture", "body", state, encryptionVersion = 1))
        }
        command("done", "committed")
        command("photo", "committed")
        command("cursor", "blocked")
        command("waiting", "pending")
        command("foreign", "failed", "someone_else")
        command("check", "committed")
        dao.saveHealthRound(com.shadow.life.HealthSyncRoundRow(owner.accountId, owner.subjectId,
            com.shadow.life.HealthRoundState("fixture", waitingCommandId = "cursor")))
        val shared = java.io.File.createTempFile("attachment", ".enc", app.cacheDir).apply { writeText("test") }
        suspend fun attachment(id: String, cmd: String, state: String) {
            dao.enqueueAttachment(com.shadow.life.PendingAttachment(id, owner.accountId, owner.subjectId, cmd, shared.path, "image/png", state))
        }
        attachment("queuedFile", "check", "pending")
        attachment("failedFile", "failedFileCmd", "failed")
        assertEquals(2, app.queue.clearTerminal(owner, setOf("photo")) { app.checkLifeAccount(owner) })
        assertNull(dao.command("done"))
        for (id in listOf("photo", "cursor", "waiting", "foreign", "check")) assertNotNull(dao.command(id))
        assertNotNull(dao.attachment("queuedFile"))
        assertNull(dao.attachment("failedFile"))
        assertTrue(shared.exists())
        assertEquals(1, app.queue.retry(owner) { app.checkLifeAccount(owner) })
        assertEquals("unknown", dao.command("cursor")?.state)
        assertEquals("failed", dao.command("foreign")?.state)
    }

    @Test fun nearbyPermissionsFollowAndroidVersionAndApproximateLocationCanStartAStay() {
        assertFalse(DeviceCapture.Scale.allowed { it == Manifest.permission.BLUETOOTH_SCAN })
        assertTrue(DeviceCapture.Scale.allowed { it in setOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT) })
        assertTrue(DeviceCapture.Location.allowed { it == Manifest.permission.ACCESS_COARSE_LOCATION })
        assertFalse(DeviceCapture.Recording.allowed { it == Manifest.permission.ACCESS_COARSE_LOCATION })
    }

    @Test @Config(sdk = [30])
    fun android11ScaleUsesFineLocationWithoutBluetoothRuntimePermissions() {
        assertEquals(listOf(Manifest.permission.ACCESS_FINE_LOCATION), DeviceCapture.Scale.permissions())
        assertTrue(DeviceCapture.Scale.allowed { it == Manifest.permission.ACCESS_FINE_LOCATION })
        assertFalse(DeviceCapture.Scale.allowed { it == Manifest.permission.ACCESS_COARSE_LOCATION })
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

    @Test fun healthConnectUploadTimeRequiresTheSameSubjectAndAReceipt() {
        val owner = DeviceOwner("one", 1, "current")
        val status = DeviceSyncStatus(healthConnectSubject = owner.subject, healthConnectUploadedAt = 1234L)
        assertEquals(1234L, status.healthUploadFor(owner))
        assertNull(status.healthUploadFor(owner.copy(subject = "other")))
        assertNull(status.copy(healthConnectUploadedAt = 0).healthUploadFor(owner))
    }

    @Test fun nativeBodyProfileFormSavesOnlyTheCurrentPersonsFields() {
        login("first")
        val owner = checkNotNull(app.sessions.active())
        fun go(label: String): SemanticsNodeInteraction {
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label))
            return compose.onNodeWithText(label)
        }
        ActivityScenario.launch(DeviceSettingsActivity::class.java).use { scene ->
            go("设置本账号档案").performClick()
            go("女").performClick()
            go("出生日期").performTextInput("19930229")
            go("身高（厘米）").performTextInput("165")
            go("保存档案").performClick()
            go("请输入有效的出生日期。").assertIsDisplayed()
            go("出生日期").performTextReplacement("99990705")
            go("保存档案").performClick()
            go("出生日期不能晚于今天。").assertIsDisplayed()
            go("出生日期").performTextReplacement("１９９３－０７－０５")
            go("保存档案").performClick()
            assertEquals("1993-07-05", com.shadow.life.ScalePreferences(app).bodyProfile(owner).birthDate)
            go("编辑本账号档案").performClick()
            go("出生日期").performTextReplacement("19920229")
            go("保存档案").performClick()
            assertEquals("1992-02-29", com.shadow.life.ScalePreferences(app).bodyProfile(owner).birthDate)
            compose.onNodeWithText("已保存本账号的体成分档案。").assertIsDisplayed()
            assertEquals("165", com.shadow.life.ScalePreferences(app).bodyProfile(owner).heightCm)
            go("编辑本账号档案").performClick()
            go("身高（厘米）").performTextReplacement("300")
            go("身高应在 50 至 250 厘米之间。").assertIsDisplayed()
            go("保存档案").assertIsNotEnabled()
            go("身高（厘米）").performTextReplacement("180")
            scene.recreate()
            go("身高（厘米）").assertTextContains("180")
            login("second")
            compose.waitUntil(5000) { compose.onAllNodesWithText("身高（厘米）").fetchSemanticsNodes().isEmpty() }
            go("设置本账号档案").assertIsDisplayed()
            assertEquals("", com.shadow.life.ScalePreferences(app).bodyProfile(checkNotNull(app.sessions.active())).heightCm)
            assertEquals("165", com.shadow.life.ScalePreferences(app).bodyProfile(owner).heightCm)
        }
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun weightPageWeighsInPlaceAndTheDevicePageShowsThePreviousReading() {
        RuntimeEnvironment.setFontScale(1.45f)
        val owner = testLifeSession(app, "measure_home").copy(apiBase = "http://127.0.0.1:1")
        app.sessions.save(owner)
        app.sessions.activate(owner.accountId)
        val appShadow = shadowOf(app)
        appShadow.grantPermissions(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        val weightPage = LifeWorkspaceActivity.intent(app, LifeWorkspacePage.Weight)
        ActivityScenario.launch<LifeWorkspaceActivity>(weightPage).use { scenario ->
            compose.waitUntil(8_000) { compose.onAllNodesWithText("称重").fetchSemanticsNodes().isNotEmpty() }
            scaleScreenshot(scenario, "life-weight-scale-shortcut")
            assertNull(appShadow.nextStartedService)
            compose.onNodeWithText("称重").performClick()
            val service = requireNotNull(appShadow.nextStartedService)
            assertEquals(ScaleScanService::class.java.name, service.component?.className)
            assertEquals(owner.subjectId, service.getStringExtra("account_subject"))
            scenario.onActivity { assertNull(shadowOf(it).nextStartedActivity) }
            app.deviceSync.updateScale(owner.accountId, "timeout", "三分钟内未收到稳定读数")
            compose.waitUntil(5_000) { compose.onAllNodesWithText("三分钟内未收到稳定读数").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("称重").assertIsEnabled()
        }
        val destination = DeviceSettingsActivity.measurementIntent(app, owner)

        val time = java.time.Instant.parse("2026-12-02T02:30:00Z").toEpochMilli()
        app.deviceSync.recordScale(owner.accountId, "63.20", "MJTZC01YM/S400", time, subjectId = owner.subjectId)
        runBlocking { withTimeout(5_000) { app.deviceSync.observe(owner.accountId).first { it.scaleLastWeight == "63.20" } } }
        ActivityScenario.launch<DeviceSettingsActivity>(destination).use { scenario ->
            val service = appShadow.nextStartedService
            assertEquals(ScaleScanService::class.java.name, service?.component?.className)
            assertEquals(owner.subjectId, service?.getStringExtra("account_subject"))
            assertEquals(owner.generation, service?.getLongExtra("account_generation", -1))
            compose.waitUntil(5_000) { compose.onAllNodesWithText("63.2 kg").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("小米体脂秤").assertIsDisplayed()
            val localTime = java.time.Instant.ofEpochMilli(time).atZone(java.time.ZoneId.systemDefault())
                .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
            compose.onNodeWithText("小米体脂秤 S400").assertIsDisplayed()
            compose.onNodeWithText("${com.shadow.app.dayLabel(time)} $localTime").assertIsDisplayed()
            compose.onNodeWithText("同步状态与离线队列").assertDoesNotExist()
            scaleScreenshot(scenario, "life-scale-measurement")
            scenario.recreate()
            compose.onNodeWithText("小米体脂秤").assertIsDisplayed()
            assertNull(appShadow.nextStartedService)
        }
    }

    @Test @Config(qualifiers = "w360dp-h760dp-mdpi",
        shadows = [TestLifeEncryptedPreferences::class, JournalTestKeys::class])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun readingDetailsOpenWithoutScanningAndFollowOnlyTheirOwnUpload() {
        val session = testLifeSession(app, "scale_details")
        val owner = DeviceOwner(session.accountId, session.generation, session.subjectId)
        val time = java.time.Instant.parse("2026-12-02T02:30:00Z").toEpochMilli()
        val payload = JSONObject("""{"observations":[{"metric_key":"weight","value":"65.20","unit":"kg"},{"metric_key":"impedance_low","value":"498","unit":"ohm"},{"metric_key":"body_fat","value":"22.10","unit":"%","autofilled":true}]}""")
        val commandId = "cmd_scale_sample"
        val input = JSONObject().put("source_type", "scale").put("record_type", "body").put("record_version", time).put("payload", payload)
        val body = JSONObject().put("protocol", "shadow.command").put("capability", "health.ingest_raw")
            .put("command_id", commandId).put("input", input).toString()
        assertNull(scaleCommandMetrics(body, commandId, time + 1))
        assertNull(scaleCommandMetrics(body, "other-command", time))
        runBlocking {
            app.queue.enqueueCommand(session, commandId, "health.ingest_raw", body)
            app.deviceSync.recordScale(owner.id, "65.20", "XMTZC05HM", time, subjectId = owner.subject, commandId = commandId)
            withTimeout(5000) { app.deviceSync.observe(owner.id).first { it.scaleLastCommandId == commandId } }
        }
        val groups = app.assets.open("life-personal-records.json").bufferedReader().use { personalGroups(it.readText()) }
        val details = lifeFeatures(groups).single { it.title == "小米体脂秤测量详情" }
        ActivityScenario.launch<DeviceSettingsActivity>(details.route(app, session, java.time.LocalDate.now())).use { screen ->
            compose.waitUntil(10000) { compose.onAllNodesWithText("498 Ω").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("小米体脂秤 2").assertIsDisplayed()
            compose.onNodeWithText("体脂率 · 估算").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("22.1 %").performScrollTo().assertIsDisplayed()
            val resistance = compose.onNodeWithText("498 Ω").getUnclippedBoundsInRoot()
            val bodyFat = compose.onNodeWithText("22.1 %").getUnclippedBoundsInRoot()
            assertEquals(resistance.top, bodyFat.top)
            assertTrue(resistance.left < bodyFat.left)
            assertNull(shadowOf(app).nextStartedService)
            scaleScreenshot(screen, "scale-body-composition")
            compose.runOnIdle { com.shadow.app.appearancePreferences(app).edit().putString("theme", "Dark").apply() }
            compose.waitForIdle()
            scaleScreenshot(screen, "scale-body-composition-dark")
            compose.runOnIdle { com.shadow.app.appearancePreferences(app).edit().putString("theme", "Light").apply() }
            runBlocking { app.database.commands().setCommandState(commandId, "committed") }
            compose.waitUntil(5000) { compose.onAllNodesWithText("已同步").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("已同步").performScrollTo().assertIsDisplayed()
            app.deviceSync.recordScale(owner.id, "60.0", "XMTZC05HM", time + 1, subjectId = owner.subject)
            compose.waitUntil(5000) { compose.onAllNodesWithText("本机没有保留这次测量的指标明细。").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("22.1 %").assertDoesNotExist()
        }
    }

    @Test fun staleMeasurementShortcutCannotStartForAReplacementAccount() {
        val owner = testLifeSession(app, "scale_old")
        val route = DeviceSettingsActivity.measurementIntent(app, owner)
        login("scale_new")
        ActivityScenario.launch<DeviceSettingsActivity>(route).use {
            compose.onNodeWithText("生活账号已变化，请从当前账号重新进入称重。").assertIsDisplayed()
            assertNull(shadowOf(app).nextStartedService)
        }
    }

    @Test fun switchingBluetoothOnIsReachableFromTheMeasurementError() {
        val owner = testLifeSession(app, "scale_bluetooth")
        val appShadow = shadowOf(app)
        appShadow.grantPermissions(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        val route = DeviceSettingsActivity.measurementIntent(app, owner)
        ActivityScenario.launch<DeviceSettingsActivity>(route).use { scenario ->
            requireNotNull(appShadow.nextStartedService)
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(4_500)
            compose.onNodeWithText("暂未收到扫描状态，可以重新开始。").assertIsDisplayed()
            app.deviceSync.updateScale(owner.accountId, "bluetooth_off", "蓝牙未开启")
            compose.waitUntil(6_000) { compose.onAllNodesWithText("打开蓝牙设置").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("暂未收到扫描状态，可以重新开始。").assertDoesNotExist()
            compose.onNodeWithText("蓝牙未开启").assertIsDisplayed()
            compose.onNodeWithText("打开蓝牙设置").performClick()
            scenario.onActivity { host ->
                assertEquals(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS, shadowOf(host).nextStartedActivity?.action)
            }
            assertNull(appShadow.nextStartedService)
        }
    }

    private fun <T : androidx.activity.ComponentActivity> scaleScreenshot(scenario: ActivityScenario<T>, filename: String) {
        val directory = System.getProperty("botScreenshots")?.let(::File) ?: return
        scenario.onActivity { host ->
            val view = host.window.decorView
            val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(image))
            directory.mkdirs()
            File(directory, "$filename.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
        }
    }

    @Test fun healthShortcutExcludesUnrelatedDevicesAndIsBoundToTheOriginalAccount() {
        val session = testLifeSession(app, "health-owner")
        val intent = DeviceSettingsActivity.healthSyncIntent(app, session)
        ActivityScenario.launch<DeviceSettingsActivity>(intent).use {
            compose.onNodeWithText("健康同步").assertIsDisplayed()
            compose.onNodeWithText("同步状态与离线队列").assertIsDisplayed()
            compose.onNodeWithText("蓝牙体脂秤").assertDoesNotExist()
        }
        testLifeSession(app, "new-owner")
        ActivityScenario.launch<DeviceSettingsActivity>(intent).use {
            compose.onNodeWithText("生活账号已变化，请从当前账号重新进入健康同步。").assertIsDisplayed()
            compose.onNodeWithText("同步状态与离线队列").assertDoesNotExist()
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
    @Config(shadows = [TestLifeEncryptedPreferences::class, JournalTestKeys::class])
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

    @Test fun pairingKeyValidatesBeforeSavingAndDefaultsToHidden() {
        login("key-input")
        ActivityScenario.launch(DeviceSettingsActivity::class.java).use {
            val list = compose.onNode(hasScrollToIndexAction())
            list.performScrollToNode(hasText("设置 S400 配对密钥"))
            compose.onNodeWithText("设置 S400 配对密钥").performClick()
            list.performScrollToNode(hasText("保存密钥"))
            val input = compose.onNodeWithText("S400 配对密钥")
            input.performTextReplacement("Z".repeat(32))
            compose.onNodeWithText("保存密钥").assertIsNotEnabled()
            input.performTextReplacement("A".repeat(32))
            compose.onNodeWithText("32 / 32").assertExists()
            compose.onNodeWithText("保存密钥").assertIsEnabled()
            compose.onNodeWithText("显示").performClick()
            compose.onNodeWithText("隐藏").performClick()
            compose.onNodeWithText("显示").assertExists()
        }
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
            val oldClick = checkNotNull(compose.onNode(button).fetchSemanticsNode()
                .config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action)
            compose.runOnIdle {
                login("second")
                oldClick()
            }
            compose.waitUntil(5000) {
                compose.onAllNodesWithText("生活账号已变化，请在当前账号重新操作。").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("生活账号已变化，请在当前账号重新操作。").assertIsDisplayed()
            assertNull(shadowOf(app).nextStartedService)
        }
    }
}
