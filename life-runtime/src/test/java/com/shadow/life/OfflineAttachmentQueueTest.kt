package com.shadow.life

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@Implements(QueueCrypto::class, isInAndroidSdk = false)
class AttachmentQueueTestKeys {
  @Implementation fun key(accountId:String):SecretKey =
    SecretKeySpec(MessageDigest.getInstance("SHA-256").digest(accountId.toByteArray()), "AES")
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], instrumentedPackages = ["com.shadow.life"],
  shadows = [AttachmentQueueTestKeys::class])
class OfflineAttachmentQueueTest {
  @get:Rule val directory = TemporaryFolder()
  private val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ShadowDatabase::class.java).build()
  private val queue = OfflineQueue(database)
  private val owner = ProductSession("account", "subject", "https://example.com", "")
  private val target get() = File(directory.root, "item.enc")
  @After fun close() = database.close()

  private suspend fun enqueue(input:InputStream, id:String = "item", command:String = "cmd_item") =
    queue.enqueueAttachment(owner, id, command, "image/jpeg", "2026-11-20", "photo", input, target)

  private suspend fun assertOriginal() {
    val row = database.commands().pendingAttachments(owner.accountId, owner.subjectId, 10).single()
    assertEquals("item", row.id)
    val bytes = ByteArrayOutputStream()
    queue.copyAttachment(row, File(row.localPath).inputStream(), bytes)
    assertEquals("original", bytes.toString("UTF-8"))
  }

  @Test fun firstImportAfterRestartClearsOnlyRecognizedStagingFiles() = runBlocking {
    val interrupted = File(directory.root, "life-stage-12345.encrypting").also { it.writeText("incomplete") }
    val other = File(directory.root, "recording.enc.encrypting").also { it.writeText("keep") }
    val folder = File(directory.root, "life-stage-12346.encrypting").also { it.mkdir() }
    val link = File(directory.root, "life-stage-12347.encrypting")
    java.nio.file.Files.createSymbolicLink(link.toPath(), other.toPath())
    assertTrue(enqueue("original".byteInputStream()) > 0L)
    assertFalse(interrupted.exists())
    assertTrue(folder.isDirectory)
    assertTrue(java.nio.file.Files.isSymbolicLink(link.toPath()))
    assertEquals("keep", other.readText())
    assertOriginal()
  }

  @Test fun concurrentRestoreKeepsFirstPublishedFileAndRemovesOnlyItsOwnTemporaryFile() = runBlocking {
    val reading = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    val slow = object : ByteArrayInputStream("duplicate".toByteArray()) {
      override fun read(buffer:ByteArray, off:Int, len:Int):Int {
        reading.complete(Unit)
        check(release.await(15, TimeUnit.SECONDS))
        return super.read(buffer, off, len)
      }
    }
    val duplicate = async(Dispatchers.IO) { enqueue(slow) }
    try {
      withTimeout(15_000) { reading.await() }
      assertTrue(enqueue("original".byteInputStream()) > 0L)
    } finally {
      release.countDown()
    }
    assertEquals(0L, duplicate.await())
    assertOriginal()
    assertEquals(listOf(target), directory.root.listFiles()!!.toList())
  }

  @Test fun conflictingPathOrCommandCannotReplaceAnotherAttachment() = runBlocking {
    assertTrue(enqueue("original".byteInputStream()) > 0L)
    assertTrue(runCatching { enqueue("other".byteInputStream(), "other", "cmd_other") }.isFailure)
    assertTrue(runCatching { enqueue("other".byteInputStream(), command = "cmd_other") }.isFailure)
    assertOriginal()
    assertEquals(listOf(target), directory.root.listFiles()!!.toList())
  }

  @Test fun restoreAfterUploadKeepsExistingCommandWithoutRecreatingAttachment() = runBlocking {
    val dao = database.commands()
    val existing = PendingCommand("cmd_item", owner.accountId, owner.subjectId, "life.restore_screenshot", "body")
    dao.enqueue(existing)
    assertEquals(0L, enqueue("duplicate".byteInputStream()))
    assertEquals(existing, dao.command(existing.commandId))
    assertNull(dao.attachment("item"))
    assertFalse(target.exists())
  }

  @Test fun completedUploadQueuesOneCommandBeforeCleaningItsFile() = runBlocking {
    val dao = database.commands()
    enqueue("original".byteInputStream())
    val upload = requireNotNull(dao.attachment("item"))
    dao.markAttachmentAttempt(upload.id, "uploading")
    val completed = requireNotNull(queue.completeAttachment(owner, upload, "assetv_one"))
    assertEquals("committed", completed.state)
    assertEquals(completed, dao.attachment(upload.id))
    assertTrue(target.exists())
    val command = requireNotNull(dao.command(upload.commandId))
    assertEquals("library.capture", command.capability)
    assertEquals(upload.createdAt, command.createdAt)
    assertTrue(queue.commandBody(command).contains("assetv_one"))
    assertNull(queue.completeAttachment(owner, upload, "assetv_two"))
    assertEquals(command, dao.command(upload.commandId))
    queue.removeCompletedAttachment(completed)
    assertFalse(target.exists())
    assertNull(dao.attachment(upload.id))
    assertEquals(command, dao.command(upload.commandId))
  }

  @Test fun conflictingCommandCannotConsumeAnUploadedFile() = runBlocking {
    val dao = database.commands()
    enqueue("original".byteInputStream())
    val upload = requireNotNull(dao.attachment("item"))
    dao.markAttachmentAttempt(upload.id, "uploading")
    queue.enqueueCommand(owner, upload.commandId, "library.capture", "different")
    assertNull(queue.completeAttachment(owner, upload, "assetv_one"))
    assertEquals("blocked", dao.attachment(upload.id)?.state)
    assertEquals("conflict", dao.attachment(upload.id)?.failureReason)
    assertTrue(target.exists())
    assertEquals("different", queue.commandBody(requireNotNull(dao.command(upload.commandId))))
  }

  @Test fun staleUploadCompletionCannotConsumeAnotherAttempt() = runBlocking {
    val dao = database.commands()
    enqueue("original".byteInputStream())
    val upload = requireNotNull(dao.attachment("item"))
    dao.markAttachmentAttempt(upload.id, "uploading")
    dao.markAttachmentAttempt(upload.id, "uploading")
    assertNull(queue.completeAttachment(owner, upload, "assetv_one"))
    assertNull(dao.command(upload.commandId))
    assertEquals(2, dao.attachment(upload.id)?.attempts)
    assertOriginal()
  }

  @Test fun batchRollbackRemovesOnlyFilesPublishedByThatBatch() = runBlocking {
    assertTrue(enqueue("original".byteInputStream()) > 0L)
    fun capture(id:String) = CaptureAttachment(id, id.toByteArray(), File(directory.root, "$id.enc"), "2026-11-20", "photo", "")
    val fresh = capture("fresh")
    val untouched = capture("untouched").also { it.file.writeText("keep") }
    val batch = listOf(fresh, capture("item"), untouched)
    assertTrue(runCatching { queue.enqueueAttachmentBatch(owner, batch) {} }.isFailure)
    assertNull(database.commands().attachment(fresh.id))
    assertFalse(fresh.file.exists())
    assertEquals("keep", untouched.file.readText())
    assertOriginal()
  }
}
