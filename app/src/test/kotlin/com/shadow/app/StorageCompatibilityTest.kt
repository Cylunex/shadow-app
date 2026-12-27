package com.shadow.app

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import com.shadow.bot.SavedState
import com.shadow.bot.Session
import com.shadow.bot.StateCodec
import com.shadow.life.EncryptedStorage
import com.shadow.life.SessionStore
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.Security
import java.security.cert.Certificate
import java.util.Collections
import java.util.Date
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

// Use JetSec's actual writer and reader only as a test oracle, never in the APK.
@Suppress("DEPRECATION")
private class JetSec11(private val context: Context) {
    private val master = androidx.security.crypto.MasterKey.Builder(context)
        .setKeyScheme(androidx.security.crypto.MasterKey.KeyScheme.AES256_GCM).build()

    fun preferences(name: String): SharedPreferences =
        androidx.security.crypto.EncryptedSharedPreferences.create(
            context, name, master,
            androidx.security.crypto.EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            androidx.security.crypto.EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )

    fun draft(file: File) = androidx.security.crypto.EncryptedFile.Builder(
        context, file, master,
        androidx.security.crypto.EncryptedFile.FileEncryptionScheme.AES256_GCM_HKDF_4KB,
    ).build()
}

/** Only the device keystore is substituted. Both storage libraries and Tink run unmodified. */
class StorageTestKeyStore : KeyStoreSpi() {
    companion object {
        const val ALIAS = "_androidx_security_master_key_"
        val keys = mutableMapOf<String, SecretKey>()
    }

    override fun engineGetKey(alias: String, password: CharArray?) = keys[alias]
    override fun engineContainsAlias(alias: String) = alias in keys
    override fun engineIsKeyEntry(alias: String) = engineContainsAlias(alias)
    override fun engineSize() = keys.size
    override fun engineAliases() = Collections.enumeration(keys.keys)
    override fun engineGetCreationDate(alias: String) = Date(0).takeIf { engineContainsAlias(alias) }
    override fun engineLoad(stream: InputStream?, password: CharArray?) {}
    override fun engineIsCertificateEntry(alias: String) = false
    override fun engineGetCertificate(alias: String): Certificate? = null
    override fun engineGetCertificateChain(alias: String): Array<Certificate>? = null
    override fun engineGetCertificateAlias(cert: Certificate): String? = null
    override fun engineSetCertificateEntry(alias: String, cert: Certificate): Unit = error("read only")
    override fun engineDeleteEntry(alias: String): Unit = error("read only")
    override fun engineSetKeyEntry(alias: String, key: ByteArray, chain: Array<Certificate>?): Unit = error("read only")
    override fun engineSetKeyEntry(alias: String, key: Key, password: CharArray?, chain: Array<Certificate>?): Unit = error("read only")
    override fun engineStore(stream: OutputStream?, password: CharArray?): Unit = error("read only")
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StorageCompatibilityTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val provider = object : Provider("ShadowStorageTest", 1.0, "In-memory test master key") {
        init { put("KeyStore.AndroidKeyStore", StorageTestKeyStore::class.java.name) }
    }
    private val sessions = "shadow_life_sessions"
    private val draftPrefs = "__androidx_security_crypto_encrypted_file_pref__"

    private fun raw(name: String) = app.getSharedPreferences(name, Context.MODE_PRIVATE)
    private fun newKey() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Before fun setUp() {
        StorageTestKeyStore.keys[StorageTestKeyStore.ALIAS] = newKey()
        check(Security.insertProviderAt(provider, 1) == 1)
    }

    @After fun tearDown() {
        Security.removeProvider(provider.name)
        StorageTestKeyStore.keys.clear()
    }

