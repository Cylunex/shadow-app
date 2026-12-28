package com.shadow.life

import android.content.Context
import android.os.UserManager
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.time.Instant
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

private val usageCaptureMutex = Mutex()

class ActivityCaptureWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        usageCaptureMutex.withLock { capture() }
    }

    private suspend fun capture(): Result {
        val account = inputData.getString("account") ?: return Result.failure()
        val app = applicationContext as ShadowApp
        val owner = app.activeCaptureSession()?.takeIf { it.accountId == account } ?: return Result.success()
        val scope = usageOwnerKey(owner)
        val scheduledScope = inputData.getString("scope")
        if (scheduledScope != null && scheduledScope != scope) return Result.success()
        if (!ActivityCaptureScheduler.enabled(app, account)) return Result.success()
        if (!canCapture(app, owner)) {
            val reason = when {
                !app.getSystemService(UserManager::class.java).isUserUnlocked -> "等待设备解锁"
                !usageCaptureGranted(app) -> "使用情况访问未授权"
                else -> return Result.success()
            }
            runCatching { app.captureDiagnostics.report(owner,"usage",issue=reason) }
            return Result.success()
        }

        val zone = ZoneId.systemDefault()
        val now = Instant.now()
        val today = now.atZone(zone).toLocalDate()
        val prefs = usagePreferences(app)
        val checkpoint = "usage_capture:$scope:$zone"
        val backfill = inputData.getBoolean("backfill", false)
        val since = prefs.getLong("usage_enabled_from:$scope", 0).takeIf { it > 0 } ?: Long.MIN_VALUE
        val observedUntil = prefs.getLong("$checkpoint:observed_until", 0).takeIf { it in 1..now.toEpochMilli() }
            ?.let(Instant::ofEpochMilli)
        val hadDailyCheckpoint = prefs.contains("$checkpoint:closed_day") || prefs.contains("$checkpoint:today_end")
        val recoveryStart = usageCaptureStart(today, zone, observedUntil, backfill, hadDailyCheckpoint)
        val consentDate = Instant.ofEpochMilli(since).atZone(zone).toLocalDate()
        val earliest = if (backfill) recoveryStart else maxOf(recoveryStart, consentDate.coerceAtMost(today))
        val from = earliest.atStartOfDay(zone).toInstant().toEpochMilli()
        // UsageStats excludes the previous poll's ending timestamp, so include completions at it now.
        val closedSince = observedUntil?.takeUnless { backfill }?.toEpochMilli() ?: from
        val migrate = !backfill && observedUntil == null && hadDailyCheckpoint
        val legacyClosedDay = prefs.getLong("$checkpoint:closed_day", today.minusDays(2).toEpochDay())
        val legacyTodayEnd = prefs.getString("$checkpoint:today_end", null)
            ?.takeIf { prefs.getString("$checkpoint:today_date", null) == today.toString() }
            ?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
        val diagnostic = runCatching { app.captureDiagnostics }.getOrNull()
        val dates = mutableSetOf<LocalDate>()
        var count = 0
        var queued = false
        return try {
            val rows = observedUsage(app, from, now.toEpochMilli(), closedSince)
                .asSequence()
                .flatMap { it.splitByLocalDay(zone) }
                .filter { backfill || it.start >= since }
                .filter { !migrate || couldBeMissingFromDailyCapture(it, zone, today, legacyClosedDay, legacyTodayEnd) }
                .onEach {
                    count++
                    if (backfill) dates += Instant.ofEpochMilli(it.start).atZone(zone).toLocalDate()
                }
                .usageRows(zone, app::usageCategory)
            for (batch in rows.chunked(100)) {
                if (!canCapture(app, owner) || ZoneId.systemDefault() != zone) return Result.success()
                val items = JSONArray(batch)
                val id = "$USAGE_COMMAND_PREFIX${sha256Hex(scope + items)}"
                queued = true
                app.enqueueActivities(app, items, account, expectedOwner = owner, stableCommandId = id, scheduleSync = false)
            }
            if (!backfill && canCapture(app, owner) && ZoneId.systemDefault() == zone) {
                prefs.edit().putLong("$checkpoint:observed_until", now.toEpochMilli()).apply()
            }
            diagnostic?.report(owner, "usage", count, days = dates.size.takeIf { backfill }, attempted = now.toEpochMilli())
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            diagnostic?.report(owner, "usage", issue = when {
                !usageCaptureGranted(app) -> "使用情况访问未授权"
                !app.getSystemService(UserManager::class.java).isUserUnlocked -> "等待设备解锁"
                queued -> "本轮入队未完成，等待重试"
                else -> "本轮读取未完成，等待重试"
            }, attempted = now.toEpochMilli())
            if (canCapture(app, owner)) Result.retry() else Result.success()
        } finally {
            if (queued && CaptureLocalSettings.canSync(app, app, account)) SyncScheduler.schedule(app, account)
        }
    }

    private fun canCapture(app: ShadowApp, owner: ProductSession) =
        app.activeCaptureSession().sameCaptureOwner(owner) &&
            ActivityCaptureScheduler.enabled(app, owner.accountId) && usageCaptureGranted(app) &&
            app.getSystemService(UserManager::class.java).isUserUnlocked
}

