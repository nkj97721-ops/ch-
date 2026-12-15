package com.nkj97721.pagegate.d202612151228

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BrightnessRecoveryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == Intent.ACTION_BOOT_COMPLETED) {
            // A device reboot should never leave an old manual-dimming snapshot
            // waiting to be restored after boot.
            BrightnessController.restore(context)
        }
    }
}
