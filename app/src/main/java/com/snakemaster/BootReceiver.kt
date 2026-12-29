package com.snakemaster

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == "android.intent.action.QUICKBOOT_POWERON" ||
            action == "com.snakemaster.RESTART_SERVICE"
        ) {
            val prefs = context.getSharedPreferences("snake-master", Context.MODE_PRIVATE)
            val keepBg = prefs.getBoolean(BackgroundConnectionService.KEY_BACKGROUND_ENABLED, false)
            if (keepBg) {
                try {
                    val serviceIntent = Intent(context, BackgroundConnectionService::class.java)
                    ContextCompat.startForegroundService(context, serviceIntent)
                } catch (_: Exception) {
                }
            }
        }
    }
}
