package com.shadow.app

import android.content.Context
import com.shadow.bot.Attachment
import com.shadow.bot.AttachmentSource
import com.shadow.bot.MessageContextPage
import com.shadow.bot.MessageRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.security.MessageDigest
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/** Callers can write only after the empty file no longer has a directory entry. */
internal fun openAnonymousPreview(path: File): RandomAccessFile {
    var file: RandomAccessFile? = null
    try {
        file = RandomAccessFile(path, "rw")
        check(path.delete()) { "无法创建预览临时文件。" }
        return file
    } catch (failure: Exception) {
        file?.close()
        path.delete()
        throw failure
    }
}

internal data class MessageContextIdentity(val generation: String, val epoch: Long, val anchor: MessageRef)

internal val MessageContextPage.identity get() = MessageContextIdentity(generation, epoch, anchor)

internal data class PreviewSource(val entry: String, val context: MessageContextIdentity? = null) {
    fun visible(state: ScreenState, attachment: Attachment): Boolean {
        val origin = if (state.destination == Destination.AttachmentPreview) state.attachmentOrigin else state.destination
        if (context == null) {
            if (origin != Destination.Chat) return false
        } else if (origin != Destination.MessageContext || state.bot.messageContext?.identity != context) return false
        return visibleAttachment(state, attachment, entry)
    }
}

class AttachmentPreviewData private constructor(
    val attachment: Attachment, private val file: RandomAccessFile, internal val source: PreviewSource,
) : AutoCloseable {
    // A document picker can survive rotation, but must never export a replacement preview.
    internal val saveKey = java.util.UUID.randomUUID().toString()
    private var closed = false
    private var readers = 0

    // A save that already owns a reader may finish after the preview screen closes.
    @Synchronized internal fun input(): InputStream {
        check(!closed)
        readers++
        return Reader()
    }

    private inner class Reader : InputStream() {
        private var position = 0L
        private val single = ByteArray(1)
        private var released = false
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            check(!released)
            if (length == 0) return 0
            val n = file.channel.read(ByteBuffer.wrap(buffer, offset, length), position)
            if (n > 0) position += n
            return n
        }
        override fun read(): Int = if (read(single) < 0) -1 else single[0].toInt() and 255
        override fun close() = synchronized(this@AttachmentPreviewData) {
            if (!released) {
                released = true
                readers--
                if (readers == 0 && closed) file.close()
            }
        }
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        if (readers == 0) file.close()
    }

    internal fun canExport(state: ScreenState): Boolean =
        !state.connecting && source.visible(state, attachment) &&
            (state.destination != Destination.AttachmentPreview || state.attachmentPreview === this)

    companion object {
        internal suspend fun receive(
            context: Context, attachment: Attachment, source: PreviewSource,
            local: AttachmentSource? = null, copy: suspend (OutputStream) -> Unit,
        ): AttachmentPreviewData {
            val path = File.createTempFile("bot-preview-", ".tmp", context.cacheDir)
            val file = openAnonymousPreview(path)
            try {
                val output = java.nio.channels.Channels.newOutputStream(file.channel)
                if (local == null || !local.copyVerified(attachment, output)) {
                    currentCoroutineContext().ensureActive()
                    if (local != null) {
                        file.setLength(0)
                        file.seek(0)
                    }
                    copy(output)
                }
                check(file.length() == attachment.bytes)
                return AttachmentPreviewData(attachment, file, source)
            } catch (error: Throwable) { file.close(); throw error }
        }
    }
}

// An uploaded draft still owns an encrypted local file. Verify it before using it as the original.
private suspend fun AttachmentSource.copyVerified(file: Attachment, output: OutputStream): Boolean = try {
    open().use { input ->
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65536)
        var size = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            size += count
            if (size > file.bytes) return@use false
            digest.update(buffer, 0, count)
            output.write(buffer, 0, count)
        }
        size == file.bytes && digest.digest().joinToString("") { "%02x".format(it) } == file.sha256
    }
} catch (cancel: CancellationException) {
    throw cancel
} catch (_: Exception) {
    false
}