object ActivityCaptureScheduler {
    private fun key(account: String) = "activity_capture_$account"

    fun authorized(context: Context) = usageCaptureGranted(context)

    fun enabled(context: Context, account: String): Boolean {
        val prefs = usagePreferences(context)
        val owner = (context.applicationContext as ShadowApp).activeCaptureSession() ?: return false
        if (owner.accountId != account || !prefs.getBoolean(key(account), false)) return false
        val bound = prefs.getString("${key(account)}:subject", null)
        return bound == null || bound == owner.subjectId && prefs.getString("${key(account)}:server", null) == owner.apiBase
    }

    fun setEnabled(context: Context, account: String, enabled: Boolean) {
        val owner = (context.applicationContext as ShadowApp).activeCaptureSession()?.takeIf { it.accountId == account }
            ?: return
        val prefs = usagePreferences(context)
        val edit = prefs.edit().putBoolean(key(account), enabled)
            .putString("${key(account)}:subject", owner.subjectId).putString("${key(account)}:server", owner.apiBase)
        if (enabled && !enabled(context, account)) {
            // Explicit re-enabling begins a new consent period. Manual backfill is a separate action.
            edit.putLong("usage_enabled_from:${usageOwnerKey(owner)}", System.currentTimeMillis())
        }
        edit.apply()
        val manager = WorkManager.getInstance(context)
        if (!enabled) {
            manager.cancelUniqueWork(key(account))
            manager.cancelUniqueWork("${key(account)}:now")
            manager.cancelUniqueWork("${key(account)}:backfill")
            return
        }
        schedule(context, account)
    }

    fun schedule(context: Context, account: String) {
        if (!enabled(context, account)) return
        val work = PeriodicWorkRequestBuilder<ActivityCaptureWorker>(15, TimeUnit.MINUTES)
            .setInputData(workDataOf("account" to account))
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(key(account), ExistingPeriodicWorkPolicy.KEEP, work)
    }

    fun captureNow(context: Context, account: String, backfill: Boolean = false) {
        if (!enabled(context, account) || !authorized(context)) return
        val owner = (context.applicationContext as ShadowApp).activeCaptureSession()?.takeIf { it.accountId == account } ?: return
        val work = OneTimeWorkRequestBuilder<ActivityCaptureWorker>()
            .setInputData(workDataOf("account" to account, "backfill" to backfill, "scope" to usageOwnerKey(owner)))
            .build()
        val name = if (backfill) "${key(account)}:backfill" else "${key(account)}:now"
        WorkManager.getInstance(context).enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, work)
    }

    fun lastConfirmed(context: Context, owner: ProductSession) = callbackFlow {
        val prefs = usagePreferences(context)
        val key = usageReceiptKey(owner)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, changed ->
            if (changed == key) trySend(prefs.getLong(key, 0))
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        trySend(prefs.getLong(key, 0))
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()
}

internal const val USAGE_COMMAND_PREFIX = "cmd_usage_"
internal fun usagePreferences(context: Context) = context.getSharedPreferences("activity_capture", Context.MODE_PRIVATE)
internal fun usageOwnerKey(owner: ProductSession) = sha256Hex(JSONArray(listOf(owner.accountId, owner.subjectId, owner.apiBase)).toString())
internal fun usageReceiptKey(owner: ProductSession) = "usage_receipt:${usageOwnerKey(owner)}"

internal fun usageCaptureStart(today: LocalDate, zone: ZoneId, observedUntil: Instant?, backfill: Boolean,
    hadDailyCheckpoint: Boolean): LocalDate {
    val oldest = today.minusDays(6)
    if (backfill || observedUntil == null && hadDailyCheckpoint) return oldest
    return observedUntil?.minus(Duration.ofDays(1))?.atZone(zone)?.toLocalDate()?.coerceIn(oldest, today)
        ?: today.minusDays(1)
}

internal fun couldBeMissingFromDailyCapture(interval: AppUsageInterval, zone: ZoneId, today: LocalDate,
    closedDay: Long, todayEnd: Long?): Boolean {
    val day = Instant.ofEpochMilli(interval.start).atZone(zone).toLocalDate()
    // The old query stopped at midnight, before it could pair these starts with their ends.
    if (Instant.ofEpochMilli(interval.end).atZone(zone).toLocalDate() != day) return true
    return if (day == today) todayEnd == null || interval.end > todayEnd else day.toEpochDay() > closedDay
}
