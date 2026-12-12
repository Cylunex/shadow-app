package com.shadow.life

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncBatchPolicyTest {
  private fun command(id:String,bodySize:Int=20)=PendingCommand(id,"account","subject","health.ingest_raw","encrypted") to "x".repeat(bodySize)

  @Test fun `deterministic client errors do not enter receipt reconciliation`() {
    listOf(400,403,409,413,415,422).forEach{assertTrue(isDeterministicCommandFailure(it))}
    listOf(401,404,429,500,503).forEach{assertFalse(isDeterministicCommandFailure(it))}
  }

  @Test fun `health commands are packed by command count`() {
    val batches=healthCommandBatches((1..25).map{command("cmd_$it")})
    assertEquals(listOf(12,12,1),batches.map{it.size})
  }

  @Test fun `health commands are packed below request byte limit`() {
    val batches=healthCommandBatches(listOf(command("cmd_1",60),command("cmd_2",60),command("cmd_3",20)),maxCommands=40,maxBytes=100)
    assertEquals(listOf(listOf("cmd_1"),listOf("cmd_2","cmd_3")),batches.map{batch->batch.map{it.first.commandId}})
  }

  @Test fun `batch byte budget includes UTF8 JSON envelope and commas`() {
    val first = command("a").first to """{"name":"运动"}"""
    val second = command("b").first to """{"id":2}"""
    val commands = listOf(first, second)
    val payload = healthBatchPayload(commands)
    assertEquals("""{"commands":[{"name":"运动"},{"id":2}]}""", payload)
    val exact = payload.toByteArray(Charsets.UTF_8).size
    assertEquals(listOf(commands), healthCommandBatches(commands, maxBytes = exact))
    assertEquals(listOf(listOf(first), listOf(second)), healthCommandBatches(commands, maxBytes = exact - 1))
    val large = command("c").first to """{"name":"${"测".repeat(50)}"}"""
    assertEquals(listOf(commands), healthCommandBatches(listOf(first, large, second), maxBytes = exact))
  }
}
