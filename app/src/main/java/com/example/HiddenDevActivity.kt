package com.example

import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.example.data.VxxPrefs
import com.example.security.SecurityManager
import com.example.service.AlertTileService
import com.example.service.AppLockMonitorService
import com.example.ui.PinAuthHelper
import com.example.ui.VxxDialog

/**
 * Hidden Developer Recovery Console unlocked by tapping Version 7 times in About Me.
 * Verifies recovery key strictly against a salted PBKDF2-HMAC-SHA256 digest and
 * never reveals existing PINs or embeds plaintext recovery credentials.
 */
class HiddenDevActivity : AppCompatActivity() {

    private lateinit var sec: SecurityManager
    private lateinit var prefs: VxxPrefs
    private var isAuthorized = false

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = VxxPrefs(this)
        prefs.applyTheme()
        super.onCreate(savedInstanceState)
        sec = SecurityManager(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_hidden_dev)

        val root = findViewById<View>(R.id.hidden_dev_root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(sysBars.left, sysBars.top, sysBars.right, sysBars.bottom)
            insets
        }

        findViewById<ImageButton>(R.id.btn_dev_back).setOnClickListener { finish() }

        val authSection = findViewById<LinearLayout>(R.id.dev_auth_section)
        val actionsSection = findViewById<LinearLayout>(R.id.dev_actions_section)
        val inputKey = findViewById<EditText>(R.id.input_recovery_key)
        val tvError = findViewById<TextView>(R.id.dev_auth_error)
        val tvFingerprint = findViewById<TextView>(R.id.dev_fingerprint_text)
        val btnVerify = findViewById<TextView>(R.id.btn_verify_recovery)

        val initialWait = sec.devLockoutRemainingSeconds
        if (initialWait > 0) {
            tvError.text = "Recovery locked. Retry in ${initialWait}s."
        }

        val logs = com.example.data.SecurityLogStore(this)
        btnVerify.setOnClickListener {
            val entered = inputKey.text?.toString().orEmpty()
            btnVerify.isEnabled = false
            tvError.text = "Verifying recovery key..."
            sec.verifyRecoveryKeyAsync(entered) { result ->
                if (isFinishing || isDestroyed) return@verifyRecoveryKeyAsync
                btnVerify.isEnabled = true
                when (result.status) {
                    SecurityManager.AuthResult.Status.SUCCESS -> {
                        isAuthorized = true
                        inputKey.text?.clear()
                        tvError.text = ""
                        authSection.visibility = View.GONE
                        actionsSection.visibility = View.VISIBLE
                        tvFingerprint.text = "KEY SLOT VERIFIED // DIGEST: ${sec.recoveryKeyFingerprint}"
                        logs.addLog(com.example.data.SecurityLogStore.LEVEL_INFO, "Hidden Recovery Console unlocked")
                    }
                    SecurityManager.AuthResult.Status.WRONG -> {
                        inputKey.text?.clear()
                        val left = (result.maxAttempts - result.attempts).coerceAtLeast(0)
                        tvError.text = "Invalid recovery key (${result.attempts}/${result.maxAttempts}). $left attempts left."
                        logs.addLog(com.example.data.SecurityLogStore.LEVEL_WARN, "Invalid recovery key attempt")
                    }
                    SecurityManager.AuthResult.Status.LOCKED_OUT -> {
                        inputKey.text?.clear()
                        tvError.text = "Recovery locked for brute-force protection. Wait ${result.lockoutSeconds}s."
                        logs.addLog(com.example.data.SecurityLogStore.LEVEL_ALERT, "Recovery console locked out (${result.lockoutSeconds}s)")
                    }
                    SecurityManager.AuthResult.Status.NO_PIN -> Unit
                }
            }
        }

        // Action 1: Disable Password (also unlocks ALL locked apps)
        findViewById<TextView>(R.id.btn_dev_disable_pin).setOnClickListener {
            if (!isAuthorized) return@setOnClickListener
            VxxDialog.showMessage(
                context = this,
                title = "DISABLE PASSWORD",
                message = "Remove the owner PIN and unlock all currently locked apps? You can set a new PIN anytime later.",
                positiveText = "DISABLE ALL",
                onPositive = {
                    val unlockedCount = prefs.lockedPackages.size
                    sec.clearPin()
                    prefs.clearAllLockedApps()
                    prefs.setMonitorEnabled(false)
                    prefs.setAlertEnabled(false)
                    com.example.data.LockSessionManager.clearAll()
                    AppLockMonitorService.stopService(this)
                    AlertTileService.requestTileSync(this)
                    logs.addLog(
                        com.example.data.SecurityLogStore.LEVEL_WARN,
                        "PIN disabled — lock removed from $unlockedCount app(s)"
                    )
                    Toast.makeText(
                        this,
                        "Password disabled. All locked apps unlocked.",
                        Toast.LENGTH_LONG
                    ).show()
                },
                negativeText = "CANCEL"
            )
        }

        // Action 2: Change Password Without Old Password
        findViewById<TextView>(R.id.btn_dev_change_pin).setOnClickListener {
            if (!isAuthorized) return@setOnClickListener
            PinAuthHelper.showCreatePinFlow(
                context = this,
                title = "RESET OWNER PIN",
                subtitle = "Set a new 4–8 digit PIN without the old password."
            ) {
                logs.addLog(com.example.data.SecurityLogStore.LEVEL_INFO, "PIN replaced via Recovery Console")
                Toast.makeText(this, "Owner PIN replaced securely.", Toast.LENGTH_SHORT).show()
            }
        }

        // Action 3: Reset Security Settings
        findViewById<TextView>(R.id.btn_dev_reset_security).setOnClickListener {
            if (!isAuthorized) return@setOnClickListener
            VxxDialog.showMessage(
                context = this,
                title = "RESET SECURITY",
                message = "Reset Alert Mode, lock timeout, failed-attempt counters, and auto-lock preferences to defaults?",
                positiveText = "RESET",
                onPositive = {
                    prefs.resetSecuritySettingsOnly()
                    sec.resetSecurityCounters()
                    AlertTileService.requestTileSync(this)
                    AppLockMonitorService.updateNotificationIfRunning(this)
                    logs.addLog(com.example.data.SecurityLogStore.LEVEL_WARN, "Security settings reset via Recovery Console")
                    Toast.makeText(this, "Security settings reset to defaults.", Toast.LENGTH_SHORT).show()
                },
                negativeText = "CANCEL"
            )
        }
    }
}
