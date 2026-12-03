package com.shadow.life

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneId

internal fun scaleDecimal(value: Double): String =
  BigDecimal.valueOf(value).setScale(6, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

internal fun scaleMeasurementPayload(frame: XiaomiScaleFrame, profile: XiaomiProfile?, instant: Instant, zone: ZoneId): JSONObject {
  val weight = requireNotNull(frame.weightKg)
  val date = instant.atZone(zone).toLocalDate()
  val rows = JSONArray()
  fun add(key: String, value: Double, unit: String, estimated: Boolean = false) {
    rows.put(JSONObject().put("metric_key", key).put("value", scaleDecimal(value)).put("unit", unit)
      .put("original_field", if (estimated) "xiaomi-bia-v1" else "${frame.model}:$key").put("autofilled", estimated))
  }
  add("weight", weight, "kg")
  frame.impedanceLow?.let { add("impedance_low", it, "ohm") }
  frame.impedanceHigh?.let { add("impedance_high", it, "ohm") }
  frame.heartRate?.let { add("heart_rate", it.toDouble(), "bpm") }
  val impedance = frame.impedanceLow
  val composition = if (impedance != null && profile != null) xiaomiBodyComposition(weight, impedance, profile, date) else null
  composition?.let {
    add("bmi", it.bmi, "kg/m²", true)
    add("body_fat", it.bodyFatPct, "%", true)
    add("fat_mass", it.fatMassKg, "kg", true)
    add("lean_mass", it.leanMassKg, "kg", true)
    add("muscle_mass", it.muscleMassKg, "kg", true)
    add("muscle_rate", it.musclePct, "%", true)
    add("body_water", it.bodyWaterKg, "kg", true)
    add("body_water_rate", it.bodyWaterPct, "%", true)
    add("bone_mass", it.boneMassKg, "kg", true)
    add("bone_rate", it.bonePct, "%", true)
    add("visceral_fat", it.visceralFatLevel, "level", true)
    add("bmr", it.bmrKcal, "kcal/day", true)
  }
  return JSONObject().put("occurred_on", date.toString()).put("occurred_at", instant.toString()).put("time_zone", zone.id)
    .put("group_kind", "measurement").put("observations", rows)
}
