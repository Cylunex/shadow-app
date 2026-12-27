package com.shadow.life

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class SyncReceiptRecoveryTest {
  @Test fun `journal validation retains only known fields and bounded indices`() {
    val body = """{"fields":["input.items.3.quantity"],"message":"private values"}"""
    assertEquals("validation:quantity:3", journalHttpIssue(422, "validation", body))
    assertEquals("validation:quantity", journalHttpIssue(422, "validation", body.replace(".3.", ".1000.")))
    assertEquals("validation", journalHttpIssue(422, "validation", body.replace("quantity", "arbitrary")))
    assertEquals("conflict", journalHttpIssue(409, "conflict", body))
  }

  private val command = PendingCommand("cmd_samsung_fixture", "account", "subject", "health.ingest_raw", "encrypted", encryptionVersion = 1)
  private val receipt = """
    {"protocol":"shadow.execution-result","status":"committed","command_id":"cmd_samsung_fixture","capability":"health.ingest_raw","execution_id":"exec_fixture"}
  """.trimIndent()

  @Test fun `only a matching committed receipt resolves a command`() {
    assertEquals(ReceiptLookup.Verified(receipt), classifyReceiptLookup(200, receipt, command))
    assertEquals(ReceiptLookup.Deferred, classifyReceiptLookup(200, receipt.replace("cmd_samsung_fixture", "cmd_other"), command))
    assertEquals(ReceiptLookup.Deferred, classifyReceiptLookup(200, receipt.replace("health.ingest_raw", "money.record"), command))
    for (invalid in listOf("null", "42", "{}", "\"\"")) {
      assertEquals(ReceiptLookup.Deferred, classifyReceiptLookup(200, receipt.replace("\"exec_fixture\"", invalid), command))
    }
  }

  @Test fun `duplicate batch results require reconciliation without dropping unrelated receipts`() {
    val response = JSONObject("""{"items":[
      {"command_id":"a","http_status":200},
      {"command_id":"b","http_status":201},
      {"command_id":"a","http_status":409},
      {"command_id":"a","http_status":200}
    ]}""")
    val byId = uniqueBatchItems(response)
    assertEquals(null, byId["a"])
    assertEquals(201, byId["b"]?.getInt("http_status"))
  }

  @Test fun `only the Life not found response allows the same command to be sent`() {
    val missing = """{"protocol":"shadow.error","code":"not_found"}"""
    assertEquals(ReceiptLookup.Missing, classifyReceiptLookup(404, missing, command))
    assertEquals(ReceiptLookup.Deferred, classifyReceiptLookup(404, "<html>Not found</html>", command))
    for (code in listOf(429, 502, 503, 504)) {
      assertEquals(ReceiptLookup.Backoff, classifyReceiptLookup(code, missing, command))
    }
    assertEquals(ReceiptLookup.ReauthRequired, classifyReceiptLookup(401, "", command))
  }

  @Test fun `uploading and unknown commands are excluded from uploads until reconciled`() = runBlocking {
    val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ShadowDatabase::class.java).build()
    try {
      val dao = database.commands()
      dao.enqueue(command.copy(commandId = "new", createdAt = 1))
      dao.enqueue(command.copy(commandId = "unknown", state = "unknown", attempts = 3, createdAt = 2))
      dao.enqueue(command.copy(commandId = "interrupted", state = "uploading", createdAt = 3))
      dao.enqueue(command.copy(commandId = "paused-capture", state = "unknown", capability = "life.ingest_activity"))
      dao.enqueue(command.copy(commandId = "other-account", state = "unknown", accountId = "other"))

      assertEquals(listOf("new"), dao.readyCommands("account", "subject", false, 10).map { it.commandId })
      assertEquals(listOf("unknown", "interrupted"), dao.commandsAwaitingReceipt("account", "subject", false, 10).map { it.commandId })
      assertEquals(3, dao.commandsAwaitingReceipt("account", "subject", true, 10).size)

      dao.setCommandState("unknown", "pending")
      dao.commitCommand("interrupted", "encrypted receipt")
      val ready = dao.readyCommands("account", "subject", false, 10)
      assertEquals(listOf("new", "unknown"), ready.map { it.commandId })
      assertEquals(3, ready.last().attempts)
      assertEquals("encrypted", ready.last().body)
      assertEquals(emptyList<PendingCommand>(), dao.commandsAwaitingReceipt("account", "subject", false, 10))
    } finally {
      database.close()
    }
  }

  @Test fun `paused Health Connect uploads do not block Samsung or other writes`() = runBlocking {
    val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ShadowDatabase::class.java).build()
    try {
      val dao = database.commands()
      dao.enqueue(command.copy(commandId = "batch", capability = "health.ingest_batch", createdAt = 1))
      dao.enqueue(command.copy(commandId = "source", capability = "health.set_source_state", createdAt = 2))
      dao.enqueue(command.copy(createdAt = 3))
      dao.enqueue(command.copy(commandId = "manual", capability = "health.record_measurement", createdAt = 4))

      val samsungOnly = dao.readyCommands("account", "subject", true, 2, includeHealthConnect = false)
      assertEquals(listOf(command.commandId, "manual"), samsungOnly.map { it.commandId })
      assertEquals(listOf("batch", "source", command.commandId, "manual"),
        dao.readyCommands("account", "subject", true, 4).map { it.commandId })
    } finally {
      database.close()
    }
  }

  @Test fun `paused captures do not crowd out manual uploads or keep the worker awake`() = runBlocking {
    val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ShadowDatabase::class.java).build()
    try {
      val dao = database.commands()
      val captures = CaptureLocalSettings.commands.mapIndexed { index, capability ->
        command.copy(commandId = "capture-$index", capability = capability, createdAt = 1)
      }
      for (capture in captures) {
        dao.enqueue(capture)
        dao.enqueue(capture.copy(commandId = "unknown-${capture.commandId}", state = "unknown"))
      }
      dao.enqueue(command.copy(commandId = "manual", capability = "life.record_meal", createdAt = 2))
      assertEquals(listOf("manual"), dao.readyCommands("account", "subject", false, 1).map { it.commandId })
      dao.commitCommand("manual", "receipt")
      assertEquals(0, dao.readyCommands("account", "subject", false, 1).size)
      assertEquals(0, dao.commandsAwaitingReceipt("account", "subject", false, 1).size)
      assertEquals(captures.size, dao.readyCommands("account", "subject", true, 20).size)
      assertEquals(captures.size, dao.commandsAwaitingReceipt("account", "subject", true, 20).size)
      assertEquals(captures.size * 2, dao.localCaptures("account", "subject").size)

      val screenshot = captures.single { it.capability == "life.restore_screenshot" }
      dao.setCommandState(screenshot.commandId, "failed", "transport")
      assertEquals(QueueFailureRow("capture", "transport", 1), dao.observeFailures("account", "subject").first().single())
      dao.commitCommand(screenshot.commandId, "receipt")
      assertEquals(1, dao.pruneCommittedCaptures("account", "subject", 3))
      assertEquals("committed", dao.command("manual")?.state)
    } finally {
      database.close()
    }
  }

  @Test fun `batch recovery preserves receipts rejections and explicit retries`() = runBlocking {
    val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ShadowDatabase::class.java).build()
    try {
      val dao = database.commands()
      val ids = listOf("accepted", "rejected", "retry", "waiting", "another")
      for (id in ids) {
        dao.enqueue(command.copy(commandId = id, state = "uploading", attempts = 2,
          subjectId = if (id == "another") "other" else "subject"))
      }
      dao.commitCommand("accepted", "verified")
      dao.setCommandState("rejected", "blocked", "conflict")
      dao.setCommandState("retry", "pending")
      assertEquals(1, dao.deferUploads("account", "subject", ids))
      assertEquals(0, dao.deferUploads("account", "subject", ids))
      assertEquals(listOf("committed", "blocked", "pending", "unknown", "uploading"), ids.map { dao.command(it)?.state })
      assertEquals("verified", dao.command("accepted")?.receiptBody)
      assertEquals("conflict", dao.command("rejected")?.failureReason)
      assertEquals(2, dao.command("waiting")?.attempts)
    } finally {
      database.close()
    }
  }

  @Test fun `unsupported batch can fall back once without spending two attempts`() = runBlocking {
    val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ShadowDatabase::class.java).build()
    try {
      val dao = database.commands()
      dao.enqueue(command.copy(attempts = 6))
      val id = command.commandId
      dao.mark(id, "uploading")
      assertEquals(1, dao.restoreUnsupportedBatch("account", "subject", listOf(id)))
      assertEquals(0, dao.restoreUnsupportedBatch("account", "subject", listOf(id)))
      assertEquals(6, dao.readyCommands("account", "subject", true, 1).single().attempts)
      dao.mark(id, "uploading")
      assertEquals(7, dao.commandsAwaitingReceipt("account", "subject", true, 1).single().attempts)
    } finally {
      database.close()
    }
  }
}
