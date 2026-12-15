package com.nkj97721.pagegate.d202612151303

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BrightnessRecoveryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == Intent.ACTION_BOOT_COMPLETED) {
            BrightnessController.restore(context)
        }
    }
}
