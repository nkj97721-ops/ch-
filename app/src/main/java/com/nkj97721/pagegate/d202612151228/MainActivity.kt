package com.nkj97721.pagegate.d202612151228

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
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
            text = "PageGate-202612151228"
            textSize = 24f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, dp(18))
        })

        root.addView(TextView(this).apply {
            text = "打开任意其他 APP 时，自动把屏幕亮度降到最低。屏幕上会出现“恢复亮度”按钮；你决定什么时候恢复。点击后亮度恢复原值，按钮立即消失。不会自动计时恢复。"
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
        root.addView(actionButton("启动自动监听") { startMonitoring() })
        root.addView(actionButton("停止监听并恢复亮度") { stopMonitoring() })
        root.addView(actionButton("立即恢复亮度") { restoreNow() })

        root.addView(TextView(this).apply {
            text = "先点“复制 ADB 授权命令”，到你已有的命令行 APP 中执行，再回到这里启动监听。命令只授予本应用读取 Activity 事件、修改亮度和显示恢复按钮所需的权限。"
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

    private fun copyGrantCommands() {
        val commands = """
            pm grant $packageName android.permission.READ_LOGS
            appops set $packageName WRITE_SETTINGS allow
            appops set $packageName SYSTEM_ALERT_WINDOW allow
        """.trimIndent()
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("PageGate ADB 授权", commands))
        Toast.makeText(this, "授权命令已复制，到命令行 APP 执行", Toast.LENGTH_LONG).show()
    }

    private fun startMonitoring() {
        val missing = buildList {
            if (checkSelfPermission(Manifest.permission.READ_LOGS) !=
                PackageManager.PERMISSION_GRANTED
            ) add("READ_LOGS")
            if (!Settings.System.canWrite(this@MainActivity)) add("WRITE_SETTINGS")
            if (!Settings.canDrawOverlays(this@MainActivity)) add("SYSTEM_ALERT_WINDOW")
        }
        if (missing.isNotEmpty()) {
            Toast.makeText(
                this,
                "还缺少授权：" + missing.joinToString("、") + "。请先执行复制的命令。",
                Toast.LENGTH_LONG
            ).show()
            updateStatus()
            return
        }

        val intent = Intent(this, AppMonitorService::class.java)
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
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
        val serviceIntent = Intent(this, AppMonitorService::class.java).apply {
            action = AppMonitorService.ACTION_RESTORE
        }
        val running = getSharedPreferences("pagegate_monitor_state", MODE_PRIVATE)
            .getBoolean("running", false)
        if (running) {
            startService(serviceIntent)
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
        val readLogs = checkSelfPermission(Manifest.permission.READ_LOGS) ==
            PackageManager.PERMISSION_GRANTED
        val writeSettings = Settings.System.canWrite(this)
        val overlay = Settings.canDrawOverlays(this)
        val prefs = getSharedPreferences("pagegate_monitor_state", MODE_PRIVATE)
        val running = prefs.getBoolean("running", false)
        val error = prefs.getString("last_error", "").orEmpty()

        status.text = buildString {
            append("读取应用启动事件：")
            append(if (readLogs) "已授权" else "未授权")
            append("\n修改系统亮度：")
            append(if (writeSettings) "已授权" else "未授权")
            append("\n显示恢复按钮：")
            append(if (overlay) "已授权" else "未授权")
            append("\n自动监听：")
            append(if (running) "运行中" else "未启动")
            if (error.isNotBlank()) {
                append("\n状态：")
                append(error)
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                1228
            )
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
