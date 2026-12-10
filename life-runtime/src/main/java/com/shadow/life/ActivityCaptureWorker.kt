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
        if ((scheduledScope != null && scheduledScope != scope) || !canCapture(app, owner)) return Result.success()

        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val prefs = usagePreferences(app)
        val checkpoint = "usage_capture:$scope:$zone"
        val closedThrough = prefs.getLong("$checkpoint:closed_day", today.minusDays(2).toEpochDay())
        val backfill = inputData.getBoolean("backfill", false)
        val since = prefs.getLong("usage_enabled_from:$scope", 0).takeIf { it > 0 }?.let(Instant::ofEpochMilli)
        val recoveryStart = usageCaptureStart(today, closedThrough, backfill)
        val earliest = if (since != null && !backfill) maxOf(recoveryStart, since.atZone(zone).toLocalDate().coerceAtMost(today)) else recoveryStart
        val previousEnd = prefs.getString("$checkpoint:today_end", null)?.let(Instant::parse)
            ?.takeIf { prefs.getString("$checkpoint:today_date", null) == today.toString() }
        var queued = false
        return try {
            for (day in generateSequence(earliest) { it.plusDays(1) }.takeWhile { it <= today }) {
                if (!canCapture(app, owner) || ZoneId.systemDefault() != zone) return Result.success()
                val after = previousEnd?.takeIf { day == today && !backfill }
                val rows = readUsage(app, day).filter { item ->
                    (backfill || since == null || Instant.parse(item.getString("started_at")) >= since) &&
                        (after == null || Instant.parse(item.getString("ended_at")) > after)
                }
                for (batch in rows.chunked(100)) {
                    if (!canCapture(app, owner)) return Result.success()
                    val items = JSONArray(batch)
                    val id = "$USAGE_COMMAND_PREFIX${usageHash(scope + items)}"
                    queued = true
                    app.enqueueActivities(app, items, account, expectedOwner = owner, stableCommandId = id, scheduleSync = false)
                }
                if (!canCapture(app, owner)) return Result.success()
                if (day < today) {
                    prefs.edit().putLong("$checkpoint:closed_day", maxOf(closedThrough, day.toEpochDay())).apply()
                } else if (rows.isNotEmpty()) {
                    val lastEnd = maxOf(previousEnd ?: Instant.MIN, rows.maxOf { Instant.parse(it.getString("ended_at")) })
                    prefs.edit().putString("$checkpoint:today_date", today.toString())
                        .putString("$checkpoint:today_end", lastEnd.toString()).apply()
                }
            }
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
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
internal fun usageHash(value: String) = java.security.MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
private fun usageOwnerKey(owner: ProductSession) = usageHash(JSONArray(listOf(owner.accountId, owner.subjectId, owner.apiBase)).toString())
internal fun usageReceiptKey(owner: ProductSession) = "usage_receipt:${usageOwnerKey(owner)}"

internal fun usageCaptureStart(today: LocalDate, closedThrough: Long, backfill: Boolean): LocalDate {
    val oldest = today.minusDays(6)
    return if (backfill) oldest else LocalDate.ofEpochDay(closedThrough.coerceIn(oldest.toEpochDay() - 1, today.toEpochDay() - 1)).plusDays(1)
}
