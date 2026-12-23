package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.data.VxxPrefs

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val prefs = VxxPrefs(context)
            val sec = com.example.security.SecurityManager(context)
            if (prefs.isMonitorEnabled && sec.isPinSet) {
                AppLockMonitorService.startIfPermitted(context)
            }
            AlertTileService.requestTileSync(context)
        }
    }
}
