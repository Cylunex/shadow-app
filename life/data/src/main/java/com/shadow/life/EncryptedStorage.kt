package com.shadow.life

import android.content.Context
import android.content.SharedPreferences
import dev.spght.encryptedprefs.EncryptedFile
import dev.spght.encryptedprefs.EncryptedSharedPreferences
import dev.spght.encryptedprefs.MasterKey
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyStore

/** JetSec 1.1 storage contract. Keep names stable across upgrades and rollbacks. */
object EncryptedStorage {
    private const val MASTER_ALIAS = "_androidx_security_master_key_"
    private const val PREF_KEYS = "__androidx_security_crypto_encrypted_prefs_key_keyset__"
    private const val PREF_VALUES = "__androidx_security_crypto_encrypted_prefs_value_keyset__"
    private const val FILE_PREFS = "__androidx_security_crypto_encrypted_file_pref__"
    private const val FILE_KEY = "__androidx_security_crypto_encrypted_file_keyset__"

    private fun master(context: Context, existing: Boolean): MasterKey {
        if (existing) {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            check(store.containsAlias(MASTER_ALIAS)) { "无法访问原有存储密钥，已保留本机数据。" }
        }
        return MasterKey.Builder(context, MASTER_ALIAS).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
    }

    // Serialize the first open so another caller never observes a half-created pair of keysets.
    @Synchronized
    fun preferences(context: Context, name: String): SharedPreferences {
        val app = context.applicationContext
        val raw = app.getSharedPreferences(name, Context.MODE_PRIVATE)
        val existing = !raw.getString(PREF_KEYS, null).isNullOrEmpty() &&
            !raw.getString(PREF_VALUES, null).isNullOrEmpty()
        check(existing || raw.all.isEmpty()) { "加密设置的密钥集不完整，已保留本机数据。" }
        return EncryptedSharedPreferences.create(
            app, name, master(app, existing),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    @Synchronized
    private fun draft(context: Context, file: File, canInitialize: () -> Boolean): EncryptedFile {
        val app = context.applicationContext
        val raw = app.getSharedPreferences(FILE_PREFS, Context.MODE_PRIVATE)
        val existing = !raw.getString(FILE_KEY, null).isNullOrEmpty()
        check(existing || (raw.all.isEmpty() && canInitialize())) { "无法访问附件草稿的原密钥集，已保留原件。" }
        return EncryptedFile.Builder(app, file, master(app, existing),
            EncryptedFile.FileEncryptionScheme.AES256_GCM_HKDF_4KB)
            .setKeysetPrefName(FILE_PREFS)
            .setKeysetAlias(FILE_KEY)
            .build()
    }

    fun readDraft(context: Context, file: File): InputStream = draft(context, file) { false }.openFileInput()

    fun writeDraft(context: Context, file: File, canInitialize: () -> Boolean): OutputStream =
        draft(context, file, canInitialize).openFileOutput()
}
