package com.shadow.app

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import com.shadow.app.life.HealthDataUsageActivity
import com.shadow.app.life.LifeLibraryLink
import com.shadow.app.life.LifeReferenceActivity
import com.shadow.app.life.LifeWorkspaceActivity
import com.shadow.app.life.resolve
import com.shadow.life.LifeRecordingService
import com.shadow.app.life.LifeOriginal
import com.shadow.app.life.exportLifeOriginal
import com.shadow.app.life.readLifeApi
import com.shadow.app.life.readLifeJson
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import java.net.ServerSocket
import java.net.InetAddress
import java.net.SocketException
import kotlin.concurrent.thread
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.TokenRequest
import net.openid.appauth.TokenResponse
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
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
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], instrumentedPackages = ["androidx.security.crypto"],
    shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class])
class LifeSystemIntegrationTest {
    private val app get() = RuntimeEnvironment.getApplication()
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun mergedSystemFiltersHaveOneNativeRecipientAndOldNotificationsResolveToTheNewWorkspace() {
        val pm = app.packageManager
        fun handlers(intent: Intent) = pm.queryIntentActivities(intent.setPackage(app.packageName), 0).map { it.activityInfo.name }
        assertEquals(listOf(MainActivity::class.java.name), handlers(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)))
        for (action in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) {
            for (mime in listOf("text/plain", "image/png", "application/pdf")) {
                assertEquals(listOf(ShareDestinationActivity::class.java.name), handlers(Intent(action).setType(mime)))
            }
        }
        assertEquals(listOf(ShareDestinationActivity::class.java.name), handlers(Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")))
        val alias = pm.getActivityInfo(ComponentName(app, "com.shadow.life.MainActivity"), 0)
        assertFalse(alias.exported)
        assertEquals(LifeWorkspaceActivity::class.java.name, alias.targetActivity)
        assertFalse(pm.getActivityInfo(ComponentName(app, LifeWorkspaceActivity::class.java), 0).exported)
        assertFalse(pm.getActivityInfo(ComponentName(app, LifeShareActivity::class.java), 0).exported)
        assertEquals(listOf(HealthDataUsageActivity::class.java.name), handlers(Intent("androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE")))
        val usage = handlers(Intent("android.intent.action.VIEW_PERMISSION_USAGE").addCategory("android.intent.category.HEALTH_PERMISSIONS"))
        val health = pm.getActivityInfo(ComponentName(app, usage.single()), 0)
        assertEquals(HealthDataUsageActivity::class.java.name, health.targetActivity)
        assertEquals("android.permission.START_VIEW_PERMISSION_USAGE", health.permission)
        assertEquals(listOf(LifeReferenceActivity::class.java.name),
            handlers(Intent(Intent.ACTION_VIEW, Uri.parse("shadow://life/library/library_one?revision=1")).addCategory(Intent.CATEGORY_BROWSABLE)))
        assertEquals("android.permission.BIND_ACCESSIBILITY_SERVICE",
            pm.getServiceInfo(ComponentName(app, "com.shadow.life.LifeScreenCaptureService"), 0).permission)
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE",
            pm.getServiceInfo(ComponentName(app, "com.shadow.life.LifeScreenshotTile"), 0).permission)
        for (name in listOf("LifeLocationService", "LifeRecordingService", "ScaleScanService")) {
            assertFalse(pm.getServiceInfo(ComponentName(app, "com.shadow.life.$name"), 0).exported)
        }
        val files = pm.resolveContentProvider("${app.packageName}.results", PackageManager.GET_META_DATA)
        assertTrue(files?.grantUriPermissions == true && !files.exported)
    }

    @Test fun verifiedLinksOpenOriginalRevisionAndRejectForeignOriginsAndInvalidDates() {
        fun forward(value: String): Intent? {
            val input = Intent(Intent.ACTION_VIEW, Uri.parse(value)).putExtra("bot-entry", "untrusted")
            val activity = Robolectric.buildActivity(LifeSystemEntry::class.java, input).create().get()
            return shadowOf(activity).nextStartedActivity
        }
        val host = com.shadow.life.BuildConfig.SHADOW_APP_LINK_HOST
        val record = requireNotNull(forward("https://$host/app/library/library_a?revision=3"))
        assertEquals(ComponentName(app, LifeReferenceActivity::class.java), record.component)
        assertEquals("shadow://life/library/library_a?revision=3", record.data.toString())
        assertNull(record.extras)
        assertEquals("2026-02-28", forward("https://$host/app/day/2026-02-28")?.getStringExtra(LifeWorkspaceActivity.DATE))
        assertNull(forward("https://$host/app/day/2026-02-30"))
        assertNull(forward("https://wrong.example.com/app"))
        assertNull(forward("https://$host/app/library/library_a%2Fother"))
    }

