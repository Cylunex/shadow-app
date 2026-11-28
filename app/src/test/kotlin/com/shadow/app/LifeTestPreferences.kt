package com.shadow.app

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import org.robolectric.annotation.ClassName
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
