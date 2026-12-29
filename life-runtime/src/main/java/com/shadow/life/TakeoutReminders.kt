package com.shadow.life

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.content.Context
import android.net.ConnectivityManager
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicLong

private val takeoutJson = Json { ignoreUnknownKeys = true }
fun decodeTakeoutContext(json: String) = takeoutJson.decodeFromString<TakeoutContextDto>(json)
data class TakeoutSettings(val rule: TakeoutRule = defaultTakeoutRule(), val revision: Long = 0,
                           val pending: String? = null, val message: String = "")

private const val FRESH_MS = 3 * 60_000L
internal fun TakeoutContextDto.hasFreshDinner(night: String, zone: String, millis: Long) =
    dinnerRecorded == true && date == night && timeZone == zone &&
        runCatching { millis - Instant.parse(asOf).toEpochMilli() in -30_000L..FRESH_MS }.getOrDefault(false)

internal fun ProductSession.takeoutKey() = sha256Hex(listOf(apiBase, accountId, subjectId).joinToString("\u0000"))

/** Only settings are cached on disk. Dinner evidence never survives a session, timeout or failed read. */
class TakeoutReminders internal constructor(private val app: ShadowApp) {
    internal val prefs by lazy { app.getSharedPreferences("takeout_reminders", Context.MODE_PRIVATE) }
    // A local, short-lived field test. Does not consume real rounds or change the synced schedule.
    private var trialOwner: ProductSession? = null
    private var trialUntil by androidx.compose.runtime.mutableLongStateOf(0L)
    internal val trialShown = mutableSetOf<Pair<TakeoutPlatform, TakeoutStage>>()

    fun previewRemaining(owner: ProductSession): Long =
        if (trialOwner.sameCaptureOwner(owner)) (trialUntil - SystemClock.elapsedRealtime()).coerceAtLeast(0) else 0L

    fun preview(owner: ProductSession, start: Boolean) {
        if (!app.activeCaptureSession().sameCaptureOwner(owner)) return
        trialShown.clear()
        trialOwner = if (start) owner.copy(authStateJson = "") else null
        trialUntil = if (start) SystemClock.elapsedRealtime() + 300_000 else 0L
    }

    internal fun testing(owner: ProductSession, pkg: String): Boolean =
        trialUntil > SystemClock.elapsedRealtime() && trialOwner.sameCaptureOwner(owner) &&
            local(owner).rule.let { it.enabled && takeoutApps[pkg] in it.platforms }

    private val writes = Mutex()
    private val epoch = AtomicLong()
    private data class Cache(val owner: ProductSession, val value: TakeoutSettings)
    private data class Evidence(val owner: ProductSession, val data: TakeoutContextDto, val epoch: Long, val readAt: Long)
    @Volatile private var cache: Cache? = null
    @Volatile private var dinner: Evidence? = null
    @Volatile private var retryAt = 0L
    @Volatile private var requestedNight = ""

    fun local(owner: ProductSession): TakeoutSettings {
        cache?.takeIf { it.owner.sameCaptureOwner(owner) }?.let { return it.value }
        val key = owner.takeoutKey()
        return runCatching {
            val rule = prefs.getString(key, null)?.let { takeoutJson.decodeFromString<TakeoutRule>(it) }
            TakeoutSettings(rule ?: defaultTakeoutRule(), prefs.getLong("$key.rev", 0), prefs.getString("$key.pending", null))
        }.getOrDefault(TakeoutSettings())
    }

    private fun remember(owner: ProductSession, value: TakeoutSettings) {
        val old = local(owner)
        if (old.rule != value.rule || old.revision != value.revision || old.pending != value.pending) {
            val key = owner.takeoutKey()
            prefs.edit().putString(key, Json.encodeToString(value.rule)).putLong("$key.rev", value.revision)
                .putString("$key.pending", value.pending).apply()
        }
        cache = Cache(owner.copy(authStateJson = ""), value)
    }

