package com.nkj97721.pagegate.d202612151218

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent

/**
 * Monitors accessibility events from all packages.
 *
 * packageNames is intentionally not restricted in the XML metadata. The service
 * does not inspect node trees, text, screenshots, or app content.
 */
class PageLoadAccessibilityService : AccessibilityService() {
    companion object {
        // A quiet interval is only a UI-stability heuristic, not a network-load signal.
        private const val QUIET_WINDOW_MS = 850L
        private const val MAX_DIM_MS = 6_000L
        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var homePackage: String? = null
    private var imePackage: String? = null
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

        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        homePackage = packageManager.resolveActivity(homeIntent, 0)?.activityInfo?.packageName
        imePackage = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.DEFAULT_INPUT_METHOD
        )?.substringBefore('/')

        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(screenReceiver, filter)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        val eventPackage = event.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return
        val isWindowStateChange = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED

        // These are infrastructure surfaces, not the app page being measured.
        // Other Android/system apps are deliberately NOT excluded.
        when (eventPackage) {
            packageName -> {
                restoreCycle()
                return
            }
            homePackage -> {
                if (isWindowStateChange) restoreCycle()
                return
            }
            SYSTEM_UI_PACKAGE -> {
                if (isWindowStateChange) restoreCycle()
                return
            }
            imePackage -> return
        }

        when (event.eventType) {
            // The app's visible UI section changed. This is the primary start signal.
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                beginOrContinuePageCycle(eventPackage)
            }

            // Only changes from the currently active app can extend its loading window.
            // A content event from a different package may identify a newly foreground app,
            // but content noise from the already-settled app will not repeatedly dim it.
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
