package com.nkj97721.pagegate.d202612151228

import android.content.Context
import android.provider.Settings

/**
 * Stores the exact pre-dim brightness and mode, then restores both on request.
 */
object BrightnessController {
    private const val PREFS = "pagegate_manual_brightness"
    private const val KEY_ACTIVE = "active"
    private const val KEY_MODE = "mode"
    private const val KEY_VALUE = "value"

    fun hasWriteSettingsPermission(context: Context): Boolean =
        Settings.System.canWrite(context)

    fun dim(context: Context): Boolean {
        if (!hasWriteSettingsPermission(context)) return false

        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_ACTIVE, false)) {
            val resolver = context.contentResolver
            val originalMode = Settings.System.getInt(
                resolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
            val originalValue = Settings.System.getInt(
                resolver,
                Settings.System.SCREEN_BRIGHTNESS,
                128
            ).coerceIn(1, 255)

            if (!prefs.edit()
                    .putInt(KEY_MODE, originalMode)
                    .putInt(KEY_VALUE, originalValue)
                    .putBoolean(KEY_ACTIVE, true)
                    .commit()
            ) return false
        }

        return try {
            val modeOk = Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
            val valueOk = Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                1
            )
            if (modeOk && valueOk) {
                true
            } else {
                restore(context)
                false
            }
        } catch (_: SecurityException) {
            restore(context)
            false
        }
    }

    fun restore(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_ACTIVE, false)) return true
        if (!hasWriteSettingsPermission(context)) return false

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
}