    @Test fun existingAccountsKeepTheirIdentityAndOldVersionsCanReadNewSessions() {
        fun account(id: String) = JSONObject()
            .put("account", id).put("subject", "subject-$id").put("api", "https://example.com")
            .put("generation", 7L).put("auth_state", "synthetic-auth-$id").put("token_revision", 3L).toString()
        val legacy = JetSec11(app)
        check(legacy.preferences(sessions).edit()
            .putString("session:first", account("first")).putString("session:second", account("second"))
            .putString("active_account", "first").putLong("session_generation", 7L)
            .putString("notification_installation_id", "synthetic-installation").commit())
        val before = raw(sessions).all.toMap()
        assertFalse(before.toString().contains("synthetic-auth"))
        val store = SessionStore(app)
        val current = requireNotNull(store.active())
        assertEquals("synthetic-auth-first", current.authStateJson)
        assertEquals(3L, current.tokenRevision)
        assertEquals("synthetic-installation", store.installationId())
        assertTrue(store.isCurrent(7L, "first"))
        assertEquals("subject-second", store.load("second")?.subjectId)
        assertEquals(before, raw(sessions).all)
        assertFalse(store.saveIfCurrent(6L, current))
        assertTrue(store.saveIfCurrent(7L, current.copy(tokenRevision = 4)))
        store.activate("second")
        val rollback = legacy.preferences(sessions)
        assertEquals("second", rollback.getString("active_account", null))
        assertEquals(4L, JSONObject(rollback.getString("session:first", null)!!).getLong("token_revision"))
        store.logoutAll()
        assertNull(SessionStore(app).active())
        assertNull(rollback.getString("session:first", null))
        assertEquals(8L, rollback.getLong("session_generation", 0))
        assertEquals("synthetic-installation", rollback.getString("notification_installation_id", null))
    }

    @Test fun preferencesRoundTripAcrossVersionsWithoutRewritingKeysets() {
        val legacy = JetSec11(app)
        for (name in listOf("shadow-life-scale", "shadow-life-read-cache", "shadow-life-device-sync",
            "shadow-life-handoff-fields", "shadow-life-training-drafts", "shadow-life-ui-drafts")) {
            val old = legacy.preferences(name)
            check(old.edit().putString("label", "合成草稿").putStringSet("set", setOf("甲", "乙"))
                .putBoolean("enabled", true).putLong("epoch", 4L).putInt("index", 8).putFloat("score", 0.5f).commit())
            val before = raw(name).all.toMap()
            val current = EncryptedStorage.preferences(app, name)
            assertEquals(old.all, current.all)
            assertEquals(before, raw(name).all)
            check(current.edit().remove("index").putString("label", "更新草稿").commit())
            val rollback = legacy.preferences(name)
            assertEquals("更新草稿", rollback.getString("label", null))
            assertFalse(rollback.contains("index"))
            assertFalse(raw(name).all.toString().contains("更新草稿"))
        }
    }

    @Test fun freshStoresCanBeOpenedByThePreviousApp() = runBlocking<Unit> {
        val name = "shadow-life-ui-drafts"
        val current = EncryptedStorage.preferences(app, name)
        check(current.edit().putString("entry", "新版记录").commit())
        val id = UUID.randomUUID().toString()
        val bytes = "新版附件".toByteArray()
        SecureStateStore(app).saveDraftStream(id, bytes.inputStream())
        val legacy = JetSec11(app)
        assertEquals("新版记录", legacy.preferences(name).getString("entry", null))
        val file = AttachmentDraftFiles(app.noBackupFilesDir).stream(id)
        assertArrayEquals(bytes, legacy.draft(file).openFileInput().use { it.readBytes() })
    }

    @Test fun missingMasterOrIncompleteKeysetsNeverResetStoredData() {
        val old = JetSec11(app).preferences(sessions)
        check(old.edit().putString("marker", "fixture").commit())
        val raw = raw(sessions)
        val intact = raw.all.toMap()
        val original = requireNotNull(StorageTestKeyStore.keys.remove(StorageTestKeyStore.ALIAS))
        assertThrows(IllegalStateException::class.java) { SessionStore(app) }
        assertEquals(intact, raw.all)
        StorageTestKeyStore.keys[StorageTestKeyStore.ALIAS] = newKey()
        assertThrows(Exception::class.java) { SessionStore(app) }
        assertEquals(intact, raw.all)
        StorageTestKeyStore.keys[StorageTestKeyStore.ALIAS] = original
        assertEquals("fixture", EncryptedStorage.preferences(app, sessions).getString("marker", null))
        check(raw.edit().remove("__androidx_security_crypto_encrypted_prefs_value_keyset__").commit())
        val incomplete = raw.all.toMap()
        assertThrows(IllegalStateException::class.java) { SessionStore(app) }
        assertEquals(incomplete, raw.all)
    }

