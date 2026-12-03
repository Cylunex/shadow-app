package com.shadow.life

import android.os.Handler
import java.time.Instant
import java.time.ZoneId

internal data class ScaleMeasurement(
  val key: String, val address: String, val frame: XiaomiScaleFrame, val broadcastIds: Set<String>,
  val instant: Instant, val zone: ZoneId,
)

internal fun Set<String>.withBroadcast(id: String): Set<String> = (this + id).toList().takeLast(32).toSet()

/** Joins fragments from one scale and scale profile, retaining the first weight's record identity. */
internal class S400ReadingWindow(
  handler: Handler, private val waitMs: Long,
  private val measurement: (String, XiaomiScaleFrame, String) -> ScaleMeasurement,
  onReady: (ScaleMeasurement, String) -> Unit,
  private val onWeight: (ScaleMeasurement) -> Unit,
) {
  private data class Fragment(val value: Double, val broadcast: String, val sequence: Int, val receivedAt: Long, val deviceStamp: Long?)
  private val earlyHigh = mutableMapOf<String, Fragment>()
  private val weights = ScaleReadingWindow(handler, waitMs, onReady)
  val hasReading get() = weights.hasReading

  fun accept(address: String, frame: XiaomiScaleFrame, broadcast: String, sequence: Int, receivedAt: Long) {
    val key = "$address|${frame.profileId}"
    earlyHigh.entries.removeAll { receivedAt - it.value.receivedAt !in 0 until waitMs }
    if (frame.reset) {
      earlyHigh.remove(key)
      weights.finish(key, "scale_reset")
      return
    }
    val previous = weights[key]
    val deviceStamp = frame.deviceTimestampSeconds
    val priorStamp = previous?.frame?.deviceTimestampSeconds
    val changedStamp = deviceStamp != null && priorStamp != null && deviceStamp != priorStamp
    val next = if (frame.weightKg != null) {
      if (previous != null && (previous.frame.weightKg != frame.weightKg || changedStamp)) {
        // An explicit scan saves one weighing; a different weight closes the first.
        weights.finish(key, "next_reading")
        return
      }
      val base = previous ?: measurement(address, frame, broadcast)
      val fragment = earlyHigh.remove(key)?.takeIf {
        // When the device clock is unavailable, only a same-packet fragment or the
        // immediate successor of the weight packet can be attributed out of order.
        if (it.deviceStamp != null && deviceStamp != null) it.deviceStamp == deviceStamp
        else it.broadcast == broadcast || it.sequence == (sequence + 1) % 256
      }
      val merged = base.frame.copy(
        impedanceLow = frame.impedanceLow ?: base.frame.impedanceLow,
        impedanceHigh = base.frame.impedanceHigh ?: fragment?.value,
        heartRate = frame.heartRate ?: base.frame.heartRate,
        deviceTimestampSeconds = deviceStamp ?: priorStamp ?: fragment?.deviceStamp,
      )
      val ids = base.broadcastIds.withBroadcast(broadcast)
      base.copy(frame = merged, broadcastIds = fragment?.let { ids.withBroadcast(it.broadcast) } ?: ids)
    } else {
      val high = frame.impedanceHigh ?: return
      if (previous == null || changedStamp) {
        earlyHigh[key] = Fragment(high, broadcast, sequence, receivedAt, deviceStamp)
        return
      }
      previous.copy(frame = previous.frame.copy(impedanceHigh = high, deviceTimestampSeconds = priorStamp ?: deviceStamp), broadcastIds = previous.broadcastIds.withBroadcast(broadcast))
    }
    val old = previous?.frame
    val gainedField = old != null && ((old.impedanceLow == null && next.frame.impedanceLow != null) ||
      (old.impedanceHigh == null && next.frame.impedanceHigh != null) || (old.heartRate == null && next.frame.heartRate != null))
    if (weights.collect(key, next, gainedField)) onWeight(next)
    if (next.frame.impedanceLow != null && next.frame.impedanceHigh != null && next.frame.heartRate != null) {
      weights.finish(key, "complete")
    }
  }

  fun finishFirst(reason: String) = weights.finishFirst(reason)

  fun clear() {
    weights.clear()
    earlyHigh.clear()
  }
}
