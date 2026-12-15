package com.nkj97721.pagegate.d202612151354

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
        const val ACTION_STOP = "com.nkj97721.pagegate.d202612151354.STOP"
        const val ACTION_RESTORE = "com.nkj97721.pagegate.d202612151354.RESTORE"
        private const val CHANNEL_ID = "pagegate_monitor"
        private const val NOTIFICATION_ID = 1241
        private const val PREFS = "pagegate_monitor_state"
        private const val KEY_RUNNING = "running"
        private const val KEY_ERROR = "last_error"
        private const val KEY_LAST_PACKAGE = "last_package"
        private const val POLL_INTERVAL_MS = 180L
        private const val STATS_SCAN_INTERVAL_MS = 700L
        private const val STATS_LOOKBACK_MS = 24L * 60L * 60L * 1_000L
        private const val QUERY_OVERLAP_MS = 5_000L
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

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                mainHandler.post { restoreAndHideButton() }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        homePackage = packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0
        )?.activityInfo?.packageName
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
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
            val notification = buildNotification("正在监听所有应用前台切换")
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
            saveError("缺少显示恢复按钮的悬浮窗权限")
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
            var lastStatsScanAt = 0L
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
                            type != UsageEvents.Event.MOVE_TO_FOREGROUND) continue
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
                                if (iterator.hasNext()) { iterator.next(); iterator.remove() }
                            }
                        }
                    }
                    newestPackage?.let { detected ->
                        mainHandler.post { handleForegroundPackage(detected) }
                    }

                    // Fallback for OEM builds that delay or omit individual foreground events.
                    if (now - lastStatsScanAt >= STATS_SCAN_INTERVAL_MS) {
                        lastStatsScanAt = now
                        val stats = usageStats.queryUsageStats(
                            UsageStatsManager.INTERVAL_DAILY,
                            maxOf(monitorStartedAt - 2_000L, now - STATS_LOOKBACK_MS),
                            now
                        )
                        val latest = stats
                            ?.asSequence()
                            ?.filter {
                                it.lastTimeUsed >= monitorStartedAt - 1_000L &&
                                    it.lastTimeUsed <= now + 1_000L &&
                                    it.packageName.isNotBlank()
                            }
                            ?.maxByOrNull { it.lastTimeUsed }
                        latest?.packageName?.let { detected ->
                            mainHandler.post { handleForegroundPackage(detected) }
                        }
                    }
                    Thread.sleep(POLL_INTERVAL_MS)
                } catch (security: SecurityException) {
                    saveError("系统拒绝读取应用使用事件：" + (security.message ?: "GET_USAGE_STATS"))
                    mainHandler.post { updateNotification("使用情况访问被拒绝，请重新执行 ADB 授权") }
                    Thread.sleep(1_000L)
                } catch (error: Exception) {
                    saveError("读取应用切换事件失败：" + (error.message ?: error.javaClass.simpleName))
                    mainHandler.post { updateNotification("读取应用事件失败，请检查授权") }
                    Thread.sleep(1_000L)
                }
            }
        }, "PageGate-UsageEvents").apply { isDaemon = true; start() }
    }

    private fun handleForegroundPackage(newPackage: String) {
        if (newPackage == lastForegroundPackage) return
        lastForegroundPackage = newPackage
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_LAST_PACKAGE, newPackage).apply()

        // System apps and PageGate never trigger dimming. Leaving a third-party app
        // for a system app, the launcher, or PageGate restores the saved brightness.
        if (isSystemOrPageGatePackage(newPackage)) {
            if (brightnessDimmed || BrightnessController.hasPendingRestore(this)) {
                brightnessDimmed = true
                restoreAndHideButton()
            }
            return
        }

        if (brightnessDimmed || BrightnessController.hasPendingRestore(this)) {
            brightnessDimmed = true
            showRestoreButton()
            return
        }
        if (!BrightnessController.dim(this)) {
            saveError("检测到 $newPackage，但修改亮度失败，请检查 WRITE_SETTINGS 授权")
            updateNotification("已检测 $newPackage，但亮度修改失败")
            return
        }
        brightnessDimmed = true
        showRestoreButton()
        saveError("")
        updateNotification("已检测到第三方应用：$newPackage，亮度已降低")
    }

    private fun isSystemOrPageGatePackage(candidate: String): Boolean {
        if (candidate == packageName || candidate == homePackage ||
            candidate == SYSTEM_UI_PACKAGE || candidate == "android") return true
        return try {
            val info = packageManager.getApplicationInfo(candidate, 0)
            (info.flags and (android.content.pm.ApplicationInfo.FLAG_SYSTEM or
                android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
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
            BrightnessController.restore(this)
            brightnessDimmed = false
            saveError("无法显示恢复按钮：缺少悬浮窗权限")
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
                setStroke(dp(1), Color.argb(90, 255, 255, 255))
            }
            elevation = dp(8).toFloat()
            setOnClickListener { restoreAndHideButton() }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
            y = 0
        }
        try {
            windowManager.addView(button, params)
            restoreButton = button
        } catch (error: Exception) {
            BrightnessController.restore(this)
            brightnessDimmed = false
            saveError("恢复按钮显示失败：" + (error.message ?: error.javaClass.simpleName))
        }
    }

    private fun restoreAndHideButton() {
        if (!BrightnessController.restore(this)) {
            saveError("恢复亮度失败，恢复按钮仍保留")
            updateNotification("恢复失败：请检查 WRITE_SETTINGS 授权")
            return
        }
        brightnessDimmed = false
        removeRestoreButton()
        saveError("")
        updateNotification("监听中，等待下一个应用打开")
    }

    private fun removeRestoreButton() {
        val button = restoreButton ?: return
        try { windowManager.removeView(button) } catch (_: Exception) { }
        restoreButton = null
    }

    private fun stopMonitoring(restoreBrightness: Boolean) {
        readerRunning.set(false)
        readerThread?.interrupt()
        readerThread = null
        if (restoreBrightness) BrightnessController.restore(this)
        brightnessDimmed = BrightnessController.hasPendingRestore(this)
        removeRestoreButton()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_RUNNING, false).apply()
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onDestroy() {
        stopMonitoring(true)
        if (screenReceiverRegistered) {
            try { unregisterReceiver(screenReceiver) } catch (_: Exception) { }
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun saveError(message: String) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_ERROR, message).apply()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "PageGate 应用监听", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "监听所有应用前台切换并提供手动亮度恢复按钮"; setShowBadge(false) }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(message: String): Notification {
        val stopIntent = Intent(this, AppMonitorService::class.java).apply { action = ACTION_STOP }
        val stopPendingIntent = PendingIntent.getService(
            this, 1242, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("PageGate-202612151241")
            .setContentText(message)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "停止监听", stopPendingIntent).build())
            .build()
    }

    private fun updateNotification(message: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(message))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
