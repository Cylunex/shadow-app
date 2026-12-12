package com.shadow.app

import com.shadow.bot.SavedState
import com.shadow.bot.StateCodec
import java.io.File
import java.io.FilterOutputStream
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AttachmentDraftFilesTest {
    @get:Rule val folder = TemporaryFolder()
    private val files get() = AttachmentDraftFiles(folder.root)
    private fun id() = UUID.randomUUID().toString()

    @Test fun cancelOnCloseCannotPublishAfterRemoval() = runBlocking {
        val id = id()
        val upload = launch {
            val job = coroutineContext[Job]!!
            files.save(id, "copy".byteInputStream()) { staged ->
                object : FilterOutputStream(staged.outputStream()) {
                    override fun close() {
                        super.close()
                        job.cancel()
                        files.remove(id)
                    }
                }
            }
        }
        upload.join()
        assertTrue(upload.isCancelled)
        assertFalse(files.stream(id).exists())
        assertFalse(folder.root.listFiles()!!.any { it.name.startsWith("bot-import-") })
    }

    @Test fun pruneKeepsLiveImportsAndDraftsForCurrentAndParkedAccounts() = runBlocking {
        val active = id()
        val parked = id()
        val forgotten = id()
        fun state(id: String) = SavedState(attachmentDrafts = mapOf("entry" to listOf(AttachmentDraft(id))))
        val current = state(active).copy(parked = mapOf("previous" to StateCodec.encode(state(parked))))
        val abandoned = folder.newFolder("bot-import-1234")
        File(abandoned, "$forgotten.stream").writeText("partial")
        val unrelated = folder.newFolder("bot-import-other")
        files.save(active, "new".byteInputStream()) { staged ->
            assertEquals(files.stream(active).name, staged.name)
            staged.outputStream().also {
                files.prune { error("An empty directory should not need a session read") }
                assertTrue(staged.exists())
            }
        }
        assertFalse(abandoned.exists())
        assertTrue(unrelated.exists())
        val legacy = files.legacy(parked).baseFile
        legacy.writeText("legacy")
        val backup = File(legacy.path + ".bak").apply { writeText("backup") }
        files.stream(forgotten).writeText("old")
        val stranger = File(legacy.parentFile, "notes").apply { writeText("foreign") }
        files.prune { current }
        assertEquals("new", files.stream(active).readText())
        assertTrue(legacy.exists() && backup.exists() && stranger.exists())
        assertFalse(files.stream(forgotten).exists())
    }

    @Test fun failedImportLeavesPriorCopyIntactAndDoesNotPublishAnEmptyFile() {
        val id = id()
        runBlocking { files.save(id, "original".byteInputStream(), File::outputStream) }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { files.save(id, "".byteInputStream(), File::outputStream) }
        }
        assertEquals("original", files.stream(id).readText())
        assertFalse(folder.root.listFiles()!!.any { it.name.startsWith("bot-import-") })
    }
}
