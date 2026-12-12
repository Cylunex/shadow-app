package com.shadow.app

import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SecureStateStoreTest {
    @Test fun readsLegacyFilesAndRejectsDamagedData() {
        val key = KeyGenerator.getInstance("AES").generateKey()
        for (plain in listOf(byteArrayOf(), "旧草稿".toByteArray(), ByteArray(256 * 1024) { it.toByte() })) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val stored = cipher.iv + cipher.doFinal(plain)
            assertArrayEquals(plain, decryptStoredBytes(stored, key))
            stored[stored.lastIndex] = (stored.last().toInt() xor 1).toByte()
            assertThrows(AEADBadTagException::class.java) { decryptStoredBytes(stored, key) }
        }
    }
}
