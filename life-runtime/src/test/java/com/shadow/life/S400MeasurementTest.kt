package com.shadow.life

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class S400MeasurementTest {
  private val date = Instant.parse("2026-11-22T17:10:00Z")
  private val zone = ZoneId.of("Asia/Shanghai")
  private val scale = "AA:BB:CC:DD:EE:FF"
  private val low = XiaomiScaleFrame("MJTZC01YM/S400", 69.9, profileId = 1)
  private val high = low.copy(weightKg = null, impedanceHigh = 497.6)
  private val data = low.copy(impedanceLow = 543.2, heartRate = 92)
  private val finished = mutableListOf<ScaleMeasurement>()
  private val observedWeights = mutableListOf<Double?>()
  private val window = S400ReadingWindow(Handler(Looper.getMainLooper()), 12_000,
    { address, frame, id -> ScaleMeasurement("first-$id", address, frame, setOf(id), date, zone) },
    { m, _ -> finished += m }, { observedWeights += it.frame.weightKg })

  private fun receive(frame: XiaomiScaleFrame, sequence: Int, id: String, address: String = scale) =
    window.accept(address, frame, id, sequence, SystemClock.elapsedRealtime())
  private fun advance(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

  @Test fun weightThenHighWaitsForRealLowAndHeartAndEnqueuesOneCompletePayload() {
    receive(low, 7, "weight")
    advance(10)
    receive(high, 8, "high")
    advance(8)
    assertTrue(finished.isEmpty())
    receive(data, 9, "low-and-heart")
    val reading = finished.single()
    assertEquals("first-weight", reading.key)
    assertEquals(setOf("weight", "high", "low-and-heart"), reading.broadcastIds)
    assertEquals(listOf(69.9), observedWeights)
    advance(20)
    assertEquals(1, finished.size)

    val profile = XiaomiProfile("male", LocalDate.of(1990, 1, 1), 175.0)
    val payload = scaleMeasurementPayload(reading.frame, profile, reading.instant, reading.zone)
    val command = healthDeviceRecordCommand("owner", "subject", "scale", "scale-test", "device", "body",
      reading.key, date.toEpochMilli(), payload, "xiaomi-ble-2")
    val input = JSONObject(command.body).getJSONObject("input")
    assertEquals("2026-11-23", input.getJSONObject("payload").getString("occurred_on"))
    assertEquals("first-weight", input.getString("client_record_id"))
    val rows = input.getJSONObject("payload").getJSONArray("observations")
    val byMetric = (0 until rows.length()).map(rows::getJSONObject).associateBy { it.getString("metric_key") }
    assertEquals(16, byMetric.size)
    assertEquals("497.6", byMetric.getValue("impedance_high").getString("value"))
    assertEquals("543.2", byMetric.getValue("impedance_low").getString("value"))
    assertEquals("92", byMetric.getValue("heart_rate").getString("value"))
    val estimated = byMetric.filterValues { it.getBoolean("autofilled") }
    assertEquals(setOf("bmi", "body_fat", "fat_mass", "lean_mass", "muscle_mass", "muscle_rate", "body_water",
      "body_water_rate", "bone_mass", "bone_rate", "visceral_fat", "bmr"), estimated.keys)
    assertTrue(estimated.values.all { it.getString("original_field") == "xiaomi-bia-v1" })
    assertTrue(byMetric.filterKeys { it !in estimated }.values.none { it.getBoolean("autofilled") })
  }

  @Test fun adjacentHighCallbackCanArriveFirstIncludingCounterWrap() {
    receive(high, 0, "late-radio-packet")
    receive(data, 255, "weight")
    assertEquals(497.6, finished.single().frame.impedanceHigh!!, .001)
    assertEquals("first-weight", finished.single().key)
  }

  @Test fun deviceStampAssociatesDelayedPacketsAndRejectsAnAdjacentPreviousWeighing() {
    receive(high.copy(deviceTimestampSeconds = 1744250605), 34, "high")
    receive(data.copy(deviceTimestampSeconds = 1744250605), 25, "weight")
    assertEquals(497.6, finished.single().frame.impedanceHigh!!, .001)
    finished.clear()
    receive(high.copy(deviceTimestampSeconds = 1744250600), 8, "older")
    receive(data.copy(deviceTimestampSeconds = 1744250605), 7, "weight")
    receive(high.copy(deviceTimestampSeconds = 1744250606), 9, "later")
    assertTrue(window.finishFirst("scan_timeout"))
    assertNull(finished.single().frame.impedanceHigh)
    assertEquals(setOf("weight"), finished.single().broadcastIds)
  }

  @Test fun unrelatedOrExpiredHighFragmentsAndResetsCannotSupplyAMissingMetric() {
    val scenarios = listOf<() -> Unit>(
      { receive(high, 6, "previous") },
      { receive(high.copy(profileId = 2), 8, "other-profile") },
      { receive(high, 8, "other-device", "11:22:33:44:55:66") },
      { receive(high, 8, "expired"); advance(13) },
      { receive(high, 8, "before-reset"); receive(low.copy(weightKg = null, reset = true), 9, "reset") },
      { receive(high, 8, "prior-scan"); window.clear() },
    )
    for (prepare in scenarios) {
      prepare()
      receive(data, 7, "this-weight")
      assertTrue(window.finishFirst("scan_timeout"))
      assertNull(finished.single().frame.impedanceHigh)
      assertEquals(setOf("this-weight"), finished.single().broadcastIds)
      window.clear()
      finished.clear()
    }
  }

  @Test fun duplicatePacketsStillExpireAndFallbackOnlyWritesWhatWasMeasured() {
    receive(low, 1, "weight")
    advance(10)
    receive(low, 1, "weight")
    advance(2)
    assertEquals(low, finished.single().frame)
    val profile = XiaomiProfile("male", LocalDate.of(1990, 1, 1), 175.0)
    fun keys(frame: XiaomiScaleFrame, p: XiaomiProfile?): List<String> {
      val rows = scaleMeasurementPayload(frame, p, date, zone).getJSONArray("observations")
      return (0 until rows.length()).map { rows.getJSONObject(it).getString("metric_key") }
    }
    assertEquals(listOf("weight"), keys(low, profile))
    assertEquals(listOf("weight", "impedance_low", "heart_rate"), keys(data, null))
    assertEquals(listOf("weight", "impedance_high"), keys(low.copy(impedanceHigh = 497.6), profile))
  }
}
