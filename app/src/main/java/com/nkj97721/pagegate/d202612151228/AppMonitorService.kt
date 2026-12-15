package com.nkj97721.pagegate.d202612151228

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
import android.provider.Settings
import android.util.EventLog
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import java.util.ArrayList
import java.util.LinkedHashSet
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Reads only ActivityManager/WindowManager event-log tags. It does not read the
 * main/system log buffers or collect page text, screenshots, or app contents.
 */
class AppMonitorService : Service() {
    companion object {
        const val ACTION_STOP = "com.nkj97721.pagegate.d202612151228.STOP"
        const val ACTION_RESTORE = "com.nkj97721.pagegate.d202612151228.RESTORE"
        private const val CHANNEL_ID = "pagegate_monitor"
        private const val NOTIFICATION_ID = 1228
        private const val PREFS = "pagegate_monitor_state"
        private const val KEY_RUNNING = "running"
        private const val KEY_ERROR = "last_error"
        private const val POLL_INTERVAL_MS = 180L
        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"

        // Event-log tag IDs for am_restart_activity and am_resume_activity.
        // The tag names are resolved as well, because OEM builds can rename them
        // to wm_restart_activity / wm_resume_activity while retaining these IDs.
        private const val TAG_ACTIVITY_RESTART = 30006
        private const val TAG_ACTIVITY_RESUME = 30007
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val readerRunning = AtomicBoolean(false)
    @Volatile private var readerThread: Thread? = null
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
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            0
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
                stopMonitoring(restoreBrightness = true)
                stopSelf(startId)
                return START_NOT_STICKY
            }
            ACTION_RESTORE -> {
                try {
                    createNotificationChannel()
                    val notification = buildNotification("正在监听应用启动事件")
                    if (Build.VERSION.SDK_INT >= 34) {
                        startForeground(
                            NOTIFICATION_ID,
                            notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                        )
                    } else {
                        startForeground(NOTIFICATION_ID, notification)
                    }
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putBoolean(KEY_RUNNING, true)
                        .apply()
                    startEventReader()
                } catch (error: Exception) {
                    saveError("恢复监听服务失败：" + (error.message ?: error.javaClass.simpleName))
                }
                mainHandler.post { restoreAndHideButton() }
                return START_STICKY
            }
        }

        try {
            createNotificationChannel()
            val notification = buildNotification("正在监听应用启动事件")
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (error: Exception) {
            saveError("无法启动后台监听：" + (error.message ?: error.javaClass.simpleName))
            stopSelf(startId)
            return START_NOT_STICKY
        }

        if (checkSelfPermission(android.Manifest.permission.READ_LOGS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            saveError("缺少读取应用启动事件的 ADB 授权：READ_LOGS")
            updateNotification("缺少 READ_LOGS 授权，请回到 PageGate 复制命令")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (!BrightnessController.hasWriteSettingsPermission(this)) {
            saveError("缺少修改系统亮度权限")
            updateNotification("缺少 WRITE_SETTINGS 授权")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (!Settings.canDrawOverlays(this)) {
            saveError("缺少显示恢复按钮的悬浮窗权限")
            updateNotification("缺少 SYSTEM_ALERT_WINDOW 授权")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }

        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean(KEY_RUNNING, true)
            .putString(KEY_ERROR, "")
            .apply()

        if (BrightnessController.hasPendingRestore(this)) {
            brightnessDimmed = true
            mainHandler.post { showRestoreButton() }
        }
        startEventReader()
        return START_STICKY
    }

    private fun startEventReader() {
        if (!readerRunning.compareAndSet(false, true)) return

        readerThread = Thread({
            val tags = resolveActivityEventTags()
            val sameTimestampFingerprints = LinkedHashSet<String>()
            var lastSeenTimeNanos = 0L
            var primed = false

            while (readerRunning.get()) {
                try {
                    val events = ArrayList<EventLog.Event>()
                    EventLog.readEvents(tags, events)
                    val ordered = events.sortedBy { it.timeNanos }

                    if (!primed) {
                        // Ignore the old ring-buffer contents on initial start.
                        lastSeenTimeNanos = ordered.maxOfOrNull { it.timeNanos } ?: 0L
                        sameTimestampFingerprints.clear()
                        ordered.filter { it.timeNanos == lastSeenTimeNanos }
                            .forEach { sameTimestampFingerprints.add(fingerprint(it)) }
                        primed = true
                    } else {
                        for (event in ordered) {
                            if (!readerRunning.get()) break
                            val timestamp = event.timeNanos
                            if (timestamp < lastSeenTimeNanos) continue

                            val key = fingerprint(event)
                            if (timestamp == lastSeenTimeNanos &&
                                !sameTimestampFingerprints.add(key)
                            ) {
                                continue
                            }

                            if (timestamp > lastSeenTimeNanos) {
                                lastSeenTimeNanos = timestamp
                                sameTimestampFingerprints.clear()
                                sameTimestampFingerprints.add(key)
                            }

                            val foregroundPackage = extractPackage(event.data) ?: continue
                            mainHandler.post {
                                handleForegroundPackage(foregroundPackage)
                            }
                        }
                    }
                    Thread.sleep(POLL_INTERVAL_MS)
                } catch (security: SecurityException) {
                    saveError("系统拒绝读取事件日志：" + (security.message ?: "READ_LOGS"))
                    mainHandler.post { updateNotification("事件日志读取被拒绝，请重新执行 ADB 授权") }
                    Thread.sleep(1_000L)
                } catch (error: Exception) {
                    saveError("监听事件失败：" + (error.message ?: error.javaClass.simpleName))
                    mainHandler.post { updateNotification("监听事件失败，请检查 ADB 授权") }
                    Thread.sleep(1_000L)
                }
            }
        }, "PageGate-EventLog-Reader").apply {
            isDaemon = true
            start()
        }
    }

    private fun resolveActivityEventTags(): IntArray {
        val names = listOf(
            "am_restart_activity",
            "am_resume_activity",
            "wm_restart_activity",
            "wm_resume_activity"
        )
        val resolved = names.mapNotNull { name ->
            runCatching { EventLog.getTagCode(name) }.getOrNull()?.takeIf { it >= 0 }
        }
        return (resolved + listOf(TAG_ACTIVITY_RESTART, TAG_ACTIVITY_RESUME))
            .distinct()
            .toIntArray()
    }

    private fun fingerprint(event: EventLog.Event): String =
        event.timeNanos.toString() + "|" + event.tag + "|" + event.data.toString()

    private fun extractPackage(data: Any?): String? {
        val values = when (data) {
            is Array<*> -> data.toList().asReversed()
            null -> emptyList()
            else -> listOf(data)
        }
        val componentPattern = Regex("([A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+)/")
        for (value in values) {
            val text = value as? String ?: continue
            val match = componentPattern.find(text) ?: continue
            return match.groupValues[1]
        }
        return null
    }

    private fun handleForegroundPackage(newPackage: String) {
        if (newPackage == lastForegroundPackage) return

        lastForegroundPackage = newPackage
        if (newPackage == packageName ||
            newPackage == homePackage ||
            newPackage == SYSTEM_UI_PACKAGE
        ) return

        // One button covers the entire foreground session until the user chooses
        // to restore. Switching apps while dimmed does not replace the saved value.
        if (brightnessDimmed || BrightnessController.hasPendingRestore(this)) {
            brightnessDimmed = true
            showRestoreButton()
            return
        }

        if (!BrightnessController.dim(this)) {
            saveError("修改亮度失败，请检查 WRITE_SETTINGS 授权")
            return
        }

        brightnessDimmed = true
        showRestoreButton()
        saveError("")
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
            textSize = 15f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(12), dp(24), dp(12))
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
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(88)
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
        val restored = BrightnessController.restore(this)
        if (!restored) {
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
        if (restoreBrightness) {
            BrightnessController.restore(this)
        }
        brightnessDimmed = BrightnessController.hasPendingRestore(this)
        removeRestoreButton()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean(KEY_RUNNING, false)
            .apply()
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onDestroy() {
        stopMonitoring(restoreBrightness = true)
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
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString(KEY_ERROR, message)
            .apply()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "PageGate 应用监听",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "监听应用切换并提供手动亮度恢复按钮"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }

    private fun buildNotification(message: String): Notification {
        val stopIntent = Intent(this, AppMonitorService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1229,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("PageGate-202612151228")
            .setContentText(message)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                Notification.Action.Builder(
                    null,
                    "停止监听",
                    stopPendingIntent
                ).build()
            )
            .build()
    }

    private fun updateNotification(message: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(message))
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