    @Test fun investmentDiscoveryMustMatchPinnedDomainClientCallbackAndReadPermission() {
        val issuer = "https://issuer.example.com"
        val base = "https://invest.example.com"
        val client = "mobile-invest"
        val config = JSONObject().put("issuer", issuer).put("client_id", client).put("resource", base)
            .put("redirect_uri", FoliantClient.redirect).put("scope", FoliantClient.scope)
        assertEquals(client, FoliantClient.validateConfig(config, base, issuer, client, base).clientId)
        val delegated = JSONObject(config.toString()).put("fund_occurrence_scope", "portfolio.fund.occurrence.write")
        assertEquals(FoliantClient.scope + " portfolio.fund.occurrence.write",
            FoliantClient.validateConfig(delegated, base, issuer, client, base).authorizationScope)
        for ((field, value) in listOf("issuer" to base, "client_id" to "losna",
            "resource" to issuer, "redirect_uri" to "com.shadow.app:/oauth2redirect",
            "scope" to FoliantClient.scope + " trade.write", "fund_occurrence_scope" to "trade.write")) {
            assertThrows(IllegalStateException::class.java) {
                FoliantClient.validateConfig(JSONObject(config.toString()).put(field, value), base, issuer, client, base)
            }
        }
    }

    @Test fun cancellingOrReplacingABrowserAttemptPreservesTheActiveLifeSession() {
        val store = (app as ShadowApp).sessions
        val owner = com.shadow.app.life.testLifeSession(app as ShadowApp, "incumbent")
        val first = store.beginAttempt("state-one", "nonce-one")
        assertTrue(store.isCurrent(owner.generation, owner.accountId))
        val next = store.beginAttempt("state-two", "nonce-two")
        store.cancelAttempt(first)
        assertEquals(next, store.pendingAttempt())
        assertFalse(store.acceptLogin(first, owner))
        store.cancelAttempt(next)
        assertTrue(store.isCurrent(owner.generation, owner.accountId))
        assertFalse(store.acceptLogin(next, owner))
    }

    @Test fun browserLeaseRejectsWrongDomainAndLateCallbacks() {
        val lease = com.shadow.auth.BrowserLogin
        lease.invalidate(app)
        assertTrue(lease.begin(app, "life", "first"))
        assertFalse(lease.begin(app, "foliant", "second"))
        lease.finish(app, "foliant", "first")
        assertTrue(lease.owns(app, "life", "first"))
        lease.invalidate(app)
        assertTrue(lease.begin(app, "foliant", "second"))
        lease.finish(app, "life", "first")
        assertTrue(lease.owns(app, "foliant", "second"))
        assertFalse(lease.owns(app, "losna", "second"))
    }

