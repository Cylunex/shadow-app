package com.shadow.app

import android.content.Context
import com.shadow.bot.Attachment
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

class AttachmentPreviewData private constructor(val attachment: Attachment, private val file: RandomAccessFile) : AutoCloseable {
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

    internal fun canExport(state: ScreenState, entry: String): Boolean =
        !state.connecting && !state.bot.needsLogin && state.bot.selected == entry &&
            (state.attachmentPreview === this ||
                state.destination == Destination.Chat && visibleAttachment(state, attachment, entry))

    companion object {
        internal suspend fun receive(context: Context, attachment: Attachment, copy: suspend (OutputStream) -> Unit): AttachmentPreviewData {
            val path = File.createTempFile("bot-preview-", ".tmp", context.cacheDir)
            val file = openAnonymousPreview(path)
            try {
                copy(java.nio.channels.Channels.newOutputStream(file.channel))
                check(file.length() == attachment.bytes)
                return AttachmentPreviewData(attachment, file)
            } catch (error: Throwable) { file.close(); throw error }
        }
    }
}
