package com.nkj97721.pagegate.d202612151303

import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import java.util.LinkedHashSet
import java.util.concurrent.atomic.AtomicBoolean

class AppMonitorService : Service() {
    companion object {
        const val ACTION_STOP = "com.nkj97721.pagegate.d202612151303.STOP"
        const val ACTION_RESTORE = "com.nkj97721.pagegate.d202612151303.RESTORE"
        private const val CHANNEL_ID = "pagegate_monitor"
        private const val NOTIFICATION_ID = 1303
        private const val PREFS = "pagegate_monitor_state"
        private const val KEY_RUNNING = "running"
        private const val KEY_ERROR = "last_error"
        private const val KEY_LAST_PACKAGE = "last_package"
        private const val POLL_INTERVAL_MS = 140L
        private const val QUERY_OVERLAP_MS = 8_000L
        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val readerRunning = AtomicBoolean(false)
    @Volatile private var readerThread: Thread? = null
    @Volatile private var monitorStartedAt = 0L
    private var homePackage: String? = null
    private var lastForegroundPackage: String? = null
    private var brightnessDimmed = false
    private var screenReceiverRegistered = false
    private lateinit var windowManager: WindowManager
    private var restoreButton: TextView? = null

    private val overlayRetryRunnable = object : Runnable {
        override fun run() {
            if (!readerRunning.get()) return
            if (brightnessDimmed &&
                BrightnessController.hasPendingRestore(this@AppMonitorService) &&
                restoreButton == null &&
                Settings.canDrawOverlays(this@AppMonitorService)
            ) {
                showRestoreButton()
            }
            mainHandler.postDelayed(this, 1_200L)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> mainHandler.post { restoreAndHideButton() }
                Intent.ACTION_SCREEN_ON -> mainHandler.post { lastForegroundPackage = null }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        homePackage = packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0
        )?.activityInfo?.packageName
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(screenReceiver, filter)
        }
        screenReceiverRegistered = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopMonitoring(true)
                stopSelf(startId)
                return START_NOT_STICKY
            }
            ACTION_RESTORE -> {
                mainHandler.post { restoreAndHideButton() }
                return START_STICKY
            }
        }

        try {
            createNotificationChannel()
            val notification = buildNotification("正在监听应用前台切换")
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (error: Exception) {
            saveError("无法启动后台监听：" + (error.message ?: error.javaClass.simpleName))
            stopSelf(startId)
            return START_NOT_STICKY
        }

        if (!hasUsageAccess()) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_RUNNING, false).apply()
            saveError("缺少使用情况访问权限：请重新执行 ADB 授权命令")
            updateNotification("缺少 GET_USAGE_STATS 授权")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (!BrightnessController.hasWriteSettingsPermission(this)) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_RUNNING, false).apply()
            saveError("缺少修改系统亮度权限")
            updateNotification("缺少 WRITE_SETTINGS 授权")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (!Settings.canDrawOverlays(this)) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_RUNNING, false).apply()
            saveError("缺少显示在其他 APP 上层的悬浮窗权限")
            updateNotification("缺少 SYSTEM_ALERT_WINDOW 授权")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }

        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean(KEY_RUNNING, true).putString(KEY_ERROR, "").apply()
        if (BrightnessController.hasPendingRestore(this)) {
            brightnessDimmed = true
            mainHandler.post { showRestoreButton() }
        }
        mainHandler.removeCallbacks(overlayRetryRunnable)
        mainHandler.postDelayed(overlayRetryRunnable, 1_200L)
        startUsageEventReader()
        return START_STICKY
    }

    private fun hasUsageAccess(): Boolean {
        val permissionGranted = checkSelfPermission(android.Manifest.permission.PACKAGE_USAGE_STATS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        val appOps = getSystemService(APP_OPS_SERVICE) as AppOpsManager
        val mode = appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        return permissionGranted || mode == AppOpsManager.MODE_ALLOWED
    }

    private fun startUsageEventReader() {
        if (!readerRunning.compareAndSet(false, true)) return
        monitorStartedAt = System.currentTimeMillis()
        readerThread = Thread({
            val usageStats = getSystemService(USAGE_STATS_SERVICE) as UsageStatsManager
            val seenEvents = LinkedHashSet<String>()
            while (readerRunning.get()) {
                try {
                    val now = System.currentTimeMillis()
                    val begin = maxOf(monitorStartedAt - 1_000L, now - QUERY_OVERLAP_MS)
                    val events = usageStats.queryEvents(begin, now)
                    val event = UsageEvents.Event()
                    var newestPackage: String? = null
                    var newestTimestamp = 0L

                    while (readerRunning.get() && events != null && events.hasNextEvent()) {
                        events.getNextEvent(event)
                        if (event.timeStamp < monitorStartedAt - 1_000L) continue
                        val type = event.eventType
                        if (type != UsageEvents.Event.ACTIVITY_RESUMED &&
                            type != UsageEvents.Event.MOVE_TO_FOREGROUND
                        ) continue

                        val foregroundPackage = event.packageName ?: continue
                        val fingerprint = event.timeStamp.toString() + "|" + foregroundPackage + "|" +
                            (event.className ?: "") + "|" + type
                        if (!seenEvents.add(fingerprint)) continue

                        if (event.timeStamp >= newestTimestamp) {
                            newestTimestamp = event.timeStamp
                            newestPackage = foregroundPackage
                        }
                        if (seenEvents.size > 1_024) {
                            val iterator = seenEvents.iterator()
                            repeat(512) {
                                if (iterator.hasNext()) {
                                    iterator.next()
                                    iterator.remove()
                                }
                            }
                        }
                    }

                    newestPackage?.let { detected ->
                        mainHandler.post { handleForegroundPackage(detected) }
                    }
                    Thread.sleep(POLL_INTERVAL_MS)
                } catch (security: SecurityException) {
                    saveError("系统拒绝读取应用前台事件：" + (security.message ?: "GET_USAGE_STATS"))
                    mainHandler.post { updateNotification("使用情况访问被拒绝，请重新执行 ADB 授权") }
                    Thread.sleep(1_000L)
                } catch (error: InterruptedException) {
                    if (!readerRunning.get()) break
                } catch (error: Exception) {
                    saveError("读取应用前台事件失败：" + (error.message ?: error.javaClass.simpleName))
                    mainHandler.post { updateNotification("读取应用事件失败，请检查授权") }
                    Thread.sleep(1_000L)
                }
            }
        }, "PageGate-UsageEvents").apply {
            isDaemon = true
            start()
        }
    }

    private fun handleForegroundPackage(newPackage: String) {
        if (newPackage == lastForegroundPackage) {
            if (!isSystemOrPageGatePackage(newPackage) &&
                BrightnessController.hasPendingRestore(this)
            ) {
                brightnessDimmed = true
                showRestoreButton()
            }
            return
        }

        lastForegroundPackage = newPackage
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString(KEY_LAST_PACKAGE, newPackage).apply()

        // System apps, the launcher, and PageGate itself never trigger dimming.
        // Entering any of them ends the dimming session and restores the saved level.
        if (isSystemOrPageGatePackage(newPackage)) {
            if (brightnessDimmed || BrightnessController.hasPendingRestore(this)) {
                brightnessDimmed = true
                restoreAndHideButton()
            }
            updateNotification("当前为系统应用或 PageGate，亮度保持正常")
            return
        }

        // A third-party app is now in front. Keep dimming across third-party app
        // switches; restore automatically only when leaving this group.
        if (!BrightnessController.hasPendingRestore(this)) {
            if (!BrightnessController.dim(this)) {
                saveError("已检测到 $newPackage，但修改亮度失败，请检查 WRITE_SETTINGS 授权")
                updateNotification("已检测到第三方 APP，但亮度修改失败")
                return
            }
        }

        brightnessDimmed = true
        showRestoreButton()
        saveError("")
        updateNotification("第三方 APP 前台：$newPackage，亮度已降低")
    }

    private fun isSystemOrPageGatePackage(candidate: String): Boolean {
        if (candidate == packageName || candidate == homePackage ||
            candidate == SYSTEM_UI_PACKAGE || candidate == "android"
        ) return true

        return try {
            val info = packageManager.getApplicationInfo(candidate, 0)
            (info.flags and (
                android.content.pm.ApplicationInfo.FLAG_SYSTEM or
                    android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
                )) != 0
        } catch (_: Exception) {
            candidate.startsWith("com.android.") ||
                candidate.startsWith("com.miui.") ||
                candidate.startsWith("com.xiaomi.") ||
                candidate.startsWith("android.")
        }
    }

    private fun showRestoreButton() {
        if (restoreButton != null) return

        if (!Settings.canDrawOverlays(this)) {
            saveError("亮度已降低，但悬浮窗权限不可用；切回 PageGate 或系统应用时会自动恢复")
            updateNotification("悬浮窗权限不可用，自动恢复仍有效")
            return
        }

        val button = TextView(this).apply {
            text = "恢复亮度"
            textSize = 30f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            setPadding(dp(48), dp(24), dp(48), dp(24))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(28).toFloat()
                setColor(Color.argb(238, 42, 42, 42))
                setStroke(dp(1), Color.argb(110, 255, 255, 255))
            }
            elevation = dp(8).toFloat()
            contentDescription = "恢复屏幕原亮度"
            setOnClickListener { restoreAndHideButton() }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
            x = 0
            y = 0
        }

        try {
            windowManager.addView(button, params)
            restoreButton = button
            saveError("")
        } catch (error: Exception) {
            // Do not undo dimming just because the OEM temporarily rejects the overlay.
            // The service retries while the third-party app remains in front, and restores
            // brightness when the user returns to PageGate, the launcher, or a system app.
            saveError("悬浮按键创建失败：" + (error.message ?: error.javaClass.simpleName))
            updateNotification("亮度已降低，悬浮按键暂不可用；切回系统应用会自动恢复")
        }
    }

    private fun restoreAndHideButton() {
        if (!BrightnessController.restore(this)) {
            saveError("恢复亮度失败，恢复按键仍保留")
            updateNotification("恢复失败：请检查 WRITE_SETTINGS 授权")
            return
        }
        brightnessDimmed = false
        removeRestoreButton()
        saveError("")
        updateNotification("监听中，等待下一个第三方 APP 打开")
    }

    private fun removeRestoreButton() {
        val button = restoreButton ?: return
        try {
            windowManager.removeView(button)
        } catch (_: Exception) {
        }
        restoreButton = null
    }

    private fun stopMonitoring(restoreBrightness: Boolean) {
        readerRunning.set(false)
        readerThread?.interrupt()
        readerThread = null
        mainHandler.removeCallbacks(overlayRetryRunnable)
        if (restoreBrightness) BrightnessController.restore(this)
        brightnessDimmed = BrightnessController.hasPendingRestore(this)
        removeRestoreButton()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean(KEY_RUNNING, false).apply()
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onDestroy() {
        stopMonitoring(true)
        if (screenReceiverRegistered) {
            try {
                unregisterReceiver(screenReceiver)
            } catch (_: Exception) {
            }
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun saveError(message: String) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_ERROR, message).apply()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "PageGate 应用监听",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "监听前台应用切换，自动调整亮度并显示恢复悬浮按键"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(message: String): Notification {
        val stopIntent = Intent(this, AppMonitorService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1304,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("PageGate-202612151303")
            .setContentText(message)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "停止监听", stopPendingIntent).build())
            .build()
    }

    private fun updateNotification(message: String) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(message))
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
