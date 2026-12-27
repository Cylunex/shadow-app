package com.shadow.life

import java.io.FilterOutputStream
import java.io.OutputStream
import java.security.MessageDigest
import org.json.JSONObject

// Measure the plaintext actually sent, without a second decryption pass or buffering the file.
internal class AttachmentUpload(
    output: OutputStream,
    private val beforeWrite: () -> Unit,
) : FilterOutputStream(output) {
    private val digest = MessageDigest.getInstance("SHA-256")
    private var size = 0L

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        beforeWrite()
        out.write(bytes, offset, length)
        digest.update(bytes, offset, length)
        size += length
    }

    override fun write(value: Int) {
        beforeWrite()
        out.write(value)
        digest.update(value.toByte())
        size++
    }

    fun finish() = UploadedContent(size, digest.digest().toHexString())
}

internal data class UploadedContent(val size: Long, val sha256: String) {
    fun verifiedVersion(response: String, mediaType: String): String? {
        val asset = runCatching { JSONObject(response) }.getOrNull() ?: return null
        if (asset.opt("protocol") != "shadow.asset" || asset.opt("media_type") != mediaType ||
            asset.opt("sha256") != sha256 || asset.opt("bytes")?.toString()?.toLongOrNull() != size
        ) return null
        return (asset.opt("asset_version_id") as? String)?.takeIf { it.isNotBlank() && it != "null" }
    }
}
