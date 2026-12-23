package com.example.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.example.AlertToggleAuthActivity
import com.example.data.VxxPrefs

/**
 * Android Quick Settings Tile (API 24+) allowing users to add a VxxLock Alert
 * shortcut in the notification shade. Handles keyguard unlocking on Android 7–17
 * and always verifies owner authentication before toggling Alert status.
 */
class AlertTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val launch = {
            val intent = Intent(this, AlertToggleAuthActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val pi = PendingIntent.getActivity(
                        this,
                        201,
                        intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    startActivityAndCollapse(pi)
                } else {
                    launchTileActivityLegacy(intent)
                }
            } catch (_: Exception) {
            }
        }

        if (isLocked) {
            unlockAndRun { launch() }
        } else {
            launch()
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun launchTileActivityLegacy(intent: Intent) {
        // Used strictly on API 24–33; API 34+ calls startActivityAndCollapse(PendingIntent).
        startActivityAndCollapse(intent)
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val enabled = VxxPrefs(this).isAlertEnabled
        tile.state = if (enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = if (enabled) "Alert: ON" else "Alert: OFF"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = "VxxLock"
        }
        tile.updateTile()
    }

    companion object {
        fun requestTileSync(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                try {
                    requestListeningState(
                        context,
                        ComponentName(context, AlertTileService::class.java)
                    )
                } catch (ignored: Exception) {
                    // Tile may not be added to Quick Settings yet
                }
            }
        }
    }
}