    @Test fun webAppLinkForwardsOnlyTheWorkspaceDestination() {
        val incoming = Intent(Intent.ACTION_VIEW, Uri.parse("https://life.example.com/app"))
            .putExtra("bot-entry", "external").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val activity = Robolectric.buildActivity(LifeSystemEntry::class.java, incoming).create().get()
        val outgoing = requireNotNull(shadowOf(activity).nextStartedActivity)
        assertEquals(ComponentName(app, LifeWorkspaceActivity::class.java), outgoing.component)
        assertNull(outgoing.extras)
        assertNull(outgoing.data)
        assertEquals(0, outgoing.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    @Test
    @Config(instrumentedPackages = ["androidx.security.crypto", "com.shadow.life"],
        shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class, com.shadow.app.life.JournalTestKeys::class])
    fun recordingNotificationOpensTheShadowWorkspaceAndTargetsItsOwnService() {
        val controller = Robolectric.buildService(LifeRecordingService::class.java).create()
        val service = controller.get()
        val state = com.shadow.life.LifeRecordingState
        val owner = com.shadow.app.life.testLifeSession(app as ShadowApp, "notification_recorder")
        val component = ComponentName(app, LifeRecordingService::class.java)
        val start = Intent().setComponent(component).putExtra("account_id", owner.accountId)
            .putExtra("account_subject", owner.subjectId).putExtra("account_generation", owner.generation)
        fun actions() = requireNotNull(shadowOf(service).lastForegroundNotification).actions.map {
            shadowOf(it.actionIntent).savedIntent.also { action ->
                assertEquals(component, action.component)
                assertEquals(owner.accountId, action.getStringExtra("account_id"))
                assertEquals(owner.subjectId, action.getStringExtra("account_subject"))
                assertEquals(owner.generation, action.getLongExtra("account_generation", -1))
            }
        }
        try {
            service.onStartCommand(Intent(start).setAction("pause"), 0, 1)
            assertNull(shadowOf(service).lastForegroundNotification)
            assertNotEquals("paused", state.status)

            shadowOf(app).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
            service.onStartCommand(start, 0, 2)
            assertEquals("recording", state.status)
            val notice = requireNotNull(shadowOf(service).lastForegroundNotification)
            notice.contentIntent.send()
            assertEquals(ComponentName(app, com.shadow.app.life.DeviceSettingsActivity::class.java), shadowOf(app).nextStartedActivity.component)
            val recording = actions()
            assertEquals(listOf("pause", "stop"), recording.map { it.action })
            service.onStartCommand(recording.first(), 0, 3)
            assertEquals("paused", state.status)
            val paused = actions()
            assertEquals(listOf("resume", "stop"), paused.map { it.action })
            service.onStartCommand(paused.first(), 0, 4)
            compose.waitUntil(5000) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                state.status == "recording"
            }
            service.onStartCommand(actions().last(), 0, 5)
            compose.waitUntil(5000) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                state.status == "idle"
            }
        } finally { controller.destroy() }
    }

    @Test fun healthUseCanBeReadFromSystemSettingsWithoutSigningIn() {
        ActivityScenario.launch(HealthDataUsageActivity::class.java).use {
            compose.onNodeWithText("健康数据的使用").assertIsDisplayed()
            compose.onNodeWithText("数据去向").assertIsDisplayed()
        }
    }

    @Test fun receivedLifeShareStaysInTheNativeAccountFlowAcrossRecreation() {
        val intent = Intent(app, LifeShareActivity::class.java).setAction(Intent.ACTION_SEND)
            .setType("text/plain").putExtra(Intent.EXTRA_TEXT, "从其他应用收存的内容")
            .putExtra(EXTRA_LIFE_SHARE_BATCH, "a".repeat(32))
        ActivityScenario.launch<LifeShareActivity>(intent).use { scenario ->
            compose.waitUntil(5_000) {
                compose.onAllNodes(androidx.compose.ui.test.hasText("打开生活账号")).fetchSemanticsNodes().isNotEmpty()
            }
            scenario.recreate()
            compose.waitUntil(5_000) {
                compose.onAllNodes(androidx.compose.ui.test.hasText("打开生活账号")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("打开生活账号").assertIsDisplayed()
        }
    }

    @Test
    @Config(instrumentedPackages = ["androidx.security.crypto", "com.shadow.life"],
        shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class, com.shadow.app.life.JournalTestKeys::class])
    fun collectingSharedTextTwiceKeepsOneEncryptedCommandForTheSelectedAccount() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        if (!androidx.work.WorkManager.isInitialized()) {
            androidx.work.WorkManager.initialize(app, androidx.work.Configuration.Builder().build())
        }
        val owner = ProductSession("test|share", "subject_test", "http://127.0.0.1:1", "{}")
        app.sessions.save(owner)
        app.sessions.activate(owner.accountId)
        val batch = "b".repeat(32)
        val sharedText = "https://example.com/article\n读到这里想记下来。"
        val intent = Intent(app, LifeShareActivity::class.java).setAction(Intent.ACTION_SEND)
            .setType("text/plain").putExtra(Intent.EXTRA_TEXT, sharedText).putExtra(EXTRA_LIFE_SHARE_BATCH, batch)
        repeat(2) {
            ActivityScenario.launch<LifeShareActivity>(intent).use {
                compose.waitUntil(5_000) {
                    compose.onAllNodes(androidx.compose.ui.test.hasText("已加入生活资料同步队列。")).fetchSemanticsNodes().isNotEmpty()
                }
            }
        }
        val command = runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            requireNotNull(app.database.commands().command("cmd_android_share_${batch}_text"))
        }
        assertEquals(owner.accountId, command.accountId)
        val input = JSONObject(app.queue.commandBody(command)).getJSONObject("input")
        assertEquals("note", input.getString("item_type"))
        assertEquals(sharedText, input.getString("text"))
    }

    @Test fun signedInReadsUseLifeCredentialsAndOriginalExportVerifiesTheWholeFileBeforeWriting() {
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val address = "http://127.0.0.1:${server.localPort}"
        val authorization = AtomicReference<String>()
        val redirected = AtomicInteger()
        val downloads = AtomicInteger()
        val payload = "一条生活资料".toByteArray()
        val worker = thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (_: SocketException) { break }
                socket.use {
                    val input = it.getInputStream().bufferedReader()
                    val path = input.readLine()?.split(' ')?.getOrNull(1)
                    for (header in generateSequence { input.readLine() }.takeWhile(String::isNotEmpty)) {
                        if (header.startsWith("Authorization:", ignoreCase = true)) authorization.set(header.substringAfter(':').trim())
                    }
                    val response = when (path) {
                        "/api/redirect" -> "302 Found\r\nLocation: $address/target"
                        "/api/assets/asset_test" -> { downloads.incrementAndGet(); "200 OK" }
                        else -> { redirected.incrementAndGet(); "404 Not Found" }
                    }
                    val body = if (path == "/api/assets/asset_test") payload else byteArrayOf()
                    it.getOutputStream().apply {
                        write("HTTP/1.1 $response\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(body)
                    }
                }
            }
        }
        try {
            val app = RuntimeEnvironment.getApplication() as ShadowApp
            val config = AuthorizationServiceConfiguration(Uri.parse("$address/auth"), Uri.parse("$address/token"))
            val request = TokenRequest.Builder(config, "test-client").setGrantType("refresh_token").setRefreshToken("test-refresh").build()
            val token = TokenResponse.Builder(request).setTokenType("Bearer").setAccessToken("isolated-life-token").setAccessTokenExpiresIn(3600L).build()
            val auth = AuthState(config).apply { update(token, null) }
            val attempt = app.sessions.beginAttempt("test-state", "test-nonce")
            val owner = ProductSession("embedded-journal-test", "test-user", address, auth.jsonSerializeString(), generation = attempt.generation)
            assertTrue(app.sessions.acceptLogin(attempt, owner))
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
            val asset = LifeOriginal("asset_test", "text/plain", payload.size.toLong(), digest)
            val output = java.io.File(app.cacheDir, "export-test.txt").apply { writeText("原目标") }
            assertThrows(IllegalStateException::class.java) { runBlocking { exportLifeOriginal(app, owner, asset.copy(digest = "bad"), Uri.fromFile(output)) } }
            assertEquals("原目标", output.readText())
            val cache = com.shadow.app.life.OriginalCache()
            val before = downloads.get()
            try { runBlocking {
                cache.use(app, owner, asset) { assertEquals(payload.first().toInt() and 255, it.contents.read()) }
                exportLifeOriginal(app, owner, asset, Uri.fromFile(output), cache)
            } } finally { cache.release() }
            assertEquals(before + 1, downloads.get())
            assertArrayEquals(payload, output.readBytes())
            assertEquals("Bearer isolated-life-token", authorization.get())
            assertThrows(IllegalStateException::class.java) {
                runBlocking { readLifeApi(app, owner, "/api/redirect") { it.readLifeJson() } }
            }
            assertEquals(0, redirected.get())
            app.sessions.revoke(owner.accountId)
            assertThrows(IllegalStateException::class.java) { runBlocking { readLifeApi(app, owner, "/api/assets/asset_test") { it.read() } } }
        } finally { server.close(); worker.join(1000) }
    }

    @Test fun publicReferenceOnlyAcceptsTheBoundRecordAndItsRequestedActiveRevision() {
        fun parse(uri: String) = LifeLibraryLink.parse(Uri.parse(uri))
        assertNull(parse("shadow://life/library/../other"))
        assertNull(parse("shadow://life/library/library_one?account=other"))
        val fixed = requireNotNull(parse("shadow://life/library/library_one?revision=2"))
        val item = JSONObject().put("id", "library_one").put("state", "active").put("current_revision", 2).put("title", "收存的记录")
        val old = JSONObject().put("item_id", "library_one").put("revision", 1).put("text", "旧正文")
        val current = JSONObject().put("item_id", "library_one").put("revision", 2).put("text", "本次修订")
        val data = JSONObject().put("item", item).put("revisions", JSONArray().put(old).put(current)).put("sources", JSONArray())
        assertEquals("本次修订", fixed.resolve(data).text)
        item.put("current_revision", 3)
        assertThrows(IllegalStateException::class.java) { fixed.resolve(data) }
        item.put("current_revision", 2).put("state", "archived")
        assertThrows(IllegalStateException::class.java) { fixed.resolve(data) }
        item.put("state", "active").put("id", "library_other")
        assertThrows(IllegalStateException::class.java) { fixed.resolve(data) }
    }
}