    fun invalidateDinner() {
        epoch.incrementAndGet()
        dinner = null
        retryAt = 0
    }

    internal fun recorded(owner: ProductSession, night: String): Boolean {
        val e = dinner ?: return false
        return e.owner.sameCaptureOwner(owner) && e.epoch == epoch.get() &&
            SystemClock.elapsedRealtime() - e.readAt in 0L..FRESH_MS &&
            e.data.hasFreshDinner(night, ZoneId.systemDefault().id, System.currentTimeMillis()) &&
            runCatching { app.getSystemService(ConnectivityManager::class.java).activeNetwork != null }.getOrDefault(false)
    }

    suspend fun save(owner: ProductSession, current: TakeoutSettings, rule: TakeoutRule) =
        withContext(Dispatchers.IO) {
            writes.withLock {
                val previous = local(owner)
                check(current.revision == previous.revision && previous.pending == null)
                val input = JSONObject().put("expected_revision", previous.revision)
                    .put("rule", JSONObject(Json.encodeToString(rule)))
                val receipt = app.enqueueLifeCommand(app, "life.set_takeout_reminder", input, expectedOwner = owner)
                invalidateDinner()
                val value = TakeoutSettings(rule, previous.revision, receipt.commandId, "已保存到本机，等待 Life 同步")
                remember(owner, value)
                value
            }
        }

    // A burst of window changes must not queue up behind a slow connection.
    internal fun due(owner: ProductSession, now: LocalDateTime): Boolean =
        (now.hour >= 17 || now.hour < 6) && !writes.isLocked &&
            (SystemClock.elapsedRealtime() >= retryAt || !cache?.owner.sameCaptureOwner(owner) ||
                requestedNight != takeoutNight(now).toString())

    suspend fun refresh(owner: ProductSession, force: Boolean = true): TakeoutSettings = withContext(Dispatchers.IO) {
        writes.withLock {
            val now = LocalDateTime.now()
            val date = takeoutNight(now).toString()
            val zone = ZoneId.systemDefault().id
            val old = local(owner)
            if (!force && cache?.owner.sameCaptureOwner(owner) && requestedNight == date &&
                SystemClock.elapsedRealtime() < retryAt) return@withLock old
            check(app.activeCaptureSession().sameCaptureOwner(owner))
            requestedNight = date
            retryAt = SystemClock.elapsedRealtime() + 60_000
            val generation = epoch.get()
            var rejected = false
            try {
                if (old.pending != null) {
                    val state = app.database.commands().command(old.pending)?.state
                    if (state in listOf("pending", "unknown", "uploading")) {
                        return@withLock old.copy(message = "已保存到本机，等待 Life 同步").also { remember(owner, it) }
                    }
                    rejected = state != "committed"
                }
                val context = requireNotNull(app.fetchTakeoutContext(owner, date, zone))
                check(context.date == date && context.timeZone == zone && context.revision >= old.revision)
                val dao = app.database.commands()
                val editing = context.dinnerRecorded == true && listOf("life.void_meal", "life.correct_meal").any {
                    dao.inFlight(owner.accountId, owner.subjectId, it) > 0
                }
                check(app.activeCaptureSession().sameCaptureOwner(owner))
                val value = TakeoutSettings(context.rule, context.revision,
                    message = if (rejected) "上次修改未生效，已重新读取 Life 规则" else "已与 Life 同步")
                remember(owner, value)
                if (generation == epoch.get()) {
                    dinner = if (editing || !context.rule.enabled || context.dinnerRecorded != true) null
                        else Evidence(owner.copy(authStateJson = ""), context, generation, SystemClock.elapsedRealtime())
                    retryAt = SystemClock.elapsedRealtime() + if (context.rule.enabled) FRESH_MS else 30 * 60_000
                }
                value
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                dinner = null
                val fallback = if (rejected) old.copy(rule = old.rule.copy(enabled = false)) else old
                fallback.copy(message = "暂时无法同步，使用本机设置和时间提示").also { remember(owner, it) }
            }
        }
    }
}
