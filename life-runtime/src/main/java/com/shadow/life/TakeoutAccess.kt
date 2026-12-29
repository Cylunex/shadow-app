package com.shadow.life

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Region
import android.os.Build
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityManager
import kotlinx.coroutines.*

/** Only the self-drawn containers need a semantic bridge. The class is never proof of food. */
internal fun takeoutContainer(pkg: String, activity: String): Boolean {
    if (isTakeoutPaymentWindow(activity) || activity.contains(".retail.")) return false
    return when (takeoutApps[pkg]) {
        TakeoutPlatform.Eleme -> activity.endsWith("EleTMSActivity") || activity.endsWith(".TMSActivity")
        TakeoutPlatform.Taobao -> activity.endsWith(".TMSActivity") || activity.endsWith(".TMSFragmentActivity")
        else -> false // Native Meituan screens expose text directly.
    }
}

/** Main thread only. Never take over a screen reader or change secure settings. */
internal class TakeoutAccess(private val service: LifeScreenCaptureService, private val scope: CoroutineScope) {
    private val flag = AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE
    private val manager get() = service.getSystemService(AccessibilityManager::class.java)
    private class Lease(val pkg: String, val window: Int, val owner: ProductSession, var shake: Boolean) {
        var expires = 0L
        fun renew(now: Long) { expires = now + if (shake) 1800L else 9000L }
        var monitor: Job? = null
    }
    private var lease: Lease? = null
    private var lastAttempt = -2000L
    private var lastWindow = -1
    private var requested = false
    val active get() = lease != null

    fun fresh(pkg: String, window: Int) = manager.isTouchExplorationEnabled &&
        (!requested || lease?.let { it.pkg == pkg && it.window == window } == true)

    fun window(pkg: String?, id: Int) {
        val l = lease ?: return
        if (pkg != l.pkg || id != l.window) close()
    }

    fun close() {
        lease?.monitor?.cancel()
        lease = null
        if (!requested) return
        try {
            val info = service.serviceInfo ?: return
            info.flags = info.flags and flag.inv()
            service.serviceInfo = info
            requested = false
        } catch (_: RuntimeException) {
            // A lost binder also drops the service's request. Retry on reconnect.
            android.util.Log.w("LifeOrders", "Touch reset unavailable")
        }
    }

    private fun pass() {
        if (Build.VERSION.SDK_INT >= 30) {
            // Cover either rotation, including the navigation insets.
            val r = service.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
            val side = maxOf(r.width(), r.height())
            check(side > 0)
            service.setTouchExplorationPassthroughRegion(Display.DEFAULT_DISPLAY, Region(0, 0, side, side))
        }
    }

    private fun valid(l: Lease): Boolean = service.canReadTakeout(l.owner, l.pkg, l.window, l.shake)
    private fun otherReader(): Boolean {
        val self = service.serviceInfo?.id
        return manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { it.id != self && it.flags and flag != 0 }
    }

    /** Keeps dynamic nodes current while a foreground order page is changing. No idle polling of text. */
    suspend fun ensure(owner: ProductSession, pkg: String, window: Int, shake: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < 30 || pkg !in takeoutApps) return false
        val now = SystemClock.elapsedRealtime()
        lease?.let {
            if (it.window == window && it.pkg == pkg && it.owner.sameCaptureOwner(owner)) {
                it.shake = shake
                if (!valid(it) || !fresh(pkg, window)) { close(); return false }
                it.renew(now)
                return true
            }
            close()
        }
        if (requested) close()
        if (requested) return false
        // If the user already has a reader, only consume the normally accessible tree.
        if (otherReader()) return manager.isTouchExplorationEnabled
        if (manager.isTouchExplorationEnabled) return false
        if (!shake && window == lastWindow && now - lastAttempt < 1500) return false
        val info = service.serviceInfo ?: return false
        if (info.flags and flag != 0 ||
            info.capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_REQUEST_TOUCH_EXPLORATION == 0) return false
        val l = Lease(pkg, window, owner.copy(authStateJson = ""), shake)
        if (!valid(l)) return false
        lastWindow = window
        lastAttempt = now
        lease = l
        l.renew(now)
        var ready = false
        try {
            requested = true
            info.flags = info.flags or flag
            service.serviceInfo = info
            // Android installs the input filter asynchronously. Set the region now and during setup.
            pass()
            for (ms in listOf(16L, 40L, 84L)) {
                delay(ms)
                if (lease !== l || otherReader()) return false
                pass()
            }
            if (!manager.isTouchExplorationEnabled || !valid(l)) return false
            l.monitor = scope.launch(Dispatchers.Main) {
                try {
                    while (lease === l) {
                        val remaining = l.expires - SystemClock.elapsedRealtime()
                        if (remaining <= 0) break
                        delay(minOf(remaining, 3000L))
                        if (lease !== l || SystemClock.elapsedRealtime() >= l.expires || !valid(l) || otherReader()) break
                    }
                } finally { if (lease === l) close() }
            }
            ready = true
            return true
        } catch (e: CancellationException) { throw e }
        catch (_: RuntimeException) { return false }
        finally { if (!ready && lease === l) close() }
    }
}
