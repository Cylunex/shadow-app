package com.shadow.life

import android.accessibilityservice.AccessibilityService
import android.content.SharedPreferences
import kotlinx.coroutines.*
import java.time.LocalDateTime

private data class Target(val owner: ProductSession, val pkg: String, val window: Int, val key: String) {
    val platform = takeoutApps.getValue(pkg)
    val stats get() = "$key." + platform.wireValue
    fun same(session: ProductSession?, name: String, id: Int) =
        session.sameCaptureOwner(owner) && pkg == name && window == id
}

internal fun SharedPreferences.rounds(key: String, night: String): TakeoutRounds =
    if (getString("$key.night", null) != night) TakeoutRounds(night)
    else TakeoutRounds(night, getInt("$key.count", 0), getLong("$key.last", 0), getBoolean("$key.pause", false))

internal fun SharedPreferences.storeRounds(key: String, value: TakeoutRounds) {
    edit().putString("$key.night", value.night).putInt("$key.count", value.count)
        .putLong("$key.last", value.lastAction).putBoolean("$key.pause", value.paused).apply()
}

fun TakeoutReminders.diagnostics(owner: ProductSession, platform: TakeoutPlatform): String {
    val key = owner.takeoutKey() + "." + platform.wireValue
    fun count(field: String) = prefs.getInt("$key.$field", 0)
    val reason = prefs.getString("$key.reason", null) ?: return "尚未在提醒时段读到目标页"
    val choice = prefs.getString("$key.choice", null)
    return "最近 · $reason\n候选 " + count("candidate") + " · 提醒 " + count("shown") +
        " · 已静默 " + count("quiet") + " · 不可读 " + count("unreadable") +
        " · 证据不足或排除 " + count("ignore") + " · 放行 " + count("allow") +
        " · 反馈误判 " + count("wrong") + (choice?.let { "\n最近选择 · $it" } ?: "")
}

/** Animated offers can emit subtree changes forever. Only slow down a settled page *after*
 * an alert or on a confirmed history screen. Window transitions always get a fresh read. */
internal class TakeoutReadPace {
    private var notified = false
    private var until = 0L
    fun clear() { notified = false; until = 0L }
    fun observed(scene: TakeoutScene, now: Long, handled: Boolean = false) {
        if (handled) notified = true
        until = when {
            scene.stage == TakeoutStage.Ignore && scene.reason == "历史订单或配送" -> now + 25_000
            notified && (scene.stage == TakeoutStage.Cart || scene.stage == TakeoutStage.Checkout) -> now + 25_000
            else -> 0L
        }
    }
    fun skip(now: Long, cardVisible: Boolean, entering: Boolean): Boolean =
        !cardVisible && !entering && now < until
}

