package com.example

import android.app.Dialog
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.data.SecurityLogStore
import com.example.data.VxxPrefs
import com.example.service.AlertTileService
import com.example.service.AppLockMonitorService
import com.example.ui.PinAuthHelper

/**
 * Lightweight PIN verification gate invoked by the Quick Settings Alert Tile so
 * Alert protection cannot be toggled from the shade without owner authentication.
 */
class AlertToggleAuthActivity : AppCompatActivity() {

    private var authDialog: Dialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        val prefs = VxxPrefs(this)
        prefs.applyTheme()
        super.onCreate(savedInstanceState)
        if (isFinishing || isDestroyed) return
        val nextState = !prefs.isAlertEnabled

        authDialog = PinAuthHelper.requirePin(
            context = this,
            title = if (nextState) "ENABLE ALERT MODE" else "DISABLE ALERT MODE",
            subtitle = "Owner PIN required to toggle Quick Settings Alert.",
            onCancel = { if (!isFinishing && !isDestroyed) finish() }
        ) {
            if (isFinishing || isDestroyed) return@requirePin
            prefs.setAlertEnabled(nextState)
            AlertTileService.requestTileSync(this)
            AppLockMonitorService.updateNotificationIfRunning(this)
            SecurityLogStore(this).addLog(
                if (nextState) SecurityLogStore.LEVEL_ALERT else SecurityLogStore.LEVEL_INFO,
                "Alert Mode ${if (nextState) "ENABLED" else "DISABLED"} via Quick Settings Tile"
            )
            Toast.makeText(
                applicationContext,
                "VxxLock Alert ${if (nextState) "ACTIVE" else "INACTIVE"}.",
                Toast.LENGTH_SHORT
            ).show()
            finish()
        }
        if (authDialog == null && !isFinishing) {
            finish()
        }
    }

    override fun onDestroy() {
        PinAuthHelper.dismissSafely(authDialog)
        authDialog = null
        super.onDestroy()
    }
}
