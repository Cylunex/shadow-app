package com.shadow.app

import android.util.AtomicFile
import com.shadow.bot.AttachmentSource
import com.shadow.bot.SavedState
import com.shadow.bot.StateCodec
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal class AttachmentDraftFiles(private val root: File) {
    private val directory = File(root, "bot-drafts")

    private companion object {
        // All store instances in this process share the directory.
        val lock = Any()
        val importing = mutableSetOf<File>()
        val draftId = Regex("[a-f0-9-]{36}")
        val stagingName = Regex("bot-import-[0-9]+")
    }

    private fun base(id: String): File {
        require(draftId.matches(id))
        return File(directory, id)
    }
    fun legacy(id: String) = AtomicFile(base(id))
    fun stream(id: String) = File(base(id).path + ".stream")

    // Called only when the shared streaming keyset is absent, after creating the directory.
    fun canInitializeStreamKey(): Boolean = directory.list()?.none { it.endsWith(".stream") } == true

    suspend fun save(id: String, input: InputStream, encrypt: (File) -> OutputStream) {
        val context = currentCoroutineContext()
        context.ensureActive()
        val target = stream(id)
        directory.mkdirs()
        // EncryptedFile binds the basename as associated data. Only change its directory.
        val dir = synchronized(lock) {
            Files.createTempDirectory(root.toPath(), "bot-import-").toFile().also { importing.add(it) }
        }
        val staged = File(dir, target.name)
        try {
            encrypt(staged).use { output ->
                val buffer = ByteArray(65536)
                var size = 0L
                while (true) {
                    val count = input.read(buffer)
                    context.ensureActive()
                    if (count < 0) break
                    size += count
                    require(size <= AttachmentSource.MAX_BYTES) { "单个附件不能超过 20 MiB。" }
                    output.write(buffer, 0, count)
                }
                require(size > 0) { "附件为空。" }
            }
            synchronized(lock) {
                // Removal cancels the upload before taking this same lock.
                context.ensureActive()
                Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            }
        } finally {
            synchronized(lock) {
                importing.remove(dir)
                staged.delete()
                dir.delete()
            }
        }
    }

    fun remove(id: String) {
        synchronized(lock) {
            legacy(id).delete()
            stream(id).delete()
        }
    }

    fun prune(read: () -> SavedState) {
        synchronized(lock) {
            for (dir in root.listFiles().orEmpty()) {
                if (!stagingName.matches(dir.name) || dir in importing || Files.isSymbolicLink(dir.toPath()) || !dir.isDirectory) continue
                for (file in dir.listFiles().orEmpty()) {
                    if (file.name.endsWith(".stream") && draftId.matches(file.name.removeSuffix(".stream"))) file.delete()
                }
                dir.delete()
            }
        }
        // Snapshot the candidates before reading the session so new drafts cannot be swept.
        val candidates = directory.listFiles()?.takeIf { it.isNotEmpty() } ?: return
        val current = read()
        val retained = mutableSetOf<String>()
        fun retain(state: SavedState) {
            for (items in state.attachmentDrafts.values) for (draft in items) retained.add(draft.id)
        }
        retain(current)
        current.parked.values.forEach { retain(StateCodec.decode(it)) }
        for (file in candidates) {
            val id = file.name.removeSuffix(".bak").removeSuffix(".new").removeSuffix(".stream")
            if (draftId.matches(id) && id !in retained) file.delete()
        }
    }
}
