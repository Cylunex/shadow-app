package com.shadow.life

import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.app.usage.UsageEvents
import android.content.Context
import android.os.Process
import java.time.LocalDate
import java.time.ZoneId
import java.time.Instant
import org.json.JSONObject

internal fun usageCaptureGranted(context: Context): Boolean = context.getSystemService(AppOpsManager::class.java)
    .unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED

private const val USAGE_DAY_MILLIS = 86_400_000L

internal fun readUsage(context: Context, date: LocalDate): List<JSONObject> {
  val zone = ZoneId.systemDefault()
  val from = date.atStartOfDay(zone).toInstant().toEpochMilli()
  val until = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
  val observedUntil = minOf(System.currentTimeMillis(), until + USAGE_DAY_MILLIS)
  return observedUsage(context, from, observedUntil)
    .asSequence()
    .filter { it.start < until }
    .map { it.copy(end = minOf(it.end, until)) }
    .usageRows(zone, context::usageCategory)
    .toList()
}

internal fun observedUsage(context: Context, from: Long, observedUntil: Long, closedSince: Long = from): List<AppUsageInterval> {
  check(usageCaptureGranted(context)){"请先授予应用使用情况访问权限"}
  if (observedUntil <= from) return emptyList()
  val manager=context.getSystemService(UsageStatsManager::class.java)
  val source=manager.queryEvents(from-USAGE_DAY_MILLIS, observedUntil)?:error("设备尚未解锁，使用事件不可读取")
  val events=mutableListOf<AppUsageEvent>();val event=UsageEvents.Event()
  while(source.hasNextEvent()){source.getNextEvent(event);when(event.eventType){
    UsageEvents.Event.ACTIVITY_RESUMED,UsageEvents.Event.ACTIVITY_PAUSED->events+=AppUsageEvent(
      event.timeStamp,event.packageName.orEmpty(),resumed=event.eventType==UsageEvents.Event.ACTIVITY_RESUMED,activity=event.className)
    UsageEvents.Event.SCREEN_NON_INTERACTIVE,UsageEvents.Event.DEVICE_SHUTDOWN->events+=AppUsageEvent(event.timeStamp,"",screenOff=true)
  }}
  return appUsageIntervals(events,from,observedUntil,closedSince)
}

internal fun Context.usageCategory(packageName: String): String = runCatching {
    when (packageManager.getApplicationInfo(packageName, 0).category) {
      android.content.pm.ApplicationInfo.CATEGORY_PRODUCTIVITY -> "productivity"
      android.content.pm.ApplicationInfo.CATEGORY_NEWS -> "news"
      android.content.pm.ApplicationInfo.CATEGORY_SOCIAL -> "social"
      android.content.pm.ApplicationInfo.CATEGORY_AUDIO -> "audio"
      android.content.pm.ApplicationInfo.CATEGORY_VIDEO -> "video"
      android.content.pm.ApplicationInfo.CATEGORY_GAME -> "game"
      android.content.pm.ApplicationInfo.CATEGORY_MAPS -> "maps"
      else -> "unknown"
    }
}.getOrDefault("unknown")

// A capture can span many batches. Reuse package lookups only for this pass.
internal fun Sequence<AppUsageInterval>.usageRows(zone: ZoneId, lookup: (String) -> String): Sequence<JSONObject> {
  val categories = mutableMapOf<String, String>()
  return map { interval ->
    val category = categories.getOrPut(interval.packageName) { lookup(interval.packageName) }
    interval.usageJson(zone, category)
  }
}

private fun AppUsageInterval.usageJson(zone: ZoneId, category: String): JSONObject {
  val hash = sha256Hex("$packageName:$start:$end")
  return JSONObject().put("app_category", category).put("source_id", "usage_$hash").put("kind", "app_usage")
    .put("title", packageName.take(200)).put("app_package", packageName)
    .put("started_at", Instant.ofEpochMilli(start).toString()).put("ended_at", Instant.ofEpochMilli(end).toString())
    .put("time_zone", zone.id)
}
