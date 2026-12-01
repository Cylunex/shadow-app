package com.shadow.app

import android.content.Context
import com.shadow.bot.Attachment
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer

class AttachmentPreviewData private constructor(val attachment: Attachment, private val file: RandomAccessFile) : AutoCloseable {
    internal fun input(): InputStream = object : InputStream() {
        private var position = 0L
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            val n = file.channel.read(ByteBuffer.wrap(buffer, offset, length), position)
            if (n > 0) position += n
            return n
        }
        override fun read(): Int {
            val single = ByteArray(1)
            return if (read(single) < 0) -1 else single[0].toInt() and 255
        }
    }

    override fun close() = file.close()

    companion object {
        internal suspend fun receive(context: Context, attachment: Attachment, copy: suspend (OutputStream) -> Unit): AttachmentPreviewData {
            val path = File.createTempFile("bot-preview-", ".tmp", context.cacheDir)
            val file = RandomAccessFile(path, "rw")
            try {
                check(path.delete())
                copy(java.nio.channels.Channels.newOutputStream(file.channel))
                check(file.length() == attachment.bytes)
                return AttachmentPreviewData(attachment, file)
            } catch (error: Throwable) { file.close(); throw error }
        }
    }
}
