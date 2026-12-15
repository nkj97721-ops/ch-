package com.nkj97721.pagegate.d202612151157

import android.content.ComponentName
import android.content.Context
import android.provider.Settings

/**
 * Saves the original brightness before dimming and keeps the snapshot on disk
 * until both brightness and brightness mode have been restored successfully.
 */
object BrightnessController {
    private const val PREFS = "pagegate_brightness_snapshot"
    private const val KEY_ACTIVE = "active"
    private const val KEY_MODE = "mode"
    private const val KEY_VALUE = "value"
    private const val DIM_VALUE = 1

    fun dim(context: Context): Boolean {
        if (!Settings.System.canWrite(context)) return false

        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_ACTIVE, false)) {
            val mode = Settings.System.getInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
            val value = Settings.System.getInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                128
            )
            val saved = prefs.edit()
                .putInt(KEY_MODE, mode)
                .putInt(KEY_VALUE, value)
                .putBoolean(KEY_ACTIVE, true)
                .commit()
            if (!saved) return false
        }

        val modeOk = Settings.System.putInt(
            context.contentResolver,
            Settings.System.SCREEN_BRIGHTNESS_MODE,
            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
        )
        val valueOk = Settings.System.putInt(
            context.contentResolver,
            Settings.System.SCREEN_BRIGHTNESS,
            DIM_VALUE
        )
        if (!modeOk || !valueOk) {
            restore(context)
            return false
        }
        return true
    }

    fun restore(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_ACTIVE, false)) return true
        if (!Settings.System.canWrite(context)) return false

        return try {
            val originalValue = prefs.getInt(KEY_VALUE, 128).coerceIn(1, 255)
            val originalMode = prefs.getInt(
                KEY_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )

            val valueOk = Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                originalValue
            )
            val modeOk = Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                originalMode
            )

            if (valueOk && modeOk) {
                prefs.edit().clear().commit()
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    fun hasPendingRestore(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ACTIVE, false)

    fun isAccessibilityServiceEnabled(context: Context): Boolean {
        val target = ComponentName(context, PageLoadAccessibilityService::class.java)
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        return enabled.split(':').any {
            ComponentName.unflattenFromString(it) == target
        }
    }
}
