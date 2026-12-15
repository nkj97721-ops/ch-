package com.nkj97721.pagegate.d202612151157

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // If the accessibility service is off, restore any snapshot left behind.
        if (!BrightnessController.isAccessibilityServiceEnabled(this)) {
            BrightnessController.restore(this)
        }

        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = 0

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(36), dp(24), dp(24))
            setBackgroundColor(Color.BLACK)
        }

        val title = TextView(this).apply {
            text = "PageGate-202612151157"
            textSize = 23f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, dp(18))
        }
        root.addView(title)

        val description = TextView(this).apply {
            text = "打开其他 APP 时尝试把屏幕亮度降到最低；窗口和页面内容连续 850ms 没有变化后恢复原亮度。\n\n这是一种页面稳定判断，不代表 APP 内部网络加载已完成。单次降亮最长 6 秒，避免亮度长时间停留在最低。"
            textSize = 15f
            setTextColor(Color.LTGRAY)
            setLineSpacing(dp(5).toFloat(), 1f)
        }
        root.addView(description)

        status = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.WHITE)
            setPadding(0, dp(28), 0, dp(20))
        }
        root.addView(status)

        root.addView(actionButton("授权修改系统亮度") {
            if (Settings.System.canWrite(this)) {
                Toast.makeText(this, "已经获得亮度修改权限", Toast.LENGTH_SHORT).show()
            } else {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                )
            }
        })

        root.addView(actionButton("打开无障碍设置并启用 PageGate") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })

        root.addView(actionButton("立即恢复原亮度") {
            val restored = BrightnessController.restore(this)
            Toast.makeText(
                this,
                if (restored) "已恢复或无需恢复" else "恢复失败，请检查修改系统设置权限",
                Toast.LENGTH_LONG
            ).show()
            updateStatus()
        })

        val note = TextView(this).apply {
            text = "无需屏幕录制权限。只监听窗口事件，不读取页面文字，不截屏。"
            textSize = 13f
            setTextColor(Color.GRAY)
            setPadding(0, dp(18), 0, 0)
        }
        root.addView(note)

        setContentView(root)
        updateStatus()
    }

    override fun onResume() {
        super.onResume()
        if (::status.isInitialized) {
            if (!BrightnessController.isAccessibilityServiceEnabled(this)) {
                BrightnessController.restore(this)
            }
            updateStatus()
        }
    }

    private fun updateStatus() {
        val accessibilityEnabled = BrightnessController.isAccessibilityServiceEnabled(this)
        val writeEnabled = Settings.System.canWrite(this)
        status.text = buildString {
            append("无障碍服务：")
            append(if (accessibilityEnabled) "已启用" else "未启用")
            append("\n修改系统亮度：")
            append(if (writeEnabled) "已授权" else "未授权")
            append("\n自动恢复记录：")
            append(if (BrightnessController.hasPendingRestore(this@MainActivity)) "存在" else "无")
            append("\n\n")
            append(
                if (accessibilityEnabled && writeEnabled) {
                    "已具备运行条件"
                } else {
                    "请完成上面两项授权"
                }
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