    @Test fun botSessionsPrivateFilesAndLegacyDraftsKeepTheirOriginalKeys() {
        val botAlias = "shadow-bot-session-v1"
        val botKey = newKey()
        val libraryKey = newKey()
        StorageTestKeyStore.keys[botAlias] = botKey
        StorageTestKeyStore.keys["shadow-personal-library-v1"] = libraryKey
        fun legacyBytes(key: SecretKey, text: String): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            return cipher.iv + cipher.doFinal(text.toByteArray())
        }
        val root = app.noBackupFilesDir
        val state = SavedState(session = Session("https://example.com", emptyList(), id = "synthetic"),
            drafts = mapOf("entry" to "原草稿"))
        val session = File(root, "bot-session.enc")
        val bytes = legacyBytes(botKey, StateCodec.encode(state))
        session.writeBytes(bytes)
        File(root, "personal-library.enc").writeBytes(legacyBytes(libraryKey, "原笔记"))
        val id = UUID.randomUUID().toString()
        val draft = AttachmentDraftFiles(root).legacy(id).baseFile
        draft.parentFile!!.mkdirs()
        draft.writeBytes(legacyBytes(botKey, "原附件"))
        val store = SecureStateStore(app)
        assertEquals(state, store.read())
        assertEquals("原笔记", store.readPrivate("personal-library"))
        assertEquals("原附件", store.draftSource(id).open().bufferedReader().use { it.readText() })
        StorageTestKeyStore.keys.remove(botAlias)
        assertThrows(IllegalStateException::class.java) { store.read() }
        assertThrows(IllegalStateException::class.java) { store.write(SavedState()) }
        assertArrayEquals(bytes, session.readBytes())
    }

    @Test fun encryptedDraftsRoundTripWithoutChangingTheirBasenameOrCiphertext() = runBlocking<Unit> {
        val old = JetSec11(app)
        val id = UUID.randomUUID().toString()
        val drafts = AttachmentDraftFiles(app.noBackupFilesDir)
        val file = drafts.stream(id)
        file.parentFile!!.mkdirs()
        val plain = ByteArray(32_769) { (it % 251).toByte() }
        old.draft(file).openFileOutput().use { it.write(plain) }
        val encrypted = file.readBytes()
        val keys = raw(draftPrefs).all.toMap()
        val store = SecureStateStore(app)
        assertArrayEquals(plain, store.draftSource(id).open().use { it.readBytes() })
        assertArrayEquals(encrypted, file.readBytes())
        assertFalse(encrypted.contentEquals(plain))
        val updated = plain.reversedArray()
        store.saveDraftStream(id, updated.inputStream())
        assertArrayEquals(updated, old.draft(file).openFileInput().use { it.readBytes() })
        assertEquals(keys, raw(draftPrefs).all)
        val other = UUID.randomUUID().toString()
        file.copyTo(drafts.stream(other))
        assertThrows(IOException::class.java) { store.draftSource(other).open().use { it.copyTo(OutputStream.nullOutputStream()) } }
        val intact = file.readBytes()
        check(raw(draftPrefs).edit().clear().commit())
        assertThrows(IllegalStateException::class.java) { store.draftSource(id).open().close() }
        assertThrows(IllegalStateException::class.java) {
            runBlocking { store.saveDraftStream(id, plain.inputStream()) }
        }
        assertArrayEquals(intact, file.readBytes())
        assertTrue(raw(draftPrefs).all.isEmpty())
    }
}
