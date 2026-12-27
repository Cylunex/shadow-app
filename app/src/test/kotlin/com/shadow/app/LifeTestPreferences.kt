package com.shadow.app

import android.content.Context
import android.content.SharedPreferences
import com.shadow.life.EncryptedStorage
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

// UI tests exercise the app boundary. StorageCompatibilityTest uses both real codecs.
@Implements(EncryptedStorage::class, isInAndroidSdk = false)
class TestLifeEncryptedPreferences {
    @Implementation
    fun preferences(context: Context, name: String): SharedPreferences =
        context.getSharedPreferences(name, Context.MODE_PRIVATE)
}
