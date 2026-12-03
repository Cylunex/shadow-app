package com.shadow.life

import android.os.Handler

/** Identical advertisements leave the deadline alone. Only a newly received field can extend it. */
internal class ScaleReadingWindow<T>(
  private val handler: Handler,
  private val waitMs: Long,
  private val onReady: (T, String) -> Unit
) {
  private data class Pending<T>(var reading: T, val deadline: Runnable)
  private val pending = linkedMapOf<String, Pending<T>>()
  val hasReading get() = pending.isNotEmpty()

  operator fun get(key: String): T? = pending[key]?.reading

  fun collect(key: String, reading: T, gainedField: Boolean = false): Boolean {
    pending[key]?.let {
      it.reading = reading
      if (gainedField) {
        handler.removeCallbacks(it.deadline)
        handler.postDelayed(it.deadline, waitMs)
      }
      return false
    }
    val deadline = Runnable { finish(key, "settle_timeout") }
    pending[key] = Pending(reading, deadline)
    handler.postDelayed(deadline, waitMs)
    return true
  }

  fun finish(key: String, reason: String, complete: (T) -> T = { it }): Boolean {
    val entry = pending.remove(key) ?: return false
    handler.removeCallbacks(entry.deadline)
    onReady(complete(entry.reading), reason)
    return true
  }

  fun finishFirst(reason: String): Boolean {
    val key = pending.keys.firstOrNull() ?: return false
    return finish(key, reason)
  }

  fun clear() {
    pending.values.forEach { handler.removeCallbacks(it.deadline) }
    pending.clear()
  }
}
