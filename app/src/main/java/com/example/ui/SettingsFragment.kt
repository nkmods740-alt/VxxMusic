package com.example.ui

import android.Manifest
import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.example.AboutMeActivity
import com.example.LockScreenActivity
import com.example.MainActivity
import com.example.R
import com.example.SecurityLogsActivity
import com.example.SetupWizardActivity
import com.example.data.AppManagerHelper
import com.example.data.LockSessionManager
import com.example.data.SecurityLogStore
import com.example.data.VxxPrefs
import com.example.security.BiometricHelper
import com.example.security.IntruderCameraHelper
import com.example.security.SecurityManager
import com.example.service.AlertTileService
import com.example.service.AppLockMonitorService

class SettingsFragment : Fragment() {

    private lateinit var prefs: VxxPrefs
    private lateinit var sec: SecurityManager
    private lateinit var containerLayout: LinearLayout
    private lateinit var tvSubtitle: TextView

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val ctx = context ?: return@registerForActivityResult
        val msg = if (granted) "Notification permission granted." else "Notification permission denied."
        Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
    }

    private val cameraPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val ctx = context ?: return@registerForActivityResult
        val granted = results[Manifest.permission.CAMERA] == true || IntruderCameraHelper.hasCameraPermission(ctx)
        if (granted) {
            prefs.setIntruderSelfieEnabled(true)
            SecurityLogStore(ctx).addLog(SecurityLogStore.LEVEL_INFO, "Intruder Selfie enabled (Gallery: Pictures/VxxLock)")
            Toast.makeText(ctx, "Intruder Selfie ON — saves to Gallery (Pictures/VxxLock).", Toast.LENGTH_LONG).show()
        } else {
            prefs.setIntruderSelfieEnabled(false)
            Toast.makeText(ctx, "Camera permission denied. Feature remains OFF.", Toast.LENGTH_SHORT).show()
        }
        if (::containerLayout.isInitialized) rebuildSettings()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_settings, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        prefs = VxxPrefs(requireContext())
        sec = SecurityManager(requireContext())
        containerLayout = view.findViewById(R.id.settings_list_container)
        tvSubtitle = view.findViewById(R.id.settings_subtitle)
        rebuildSettings()
    }

    override fun onResume() {
        super.onResume()
        if (::containerLayout.isInitialized) rebuildSettings()
    }

    private fun rebuildSettings() {
        containerLayout.removeAllViews()
        tvSubtitle.text = "${prefs.customAppName} v${getString(R.string.app_version)} // ${getString(R.string.dev_name)}"

        val iconLabel = when (prefs.activeIconAlias) {
            VxxPrefs.ICON_CALC -> "Stealth Calc (SysCalc)"
            VxxPrefs.ICON_TERMINAL -> "Cyber Terminal (VxShell)"
            VxxPrefs.ICON_NOTES -> "Stealth Notes (SecNotes)"
            else -> "VxxLock Shield (Default)"
        }
        val themeLabel = when (prefs.themeMode) {
            VxxPrefs.THEME_LIGHT -> "Light (#FFFFFF / #85FF85)"
            VxxPrefs.THEME_NIGHT -> "Night (#252525 / #85FF85)"
            else -> "System Default"
        }

        val items = listOf(
            SettingEntry(R.drawable.ic_setting_icon, "Change App Icon", "Active: $iconLabel") { showIconPicker() },
            SettingEntry(R.drawable.ic_setting_name, "Change App Name", "Display: ${prefs.customAppName}") { showRenameDialog() },
            SettingEntry(R.drawable.ic_setting_theme, "Themes", "Mode: $themeLabel") { showThemePicker() },
            SettingEntry(R.drawable.ic_setting_pin, "Change PIN Password", if (sec.isPinSet) "PIN active (auto-unlock · PBKDF2)" else "No PIN set yet — tap to create") { changePinFlow() },
            SettingEntry(R.drawable.ic_setting_about, "About Me", "Version ${getString(R.string.app_version)} · Developer info & hidden tools") {
                startActivity(Intent(requireContext(), AboutMeActivity::class.java))
            },
            SettingEntry(R.drawable.ic_setting_update, "Check New Updates", "Current build: v${getString(R.string.app_version)}") { showUpdateDialog() },
            SettingEntry(R.drawable.ic_setting_privacy, "Privacy Policy", "100% local · Zero cloud tracking") { showPrivacyPolicy() },
            SettingEntry(R.drawable.ic_setting_dev, "Developer Information", "NawabKingMods · YouTube & Telegram") { showDevInfoDialog() },
            SettingEntry(
                R.drawable.ic_alert_shield,
                "Security Settings",
                "Timeout: ${prefs.timeoutLabel} · Alert: ${if (prefs.isAlertEnabled) "ON" else "OFF"} · Monitor: ${if (prefs.isMonitorEnabled) "ON" else "OFF"}"
            ) { showSecuritySettings() },
            SettingEntry(R.drawable.ic_setting_reset, "Reset Settings", "Restore defaults (PIN protected)") { showResetDialog() }
        )

        val inflater = LayoutInflater.from(requireContext())
        items.forEach { entry ->
            val row = inflater.inflate(R.layout.item_setting_row, containerLayout, false)
            val iconView = row.findViewById<ImageView>(R.id.setting_icon)
            iconView.setImageResource(entry.iconRes)
            iconView.contentDescription = entry.title
            row.findViewById<TextView>(R.id.setting_title).text = entry.title
            row.findViewById<TextView>(R.id.setting_summary).text = entry.summary
            row.setOnClickListener { entry.onClick() }
            containerLayout.addView(row)
        }
    }

    private fun showIconPicker() {
        val ctx = context ?: return
        val dialog = Dialog(ctx).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }
        PinAuthHelper.attachAutoDismiss(ctx, dialog)
        val view = LayoutInflater.from(ctx).inflate(R.layout.dialog_icon_picker, null)
        dialog.setContentView(view)

        val entries = listOf(
            Triple(view.findViewById<LinearLayout>(R.id.icon_card_default), VxxPrefs.ICON_DEFAULT, "VxxLock Shield"),
            Triple(view.findViewById<LinearLayout>(R.id.icon_card_calc), VxxPrefs.ICON_CALC, "SysCalc"),
            Triple(view.findViewById<LinearLayout>(R.id.icon_card_terminal), VxxPrefs.ICON_TERMINAL, "VxShell"),
            Triple(view.findViewById<LinearLayout>(R.id.icon_card_notes), VxxPrefs.ICON_NOTES, "SecNotes")
        )
        val current = prefs.activeIconAlias
        entries.forEach { (card, key, label) ->
            if (key == current) {
                card.setBackgroundResource(R.drawable.bg_outlined_neon)
            }
            card.setOnClickListener {
                AppManagerHelper.switchLauncherIcon(ctx, key)
                SecurityLogStore(ctx).addLog(SecurityLogStore.LEVEL_INFO, "Launcher icon switched to $label")
                PinAuthHelper.dismissSafely(dialog)
                if (isAdded) rebuildSettings()
                Toast.makeText(
                    ctx.applicationContext,
                    "Launcher icon updated to $label. Launcher may take a moment to refresh.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
        if (activity?.isFinishing == true || activity?.isDestroyed == true) return
        try {
            dialog.show()
            dialog.window?.setLayout(
                (resources.displayMetrics.widthPixels * 0.90).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        } catch (_: Exception) {
        }
    }

    private fun showRenameDialog() {
        VxxDialog.showInput(
            context = requireContext(),
            title = "CHANGE APP NAME",
            message = "Updates your in-app display title immediately. To change the home screen label, pick an alias under Change App Icon.",
            initialValue = prefs.customAppName,
            hint = "Enter app name",
            positiveText = "SAVE"
        ) { name ->
            if (!isAdded) return@showInput
            val safeCtx = context ?: return@showInput
            prefs.setCustomAppName(if (name.isEmpty()) VxxPrefs.DEFAULT_APP_NAME else name)
            rebuildSettings()
            Toast.makeText(safeCtx, "App name updated.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showThemePicker() {
        val labels = listOf("Light (#FFFFFF / #85FF85)", "Night (#252525 / #85FF85)", "System Default")
        val values = listOf(VxxPrefs.THEME_LIGHT, VxxPrefs.THEME_NIGHT, VxxPrefs.THEME_SYSTEM)
        val current = values.indexOf(prefs.themeMode).coerceAtLeast(1)

        VxxDialog.showSingleChoice(
            context = requireContext(),
            title = "SELECT THEME",
            items = labels,
            selectedIndex = current
        ) { which ->
            prefs.setThemeMode(values[which])
            prefs.applyTheme()
        }
    }

    private fun changePinFlow() {
        if (!sec.isPinSet) {
            PinAuthHelper.showCreatePinFlow(requireContext()) {
                rebuildSettings()
            }
        } else {
            PinAuthHelper.requirePin(
                context = requireContext(),
                title = "VERIFY CURRENT PIN",
                subtitle = "Confirm your existing PIN before changing it."
            ) {
                PinAuthHelper.showCreatePinFlow(
                    context = requireContext(),
                    title = "SET NEW PIN",
                    subtitle = "Choose a new 4–8 digit numeric PIN."
                ) {
                    rebuildSettings()
                }
            }
        }
    }

    private fun showUpdateDialog() {
        VxxDialog.showMessage(
            context = requireContext(),
            title = "CHECK NEW UPDATES",
            message = "Installed Version: VxxLock v${getString(R.string.app_version)}\n" +
                "Channel: Official Local Release\n\n" +
                "VxxLock operates offline without background telemetry. Visit NawabKingMods on Telegram or YouTube to check for newer releases.",
            positiveText = "TELEGRAM",
            onPositive = { openUrl(getString(R.string.dev_telegram_url)) },
            neutralText = "YOUTUBE",
            onNeutral = { openUrl(getString(R.string.dev_youtube_url)) },
            negativeText = "CLOSE"
        )
    }

    private fun showPrivacyPolicy() {
        VxxDialog.showMessage(
            context = requireContext(),
            title = "PRIVACY POLICY",
            message = getString(R.string.privacy_policy_body),
            positiveText = "OK",
            scrollable = true
        )
    }

    private fun showDevInfoDialog() {
        VxxDialog.showMessage(
            context = requireContext(),
            title = "DEVELOPER INFO",
            message = "Developer : NawabKingMods\n" +
                "Project   : VxxLock (v${getString(R.string.app_version)})\n" +
                "Package   : ${requireContext().packageName}\n" +
                "YouTube   : ${getString(R.string.dev_youtube)}\n" +
                "Telegram  : ${getString(R.string.dev_telegram)}",
            positiveText = "YOUTUBE",
            onPositive = { openUrl(getString(R.string.dev_youtube_url)) },
            neutralText = "TELEGRAM",
            onNeutral = { openUrl(getString(R.string.dev_telegram_url)) },
            negativeText = "CLOSE"
        )
    }

    private fun showSecuritySettings() {
        val ctx = requireContext()
        val usageOk = AppManagerHelper.hasUsageAccessPermission(ctx)
        val overlayOk = AppManagerHelper.hasOverlayPermission(ctx)
        val batteryOk = AppManagerHelper.isBatteryOptimizationIgnored(ctx)
        val camOk = IntruderCameraHelper.hasCameraPermission(ctx)
        val bioStatus = BiometricHelper.getAvailabilityLabel(ctx)
        val logsCount = SecurityLogStore(ctx).count

        val options = listOf(
            R.drawable.ic_lock_closed to "App Lock Monitor: ${if (prefs.isMonitorEnabled) "ENABLED" else "DISABLED"}",
            R.drawable.ic_warning_alert to "Alert Mode (PIN): ${if (prefs.isAlertEnabled) "ACTIVE" else "INACTIVE"}",
            R.drawable.ic_camera to "Alert Intruder Selfie: ${if (prefs.isIntruderSelfieEnabled && camOk) "ON" else "OFF"}",
            R.drawable.ic_fingerprint to "Biometric Unlock: ${if (prefs.isBiometricEnabled) "ON" else "OFF"} ($bioStatus)",
            R.drawable.ic_terminal to "Security Audit Logs ($logsCount events)",
            R.drawable.ic_setting_pin to "Lock Timeout: ${prefs.timeoutLabel}",
            R.drawable.ic_alert_shield to "Failed Attempt Limit: ${prefs.maxFailedAttempts} attempts",
            R.drawable.ic_lock_closed to "Auto-Lock After Screen Off: ${if (prefs.isAutoLockOnScreenOff) "ON" else "OFF"}",
            R.drawable.ic_setting_privacy to "System Apps Protection: ALWAYS EXCLUDED",
            R.drawable.ic_keyboard_toggle to "Keyboard Haptics: ${if (prefs.isHapticEnabled) "ON" else "OFF"}",
            R.drawable.ic_alert_shield to "Usage Access: ${if (usageOk) "GRANTED" else "TAP TO GRANT"}",
            R.drawable.ic_layers to "Overlay Permission: ${if (overlayOk) "GRANTED" else "TAP TO GRANT"}",
            R.drawable.ic_battery to "Battery Optimization: ${if (batteryOk) "UNRESTRICTED" else "TAP TO EXEMPT"}",
            R.drawable.ic_notifications to "Notification Permission (Android 13+)",
            R.drawable.ic_setting_update to "First-Time Setup Wizard",
            R.drawable.ic_setting_icon to "Test Lock Screen Now"
        )

        VxxDialog.showMenu(ctx, "SECURITY SETTINGS", options) { which ->
            when (which) {
                0 -> toggleMonitorService()
                1 -> toggleAlertFromSettings()
                2 -> toggleIntruderSelfie()
                3 -> {
                    val next = !prefs.isBiometricEnabled
                    prefs.setBiometricEnabled(next)
                    SecurityLogStore(ctx).addLog(
                        SecurityLogStore.LEVEL_INFO,
                        "Biometric unlock ${if (next) "enabled" else "disabled"}"
                    )
                    Toast.makeText(ctx, "Fingerprint unlock ${if (next) "ON" else "OFF"}.", Toast.LENGTH_SHORT).show()
                }
                4 -> startActivity(Intent(ctx, SecurityLogsActivity::class.java))
                5 -> pickLockTimeout()
                6 -> pickMaxAttempts()
                7 -> {
                    prefs.setAutoLockOnScreenOff(!prefs.isAutoLockOnScreenOff)
                    Toast.makeText(ctx, "Auto-lock on screen off updated.", Toast.LENGTH_SHORT).show()
                    rebuildSettings()
                }
                8 -> {
                    AppManagerHelper.pruneSystemAppsFromLocked(ctx, prefs)
                    Toast.makeText(ctx, "System apps are always excluded from locking.", Toast.LENGTH_SHORT).show()
                }
                9 -> {
                    prefs.setHapticEnabled(!prefs.isHapticEnabled)
                    Toast.makeText(ctx, "Keyboard haptics ${if (prefs.isHapticEnabled) "ON" else "OFF"}.", Toast.LENGTH_SHORT).show()
                }
                10 -> openSafe(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                11 -> openSafe(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")))
                12 -> openSafe(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                13 -> requestPostNotificationsIfNeeded()
                14 -> startActivity(Intent(ctx, SetupWizardActivity::class.java))
                15 -> startActivity(
                    Intent(ctx, LockScreenActivity::class.java).apply {
                        putExtra(LockScreenActivity.EXTRA_TARGET_PACKAGE, ctx.packageName)
                        putExtra(LockScreenActivity.EXTRA_TEST_MODE, true)
                    }
                )
            }
        }
    }

    private fun toggleIntruderSelfie() {
        val ctx = requireContext()
        val currentlyOn = prefs.isIntruderSelfieEnabled && IntruderCameraHelper.hasCameraPermission(ctx)
        if (currentlyOn) {
            prefs.setIntruderSelfieEnabled(false)
            SecurityLogStore(ctx).addLog(SecurityLogStore.LEVEL_INFO, "Alert Intruder Selfie disabled")
            Toast.makeText(ctx, "Alert Intruder Selfie OFF.", Toast.LENGTH_SHORT).show()
            return
        }
        VxxDialog.showMessage(
            context = ctx,
            title = "INTRUDER SELFIE (GALLERY)",
            message = "Whenever someone enters a wrong password OR the Alert decoy code (0007), VxxLock takes a front-camera photo and saves it to BOTH:\n• Device Gallery (Pictures/VxxLock)\n• Security Logs inside VxxLock\n\n" +
                "Note: On Android 12+, the system green camera privacy dot always lights up when the camera is used.",
            positiveText = "ENABLE",
            onPositive = {
                if (IntruderCameraHelper.hasCameraPermission(ctx)) {
                    prefs.setIntruderSelfieEnabled(true)
                    Toast.makeText(ctx, "Intruder Selfie ON (Gallery: Pictures/VxxLock).", Toast.LENGTH_SHORT).show()
                } else {
                    val perms = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                        arrayOf(Manifest.permission.CAMERA, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    } else {
                        arrayOf(Manifest.permission.CAMERA)
                    }
                    cameraPermLauncher.launch(perms)
                }
            },
            negativeText = "CANCEL"
        )
    }

    private fun toggleMonitorService() {
        val ctx = requireContext()
        val next = !prefs.isMonitorEnabled
        if (next && !sec.isPinSet) {
            Toast.makeText(ctx, "Set an owner PIN first.", Toast.LENGTH_SHORT).show()
            changePinFlow()
            return
        }
        if (next && !AppManagerHelper.hasUsageAccessPermission(ctx)) {
            Toast.makeText(ctx, "Grant Usage Access first to start App Lock Monitor.", Toast.LENGTH_LONG).show()
            openSafe(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            return
        }
        prefs.setMonitorEnabled(next)
        if (next) {
            AppLockMonitorService.startIfPermitted(ctx)
            Toast.makeText(ctx, "App Lock Monitor started.", Toast.LENGTH_SHORT).show()
        } else {
            AppLockMonitorService.stopService(ctx)
            Toast.makeText(ctx, "App Lock Monitor stopped.", Toast.LENGTH_SHORT).show()
        }
        rebuildSettings()
    }

    private fun toggleAlertFromSettings() {
        val ctx = context ?: return
        val next = !prefs.isAlertEnabled
        PinAuthHelper.requirePin(
            ctx,
            title = if (next) "ENABLE ALERT" else "DISABLE ALERT",
            subtitle = "Authenticate to change Alert protection."
        ) {
            if (!isAdded) return@requirePin
            val safeCtx = context ?: return@requirePin
            prefs.setAlertEnabled(next)
            AlertTileService.requestTileSync(safeCtx)
            AppLockMonitorService.updateNotificationIfRunning(safeCtx)
            (activity as? MainActivity)?.syncAlertIndicator()
            rebuildSettings()
            Toast.makeText(safeCtx, "Alert Mode ${if (next) "ACTIVE" else "INACTIVE"}.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun pickLockTimeout() {
        val labels = listOf("Immediate", "15 seconds", "1 minute", "5 minutes", "After screen off")
        val values = intArrayOf(0, 15, 60, 300, -1)
        val current = values.indexOf(prefs.lockTimeoutSeconds).coerceAtLeast(0)
        VxxDialog.showSingleChoice(requireContext(), "LOCK SCREEN TIMEOUT", labels, current) { which ->
            prefs.setLockTimeoutSeconds(values[which])
            rebuildSettings()
        }
    }

    private fun pickMaxAttempts() {
        val labels = listOf("3 attempts", "5 attempts", "7 attempts", "10 attempts")
        val values = intArrayOf(3, 5, 7, 10)
        val current = values.indexOf(prefs.maxFailedAttempts).coerceAtLeast(1)
        VxxDialog.showSingleChoice(requireContext(), "FAILED ATTEMPT LIMIT", labels, current) { which ->
            prefs.setMaxFailedAttempts(values[which])
            Toast.makeText(requireContext(), "Lockout triggers after ${values[which]} wrong tries.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showResetDialog() {
        val ctx = context ?: return
        PinAuthHelper.requirePin(
            ctx,
            title = "CONFIRM RESET",
            subtitle = "Owner PIN required to reset VxxLock settings."
        ) {
            if (!isAdded) return@requirePin
            val safeCtx = context ?: return@requirePin
            VxxDialog.showMessage(
                context = safeCtx,
                title = "RESET SETTINGS",
                message = "Choose whether to restore preferences only or perform a full factory reset (removes PIN, locked apps, logs, and saved photos).",
                positiveText = "PREFS ONLY",
                onPositive = {
                    if (!isAdded) return@showMessage
                    val c = context ?: return@showMessage
                    prefs.resetAllPreferences(false)
                    AlertTileService.requestTileSync(c)
                    AppLockMonitorService.stopService(c)
                    (activity as? MainActivity)?.syncAlertIndicator()
                    prefs.applyTheme()
                    rebuildSettings()
                    Toast.makeText(c, "Preferences reset to defaults.", Toast.LENGTH_SHORT).show()
                },
                neutralText = "FULL RESET",
                onNeutral = {
                    if (!isAdded) return@showMessage
                    val c = context ?: return@showMessage
                    prefs.resetAllPreferences(true)
                    sec.clearPin()
                    sec.resetSecurityCounters()
                    LockSessionManager.clearAll()
                    SecurityLogStore(c).clearLogs()
                    IntruderCameraHelper.clearAllPhotos(c)
                    AlertTileService.requestTileSync(c)
                    AppLockMonitorService.stopService(c)
                    (activity as? MainActivity)?.syncAlertIndicator()
                    prefs.applyTheme()
                    rebuildSettings()
                    Toast.makeText(c, "All settings, logs, photos, locked apps, and PIN cleared.", Toast.LENGTH_LONG).show()
                },
                negativeText = "CANCEL"
            )
        }
    }

    private fun requestPostNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                Toast.makeText(requireContext(), "Notifications already allowed.", Toast.LENGTH_SHORT).show()
            }
        } else {
            Toast.makeText(requireContext(), "Not required on this Android version.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openUrl(url: String) {
        openSafe(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    private fun openSafe(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(requireContext(), "No compatible app found to handle this action.", Toast.LENGTH_SHORT).show()
        }
    }

    private data class SettingEntry(
        val iconRes: Int,
        val title: String,
        val summary: String,
        val onClick: () -> Unit
    )
}
