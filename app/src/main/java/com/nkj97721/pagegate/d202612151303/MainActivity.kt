package com.nkj97721.pagegate.d202612151303

import android.Manifest
import android.app.Activity
import android.app.AppOpsManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = 0

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(32), dp(24), dp(24))
            setBackgroundColor(Color.BLACK)
        }

        root.addView(TextView(this).apply {
            text = "PageGate-202612151303"
            textSize = 24f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, dp(18))
        })

        root.addView(TextView(this).apply {
            text = "打开第三方 APP 时自动降低亮度；退出第三方 APP 回到系统应用、桌面或 PageGate 时恢复原亮度。恢复亮度按键是悬浮窗，会显示在其他 APP 上方并位于屏幕正中央。"
            textSize = 15f
            setTextColor(Color.LTGRAY)
            setLineSpacing(dp(5).toFloat(), 1f)
        })

        status = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.WHITE)
            setLineSpacing(dp(4).toFloat(), 1f)
            setPadding(0, dp(22), 0, dp(18))
        }
        root.addView(status)
        root.addView(actionButton("复制 ADB 授权命令") { copyGrantCommands() })
        root.addView(actionButton("打开悬浮窗授权设置") { openOverlaySettings() })
        root.addView(actionButton("启动自动监听") { startMonitoring() })
        root.addView(actionButton("停止监听并恢复亮度") { stopMonitoring() })
        root.addView(actionButton("立即恢复亮度") { restoreNow() })

        root.addView(TextView(this).apply {
            text = "前台判断只采用 Android 应用切换事件，不再用最近使用记录覆盖真正的前台 APP，避免误把 PageGate 当成当前应用。"
            textSize = 13f
            setTextColor(Color.GRAY)
            setPadding(0, dp(16), 0, 0)
        })

        setContentView(root)
        requestNotificationPermissionIfNeeded()
        updateStatus()
    }

    override fun onResume() {
        super.onResume()
        if (::status.isInitialized) updateStatus()
    }

    private fun hasUsageAccess(): Boolean {
        val granted = checkSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) ==
            PackageManager.PERMISSION_GRANTED
        val appOps = getSystemService(APP_OPS_SERVICE) as AppOpsManager
        val mode = appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        return granted || mode == AppOpsManager.MODE_ALLOWED
    }

    private fun copyGrantCommands() {
        val commands = """
            pm grant $packageName android.permission.PACKAGE_USAGE_STATS
            appops set $packageName GET_USAGE_STATS allow
            appops set $packageName WRITE_SETTINGS allow
            appops set $packageName SYSTEM_ALERT_WINDOW allow
        """.trimIndent()
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("PageGate ADB 授权", commands))
        Toast.makeText(this, "ADB 授权命令已复制，请到命令行 APP 执行", Toast.LENGTH_LONG).show()
    }

    private fun openOverlaySettings() {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (error: Exception) {
            Toast.makeText(this, "无法打开悬浮窗授权页：" + (error.message ?: ""), Toast.LENGTH_LONG).show()
        }
    }

    private fun startMonitoring() {
        val missing = buildList {
            if (!hasUsageAccess()) add("使用情况访问")
            if (!Settings.System.canWrite(this@MainActivity)) add("修改系统亮度")
            if (!Settings.canDrawOverlays(this@MainActivity)) add("悬浮窗")
        }
        if (missing.isNotEmpty()) {
            Toast.makeText(
                this,
                "还缺少授权：" + missing.joinToString("、") + "。请打开对应设置或重新执行 ADB 命令。",
                Toast.LENGTH_LONG
            ).show()
            updateStatus()
            return
        }

        try {
            val intent = Intent(this, AppMonitorService::class.java)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
            Toast.makeText(this, "自动监听已启动", Toast.LENGTH_SHORT).show()
        } catch (error: Exception) {
            Toast.makeText(
                this,
                "启动失败：" + (error.message ?: error.javaClass.simpleName),
                Toast.LENGTH_LONG
            ).show()
        }
        updateStatus()
    }

    private fun stopMonitoring() {
        startService(Intent(this, AppMonitorService::class.java).apply {
            action = AppMonitorService.ACTION_STOP
        })
        updateStatus()
    }

    private fun restoreNow() {
        val running = getSharedPreferences("pagegate_monitor_state", MODE_PRIVATE)
            .getBoolean("running", false)
        if (running) {
            startService(Intent(this, AppMonitorService::class.java).apply {
                action = AppMonitorService.ACTION_RESTORE
            })
        } else {
            val restored = BrightnessController.restore(this)
            Toast.makeText(
                this,
                if (restored) "亮度已恢复或无需恢复" else "恢复失败，请检查授权",
                Toast.LENGTH_LONG
            ).show()
        }
        updateStatus()
    }

    private fun updateStatus() {
        val usage = hasUsageAccess()
        val write = Settings.System.canWrite(this)
        val overlay = Settings.canDrawOverlays(this)
        val prefs = getSharedPreferences("pagegate_monitor_state", MODE_PRIVATE)
        val running = prefs.getBoolean("running", false)
        val error = prefs.getString("last_error", "").orEmpty()
        val lastPackage = prefs.getString("last_package", "").orEmpty()

        status.text = buildString {
            append("应用前台事件访问：")
            append(if (usage) "已授权" else "未授权")
            append("\\n修改系统亮度：")
            append(if (write) "已授权" else "未授权")
            append("\\n显示其他 APP 上层悬浮按键：")
            append(if (overlay) "已授权" else "未授权")
            append("\\n自动监听：")
            append(if (running) "运行中" else "未启动")
            if (lastPackage.isNotBlank()) {
                append("\\n最近识别到：")
                append(lastPackage)
            }
            if (error.isNotBlank()) {
                append("\\n状态：")
                append(error)
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1303)
        }
    }

    private fun actionButton(label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { action() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(10)
            }
        }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
