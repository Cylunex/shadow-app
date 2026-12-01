package com.shadow.bot

import java.io.InputStream
import java.security.MessageDigest

class AttachmentSource(val open: () -> InputStream) {
    fun inspect(): Pair<Long, String> = open().use { input ->
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65536)
        var size = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            size += count
            require(size <= MAX_BYTES) { "单个附件不能超过 20 MiB。" }
            digest.update(buffer, 0, count)
        }
        require(size > 0) { "附件为空。" }
        size to digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object { const val MAX_BYTES = 20L * 1024 * 1024 }
}
