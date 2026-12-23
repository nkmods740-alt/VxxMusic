package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.example.data.AppManagerHelper
import com.example.data.SecurityLogStore
import com.example.data.VxxPrefs
import com.example.security.BiometricHelper
import com.example.security.IntruderCameraHelper
import com.example.security.SecurityManager
import com.example.service.AppLockMonitorService
import com.example.ui.PinAuthHelper

class SetupWizardActivity : AppCompatActivity() {

    private lateinit var prefs: VxxPrefs
    private lateinit var sec: SecurityManager
    private lateinit var logs: SecurityLogStore
    private lateinit var stepsContainer: LinearLayout

    private val notifLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshSteps() }

    private val cameraLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val camOk = results[Manifest.permission.CAMERA] == true || IntruderCameraHelper.hasCameraPermission(this)
        if (camOk) {
            prefs.setIntruderSelfieEnabled(true)
            logs.addLog(SecurityLogStore.LEVEL_INFO, "Intruder Selfie enabled (Gallery: Pictures/VxxLock)")
            Toast.makeText(this, "Intruder Selfie ON — saves to Gallery.", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Camera permission denied.", Toast.LENGTH_SHORT).show()
        }
        refreshSteps()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = VxxPrefs(this)
        prefs.applyTheme()
        super.onCreate(savedInstanceState)
        sec = SecurityManager(this)
        logs = SecurityLogStore(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_setup_wizard)

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.wizard_root)) { v, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(sysBars.left, sysBars.top, sysBars.right, sysBars.bottom)
            insets
        }

        stepsContainer = findViewById(R.id.wizard_steps_container)

        findViewById<TextView>(R.id.btn_wizard_finish).setOnClickListener {
            prefs.setSetupWizardDone(true)
            if (sec.isPinSet && AppManagerHelper.hasUsageAccessPermission(this) && prefs.lockedPackages.isNotEmpty()) {
                prefs.setMonitorEnabled(true)
                AppLockMonitorService.startIfPermitted(this)
            }
            logs.addLog(SecurityLogStore.LEVEL_INFO, "Setup Wizard completed")
            if (intent.getBooleanExtra(EXTRA_LAUNCH_MAIN, false)) {
                startActivity(Intent(this, MainActivity::class.java))
            }
            finish()
        }

        refreshSteps()
    }

    override fun onResume() {
        super.onResume()
        refreshSteps()
    }

    private fun refreshSteps() {
        stepsContainer.removeAllViews()
        val pinDone = sec.isPinSet
        val bioReady = BiometricHelper.canUseBiometric(this)
        val bioLabel = if (!bioReady) {
            BiometricHelper.getAvailabilityLabel(this)
        } else if (prefs.isBiometricEnabled) {
            "ENABLED"
        } else {
            "OFF"
        }
        val usageDone = AppManagerHelper.hasUsageAccessPermission(this)
        val overlayDone = AppManagerHelper.hasOverlayPermission(this)
        val batteryDone = AppManagerHelper.isBatteryOptimizationIgnored(this)
        val notifDone = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        val camDone = prefs.isIntruderSelfieEnabled && IntruderCameraHelper.hasCameraPermission(this)

        val inflater = LayoutInflater.from(this)
        val steps = listOf(
            WizardStep(R.drawable.ic_setting_pin, "Create Owner PIN", if (pinDone) "DONE · PBKDF2-SHA256 active" else "REQUIRED · Tap to set 4–8 digit PIN", pinDone) {
                PinAuthHelper.showCreatePinFlow(this) { refreshSteps() }
            },
            WizardStep(R.drawable.ic_fingerprint, "Fingerprint / Biometric", "Sensor: $bioLabel (tap to toggle)", bioReady && prefs.isBiometricEnabled) {
                val next = !prefs.isBiometricEnabled
                prefs.setBiometricEnabled(next)
                Toast.makeText(this, "Biometric unlock ${if (next) "enabled" else "disabled"}.", Toast.LENGTH_SHORT).show()
                refreshSteps()
            },
            WizardStep(R.drawable.ic_camera, "Intruder Selfie (Gallery)", if (camDone) "ON · Saves wrong-PIN photos to Pictures/VxxLock" else "OPTIONAL · Enable camera for wrong-PIN capture", camDone) {
                if (camDone) {
                    prefs.setIntruderSelfieEnabled(false)
                    refreshSteps()
                } else {
                    val perms = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                        arrayOf(Manifest.permission.CAMERA, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    } else {
                        arrayOf(Manifest.permission.CAMERA)
                    }
                    cameraLauncher.launch(perms)
                }
            },
            WizardStep(R.drawable.ic_alert_shield, "Usage Access Permission", if (usageDone) "GRANTED · Detects locked apps" else "NEEDED · Enable in system settings", usageDone) {
                openSafe(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            },
            WizardStep(R.drawable.ic_layers, "Overlay Permission", if (overlayDone) "GRANTED · Reliable lock launch" else "RECOMMENDED · Display over other apps", overlayDone) {
                openSafe(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            },
            WizardStep(R.drawable.ic_battery, "Unrestricted Battery", if (batteryDone) "GRANTED · Monitor won't be killed" else "RECOMMENDED · Exempt from Doze kills", batteryDone) {
                openSafe(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            },
            WizardStep(R.drawable.ic_notifications, "Notifications (Android 13+)", if (notifDone) "GRANTED · Monitor status visible" else "NEEDED · Allow foreground notification", notifDone) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        )

        steps.forEach { step ->
            val row = inflater.inflate(R.layout.item_setting_row, stepsContainer, false)
            val iconView = row.findViewById<ImageView>(R.id.setting_icon)
            iconView.setImageResource(if (step.done) R.drawable.ic_check else step.iconRes)
            iconView.contentDescription = step.title
            iconView.setColorFilter(
                ContextCompat.getColor(this, if (step.done) R.color.vxx_accent_on else R.color.vxx_accent_ink)
            )
            iconView.setBackgroundResource(if (step.done) R.drawable.bg_neon_button else R.drawable.bg_badge_active)
            row.findViewById<TextView>(R.id.setting_title).text = step.title
            row.findViewById<TextView>(R.id.setting_summary).text = step.summary
            row.setOnClickListener { step.onClick() }
            stepsContainer.addView(row)
        }
    }

    private fun openSafe(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "Settings screen unavailable on this device.", Toast.LENGTH_SHORT).show()
        }
    }

    private data class WizardStep(
        val iconRes: Int,
        val title: String,
        val summary: String,
        val done: Boolean,
        val onClick: () -> Unit
    )

    companion object {
        const val EXTRA_LAUNCH_MAIN = "extra_launch_main"
    }
}
