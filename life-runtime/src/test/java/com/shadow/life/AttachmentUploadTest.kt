package com.shadow.life

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class AttachmentUploadTest {
    @Test fun streamedReceiptMustMatchEveryByteSent() {
        val expected = ByteArray(65_537) { it.toByte() }
        val output = ByteArrayOutputStream()
        val upload = AttachmentUpload(output) {}
        upload.write(expected[0].toInt())
        upload.write(expected, 1, expected.size - 1)
        val content = upload.finish()
        assertArrayEquals(expected, output.toByteArray())
        val receipt = JSONObject()
            .put("protocol", "shadow.asset")
            .put("asset_version_id", "version-one")
            .put("media_type", "image/jpeg")
            .put("bytes", expected.size)
            .put("sha256", MessageDigest.getInstance("SHA-256").digest(expected).toHexString())
        assertEquals("version-one", content.verifiedVersion(receipt.toString(), "image/jpeg"))
        assertNull(content.verifiedVersion(receipt.toString(), "image/png"))
        assertNull(content.verifiedVersion("invalid", "image/jpeg"))
        for ((field, value) in listOf(
            "protocol" to "shadow.error", "bytes" to expected.size - 1, "bytes" to expected.size + 0.1,
            "sha256" to "0".repeat(64), "asset_version_id" to JSONObject.NULL, "asset_version_id" to 42,
        )) {
            val invalid = JSONObject(receipt.toString()).put(field, value)
            assertNull(field, content.verifiedVersion(invalid.toString(), "image/jpeg"))
        }
    }

    @Test fun capturePermissionIsCheckedBeforeEachChunk() {
        val output = ByteArrayOutputStream()
        var paused = false
        val upload = AttachmentUpload(output) { if (paused) throw IOException("paused") }
        upload.write(byteArrayOf(1, 2))
        paused = true
        assertThrows(IOException::class.java) { upload.write(3) }
        assertThrows(IOException::class.java) { upload.write(byteArrayOf(4, 5)) }
        assertArrayEquals(byteArrayOf(1, 2), output.toByteArray())
        assertEquals(2L, upload.finish().size)
    }
}