/** Main-thread state for one foreground window. No raw page text is stored in history or diagnostics. */
internal class TakeoutController(
    private val service: LifeScreenCaptureService,
    private val scope: CoroutineScope,
    private val unlocked: () -> Boolean,
    private val clock: () -> LocalDateTime = LocalDateTime::now,
) {
    private val app get() = service.application as ShadowApp
    private val rules get() = app.takeoutReminders
    private var target: Target? = null
    private var dwell: Job? = null
    private var timeout: Job? = null
    private var refresh: Job? = null
    private var reading: Job? = null
    private var card: TakeoutOverlay? = null
    private var lastScene: TakeoutScene? = null
    private var shownStage = TakeoutStage.Ignore
    private var lastStatus = ""
    private val pace = TakeoutReadPace()

    fun skipUpdate(owner: ProductSession, pkg: String, id: Int, entering: Boolean): Boolean =
        target?.same(owner, pkg, id) == true && pace.skip(android.os.SystemClock.elapsedRealtime(), card != null, entering)

    private fun settle() {
        hide()
        if (target != null) service.orderAccess.close()
    }

    private fun hide() {
        dwell?.cancel()
        dwell = null
        timeout?.cancel()
        timeout = null
        card?.close()
        card = null
        shownStage = TakeoutStage.Ignore
    }

    fun leave() {
        reading?.cancel()
        target = null
        lastScene = null
        pace.clear()
        lastStatus = ""
        hide()
    }

    fun changed(owner: ProductSession?) {
        if (target != null && !owner.sameCaptureOwner(target?.owner)) leave()
    }

    fun otherWindow(owner: ProductSession, pkg: String, id: Int) = target?.same(owner, pkg, id) == false

    fun window(owner: ProductSession, pkg: String, id: Int) {
        if (otherWindow(owner, pkg, id)) leave()
    }

    // Called only after the existing per-app screen permission check, never on shake alone.
    fun prepare(owner: ProductSession, pkg: String, id: Int) {
        if (pkg !in takeoutApps) return
        val now = clock()
        if (now.hour in 6..16 && !rules.testing(owner, pkg)) { if (target != null) leave(); return }
        val t = target ?: Target(owner.copy(authStateJson = ""), pkg, id, owner.takeoutKey()).also { target = it }
        if (refresh?.isActive != true && rules.due(owner, now)) {
            refresh = scope.launch(Dispatchers.Main) {
                try {
                    rules.refresh(owner, force = false)
                    if (target === t && !enabled(t)) leave()
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* Local rules still work if Life isn't available. */ }
            }
        }
    }

    private fun enabled(t: Target) = rules.testing(t.owner, t.pkg) || rules.local(t.owner).rule.applies(t.pkg, clock())

    fun wants(owner: ProductSession, pkg: String, window: Int) =
        target?.let { it.same(owner, pkg, window) && enabled(it) } == true

    fun controls(owner: ProductSession, pkg: String, window: Int): TakeoutControls? {
        val t = target ?: return null
        if (!t.same(owner, pkg, window)) { leave(); return null }
        if (!enabled(t)) {
            if (lastScene != null || reading?.isActive == true) leave()
            return null
        }
        return TakeoutControls()
    }

    fun page(text: String?, controls: TakeoutControls) {
        val t = target ?: return
        reading?.cancel()
        reading = scope.launch(Dispatchers.Main.immediate) {
            try {
                val activity = service.orderActivity(t.pkg, t.window)
                val scene = if (text == null) TakeoutScene(TakeoutStage.Ignore, "内容不可读")
                    else withContext(Dispatchers.Default) {
                        takeoutScene(t.pkg, activity, text, controls)
                    }
                if (target === t) accept(t, scene, false)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { leave() }
        }
    }

    private fun mark(t: Target, kind: String, reason: String) {
        if (rules.testing(t.owner, t.pkg)) {
            if (lastStatus != "$kind.$reason") {
                lastStatus = "$kind.$reason"
                android.util.Log.i("LifeOrders", "Preview ${t.platform}: $kind / $reason")
            }
            return
        }
        if (lastStatus == "$kind.$reason") return
        lastStatus = "$kind.$reason"
        val key = t.stats
        val field = "$key.$kind"
        rules.prefs.edit().putInt(field, rules.prefs.getInt(field, 0) + 1).putString("$key.reason", reason).apply()
    }

    private fun valid(t: Target): Boolean {
        if (target !== t || !unlocked() || !enabled(t) ||
            !CaptureAppPermissions.screen(service, t.owner, t.pkg)) return false
        val root = service.rootInActiveWindow ?: return false
        return try { root.windowId == t.window && root.packageName?.toString() == t.pkg }
            finally { root.releaseNode() }
    }

    private fun waitForSelection(t: Target) {
        if (dwell?.isActive == true) return
        dwell = scope.launch(Dispatchers.Main) {
            delay(MENU_DWELL_MS)
            try {
                if (!valid(t)) { leave(); return@launch }
                // A single recheck, not a second capture or a menu polling loop.
                val root = service.rootInActiveWindow ?: run { leave(); return@launch }
                if (root.windowId != t.window || root.packageName?.toString() != t.pkg) {
                    root.releaseNode()
                    leave()
                    return@launch
                }
                val controls = TakeoutControls()
                val activity = service.orderActivity(t.pkg, t.window)
                val scene = withContext(Dispatchers.Default) {
                    readCapturePage(root, controls = controls)?.let { takeoutScene(t.pkg, activity, it, controls) }
                        ?: TakeoutScene(TakeoutStage.Ignore, "内容不可读")
                }
                if (target !== t || (takeoutContainer(t.pkg, activity) &&
                    !service.orderAccess.fresh(t.pkg, t.window))) return@launch
                dwell = null
                reading?.cancel()
                accept(t, scene, true)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { leave() }
        }
    }

    private fun accept(t: Target, scene: TakeoutScene, stable: Boolean) {
        val changed = scene != lastScene
        lastScene = scene
        pace.observed(scene, android.os.SystemClock.elapsedRealtime())
        if (!scene.actionable) {
            hide()
            mark(t, if (scene.reason == "内容不可读") "unreadable" else "ignore", scene.reason)
            return
        }
        if (!changed && !stable) return
        if (!valid(t)) { leave(); return }
        if (rules.testing(t.owner, t.pkg)) {
            if (scene.stage == TakeoutStage.Menu && !stable) { waitForSelection(t); return }
            val key = t.platform to scene.stage
            if (key in rules.trialShown) {
                pace.observed(scene, android.os.SystemClock.elapsedRealtime(), handled = true)
                return
            }
            hide()
            val preview = TakeoutOverlay(service, preview = true) { settle() }
            preview.update(scene.stage, false, rules.local(t.owner).rule.startMinute)
            if (!preview.show()) { mark(t, "quiet", "当前窗口无法显示提醒"); return }
            pace.observed(scene, android.os.SystemClock.elapsedRealtime(), handled = true)
            rules.trialShown.add(key)
            card = preview
            mark(t, "shown", scene.reason)
            timeout = scope.launch(Dispatchers.Main) {
                delay(minOf(8000L, rules.previewRemaining(t.owner)))
                settle()
            }
            return
        }
        val night = takeoutNight(clock()).toString()
        val now = System.currentTimeMillis()
        val rounds = rules.prefs.rounds(t.key, night)
        if (changed) mark(t, "candidate", scene.reason)
        if (scene.stage != TakeoutStage.Menu) {
            dwell?.cancel()
            dwell = null
        }
        if (rounds.suppressed(now)) {
            pace.observed(scene, android.os.SystemClock.elapsedRealtime(), handled = true)
            if (changed && !rounds.paused) {
                val updated = rounds.continued(now)
                if (updated != rounds) rules.prefs.storeRounds(t.key, updated)
            }
            if (card == null) mark(t, "quiet", when {
                rounds.paused -> "今晚已暂停"
                rounds.count >= MAX_ROUNDS -> "已达每晚上限"
                else -> "本轮已提醒"
            })
            else if (scene.stage > shownStage) {
                shownStage = scene.stage
                card?.update(scene.stage, rules.recorded(t.owner, night), rules.local(t.owner).rule.startMinute)
            }
            return
        }
        if (scene.stage == TakeoutStage.Menu && !stable) { waitForSelection(t); return }
        val overlay = TakeoutOverlay(service) { choice -> decide(t, night, choice) }
        overlay.update(scene.stage, rules.recorded(t.owner, night), rules.local(t.owner).rule.startMinute)
        if (!overlay.show()) { mark(t, "quiet", "当前窗口无法显示提醒"); return }
        pace.observed(scene, android.os.SystemClock.elapsedRealtime(), handled = true)
        card = overlay
        shownStage = scene.stage
        rules.prefs.storeRounds(t.key, rounds.shown(now))
        mark(t, "shown", "已提醒 · " + scene.reason)
        timeout = scope.launch(Dispatchers.Main) { delay(10_000); settle() }
    }

    private fun decide(t: Target, night: String, choice: TakeoutChoice) {
        if (target !== t || card == null) return
        val ok = runCatching { valid(t) && takeoutNight(clock()).toString() == night }.getOrDefault(false)
        settle()
        if (!ok) return
        rules.prefs.edit().putString(t.stats + ".choice", choice.label).apply()
        when (choice) {
            TakeoutChoice.Home -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            TakeoutChoice.Pause -> rules.prefs.storeRounds(t.key, rules.prefs.rounds(t.key, night).copy(paused = true))
            TakeoutChoice.Wrong -> mark(t, "wrong", choice.label)
            TakeoutChoice.Continue, TakeoutChoice.Dinner, TakeoutChoice.Other -> mark(t, "allow", choice.label)
            TakeoutChoice.Dismiss -> Unit
        }
    }
}
