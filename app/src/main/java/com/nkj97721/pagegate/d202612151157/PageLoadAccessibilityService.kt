package com.nkj97721.pagegate.d202612151157

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent

/**
 * Uses accessibility window events as a proxy for an app/page becoming stable.
 * It never reads view text, screenshots, or the accessibility node tree.
 */
class PageLoadAccessibilityService : AccessibilityService() {
    companion object {
        // "Loaded" means no window/content event for this interval, not a
        // guarantee that an app's network or internal work has fully completed.
        private const val QUIET_WINDOW_MS = 850L
        private const val MAX_DIM_MS = 6_000L
        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var homePackage: String? = null
    private var activePackage: String? = null
    private var lastSettledPackage: String? = null
    private var dimStartedAt = 0L
    private var dimmed = false

    private val restoreAfterQuiet = Runnable { restoreCycle() }
    private val restoreAfterMaximum = Runnable { restoreCycle() }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                restoreCycle()
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()

        // Recover a snapshot left by a previous process/service instance.
        BrightnessController.restore(this)

        homePackage = packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            0
        )?.activityInfo?.packageName

        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(screenReceiver, filter)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        val eventPackage = event.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return

        // Do not dim the controller app, launcher, or system UI overlays.
        if (eventPackage == packageName ||
            eventPackage == homePackage ||
            eventPackage == SYSTEM_UI_PACKAGE
        ) {
            if (eventPackage == packageName || eventPackage == homePackage) {
                restoreCycle()
            }
            return
        }

        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                beginOrContinuePageCycle(eventPackage)
            }

            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                when {
                    dimmed && eventPackage == activePackage -> scheduleQuietRestore()
                    dimmed && eventPackage != activePackage -> beginOrContinuePageCycle(eventPackage)
                    !dimmed && eventPackage != lastSettledPackage -> beginOrContinuePageCycle(eventPackage)
                }
            }
        }
    }

    private fun beginOrContinuePageCycle(newPackage: String) {
        val packageChanged = newPackage != activePackage
        activePackage = newPackage

        if (!dimmed) {
            if (!BrightnessController.dim(this)) return
            dimmed = true
            dimStartedAt = SystemClock.elapsedRealtime()
        }

        if (packageChanged) {
            mainHandler.removeCallbacks(restoreAfterMaximum)
            mainHandler.postDelayed(restoreAfterMaximum, MAX_DIM_MS)
        }
        scheduleQuietRestore()
    }

    private fun scheduleQuietRestore() {
        mainHandler.removeCallbacks(restoreAfterQuiet)
        val elapsed = SystemClock.elapsedRealtime() - dimStartedAt
        val remainingMinimum = (250L - elapsed).coerceAtLeast(0L)
        mainHandler.postDelayed(restoreAfterQuiet, maxOf(QUIET_WINDOW_MS, remainingMinimum))
    }

    private fun restoreCycle() {
        mainHandler.removeCallbacks(restoreAfterQuiet)
        mainHandler.removeCallbacks(restoreAfterMaximum)
        if (activePackage != null) lastSettledPackage = activePackage
        BrightnessController.restore(this)
        dimmed = false
        activePackage = null
        dimStartedAt = 0L
    }

    override fun onInterrupt() {
        restoreCycle()
    }

    override fun onDestroy() {
        restoreCycle()
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }
}
