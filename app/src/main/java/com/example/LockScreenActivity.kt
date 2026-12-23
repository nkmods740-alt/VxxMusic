package com.example

import android.animation.ObjectAnimator
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.example.data.AppManagerHelper
import com.example.data.LockSessionManager
import com.example.data.SecurityLogStore
import com.example.data.VxxPrefs
import com.example.security.BiometricHelper
import com.example.security.IntruderCameraHelper
import com.example.security.SecurityManager

/**
 * Hacker terminal-inspired App Lock & Alert Lockdown screen.
 * - Normal Mode: Auto-unlocks immediately when exact owner PIN length is entered (no OK button).
 * - Alert Mode: First displays full-screen Alert Lockdown without password input. Tapping
 *   "VERIFY AS OWNER" opens the verification screen showing the "0007 password hai — isko enter karo"
 *   prompt; entering 0007 (when not the real owner PIN) displays "Password not correct" and runs
 *   the owner-authorized front-camera security selfie capture into local Security Logs.
 * - Unlocking ALWAYS returns straight to the target protected app (never VxxLock).
 */
class LockScreenActivity : AppCompatActivity() {

    private lateinit var prefs: VxxPrefs
    private lateinit var sec: SecurityManager
    private lateinit var logs: SecurityLogStore

    private lateinit var alertLockdownView: View
    private lateinit var pinStageView: View
    private lateinit var alertShieldIcon: ImageView
    private lateinit var alertTargetLabel: TextView

    private lateinit var tvPinDisplay: TextView
    private lateinit var tvStatus: TextView
    private lateinit var alertBanner: View
    private lateinit var ivIcon: ImageView
    private lateinit var tvName: TextView
    private lateinit var tvSub: TextView

    private val enteredPin = StringBuilder()
    private var targetPackage: String = ""
    private var targetAppLabel: String = "App"
    private var isTestMode = false
    private var isVerifying = false
    private var isAlertDecoyStage = false
    private var alertAnimator: ObjectAnimator? = null
    private val countdownHandler = Handler(Looper.getMainLooper())

    private val lockoutTicker = object : Runnable {
        override fun run() {
            val left = sec.lockoutRemainingSeconds
            if (left > 0) {
                tvStatus.text = "LOCKED OUT // WAIT ${left}s"
                countdownHandler.postDelayed(this, 1000L)
            } else {
                tvStatus.text = ""
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = VxxPrefs(this)
        prefs.applyTheme()
        super.onCreate(savedInstanceState)
        sec = SecurityManager(this)
        logs = SecurityLogStore(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_lock_screen)

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.lock_root)) { v, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(sysBars.left, sysBars.top, sysBars.right, sysBars.bottom)
            insets
        }

        alertLockdownView = findViewById(R.id.lock_alert_lockdown_view)
        pinStageView = findViewById(R.id.lock_pin_stage_view)
        alertShieldIcon = findViewById(R.id.lock_alert_shield_icon)
        alertTargetLabel = findViewById(R.id.lock_alert_target_label)

        tvPinDisplay = findViewById(R.id.lock_pin_display)
        tvStatus = findViewById(R.id.lock_status_message)
        alertBanner = findViewById(R.id.lock_alert_banner)
        ivIcon = findViewById(R.id.lock_app_icon)
        tvName = findViewById(R.id.lock_app_name)
        tvSub = findViewById(R.id.lock_subtitle)

        findViewById<TextView>(R.id.btn_alert_verify_owner).setOnClickListener {
            showPinStage(fromAlertVerify = true)
        }
        findViewById<TextView>(R.id.btn_alert_exit_home).setOnClickListener {
            if (isTestMode) finishAndRemoveTask() else goHome()
        }
        findViewById<TextView>(R.id.btn_lock_exit_home).setOnClickListener {
            if (isTestMode) finishAndRemoveTask() else goHome()
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isTestMode) finishAndRemoveTask() else goHome()
            }
        })

        applyTargetIntent(intent)
        buildKeypad()
        updatePinDisplay()
        checkLockoutTicker()

        // In normal mode auto-trigger biometric prompt; in Alert Mode wait until owner taps Verify
        if (!prefs.isAlertEnabled && shouldOfferBiometric() && sec.lockoutRemainingSeconds == 0L) {
            tvPinDisplay.postDelayed({ maybeLaunchBiometric() }, 280L)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        enteredPin.setLength(0)
        isVerifying = false
        tvStatus.text = ""
        applyTargetIntent(intent)
        buildKeypad()
        updatePinDisplay()
        checkLockoutTicker()
    }

    private fun applyTargetIntent(intent: Intent?) {
        targetPackage = intent?.getStringExtra(EXTRA_TARGET_PACKAGE).orEmpty()
        isTestMode = intent?.getBooleanExtra(EXTRA_TEST_MODE, false) ?: false

        if (targetPackage.isNotEmpty() && targetPackage != packageName) {
            val icon = AppManagerHelper.resolveAppIcon(this, targetPackage)
            if (icon != null) {
                ivIcon.setImageDrawable(icon)
            } else {
                ivIcon.setImageResource(R.drawable.vxxlock_icon_fg_1798028628713)
            }
            targetAppLabel = AppManagerHelper.resolveAppName(this, targetPackage)
            tvName.text = targetAppLabel
            tvSub.text = "> PROTECTED APP LOCKED"
            alertTargetLabel.text = "Blocked app: $targetAppLabel"
        } else {
            ivIcon.setImageResource(R.drawable.vxxlock_icon_fg_1798028628713)
            targetAppLabel = prefs.customAppName
            tvName.text = "${prefs.customAppName} Security"
            tvSub.text = if (isTestMode) "> LOCK SCREEN TEST" else "> ENTER OWNER PIN TO UNLOCK"
            alertTargetLabel.text = if (isTestMode) "Alert Lockdown Test" else "Protected by ${prefs.customAppName}"
        }

        alertAnimator?.cancel()
        alertAnimator = null
        if (prefs.isAlertEnabled) {
            // Stage 1: Show ONLY Alert Lockdown message without password input
            isAlertDecoyStage = true
            alertLockdownView.visibility = View.VISIBLE
            pinStageView.visibility = View.GONE
            alertBanner.visibility = View.VISIBLE
            alertAnimator = ObjectAnimator.ofFloat(alertShieldIcon, View.ALPHA, 1f, 0.45f).apply {
                duration = 650L
                repeatMode = ObjectAnimator.REVERSE
                repeatCount = ObjectAnimator.INFINITE
                start()
            }
        } else {
            isAlertDecoyStage = false
            alertLockdownView.visibility = View.GONE
            pinStageView.visibility = View.VISIBLE
            alertBanner.visibility = View.GONE
            alertBanner.alpha = 1f
        }
    }

    private fun showPinStage(fromAlertVerify: Boolean) {
        alertLockdownView.visibility = View.GONE
        pinStageView.visibility = View.VISIBLE
        if (fromAlertVerify) {
            alertAnimator?.cancel()
            alertAnimator = ObjectAnimator.ofFloat(alertBanner, View.ALPHA, 1f, 0.78f).apply {
                duration = 750L
                repeatMode = ObjectAnimator.REVERSE
                repeatCount = ObjectAnimator.INFINITE
                start()
            }
            alertBanner.visibility = View.VISIBLE
            tvSub.text = "> VERIFY OWNER IDENTITY"
            logs.addLog(
                SecurityLogStore.LEVEL_ALERT,
                "Alert verification opened on $targetAppLabel"
            )
        }
        updatePinDisplay()
    }

    private fun shouldOfferBiometric(): Boolean {
        return prefs.isBiometricEnabled && sec.isPinSet && BiometricHelper.canUseBiometric(this)
    }

    private fun maybeLaunchBiometric() {
        if (isFinishing || isDestroyed) return
        if (sec.lockoutRemainingSeconds > 0) {
            checkLockoutTicker()
            return
        }
        BiometricHelper.prompt(
            activity = this,
            title = "Unlock $targetAppLabel",
            subtitle = if (prefs.isAlertEnabled) "Alert Mode Active — owner verification" else "Touch fingerprint sensor",
            onSuccess = {
                logs.addLog(SecurityLogStore.LEVEL_INFO, "Unlocked $targetAppLabel via Biometric")
                unlockAndReturn()
            },
            onError = { msg ->
                tvStatus.text = msg
            }
        )
    }

    private fun buildKeypad() {
        val container = findViewById<LinearLayout>(R.id.lock_keypad_container)
        container.removeAllViews()
        val showBio = shouldOfferBiometric()
        val bottomLeft = if (showBio) "FP" else "CLR"

        val rows = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf(bottomLeft, "0", "DEL")
        )
        val mono = ResourcesCompat.getFont(this, R.font.jetbrains_mono)
        val keySize = dp(70)
        val gap = dp(16)

        rows.forEach { rowKeys ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10) }
            }
            rowKeys.forEach { key ->
                val tv = TextView(this).apply {
                    text = when (key) {
                        "FP" -> "☝"
                        "DEL" -> "⌫"
                        else -> key
                    }
                    contentDescription = when (key) {
                        "FP" -> "Unlock with fingerprint"
                        "CLR" -> "Clear PIN"
                        "DEL" -> "Delete last digit"
                        else -> key
                    }
                    gravity = Gravity.CENTER
                    typeface = android.graphics.Typeface.create(mono, android.graphics.Typeface.BOLD)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (key == "FP" || key == "DEL") 24f else if (key.length > 1) 14f else 24f)
                    setBackgroundResource(
                        if (key == "FP") R.drawable.bg_outlined_neon else R.drawable.bg_pin_key
                    )
                    setTextColor(ContextCompat.getColor(this@LockScreenActivity, R.color.vxx_accent_ink))
                    layoutParams = LinearLayout.LayoutParams(keySize, keySize).apply {
                        setMargins(gap / 2, 0, gap / 2, 0)
                    }
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { v ->
                        if (prefs.isHapticEnabled) {
                            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        }
                        handleKey(key)
                    }
                    if (key == "FP" || key == "DEL") {
                        setOnLongClickListener {
                            enteredPin.setLength(0)
                            tvStatus.text = ""
                            updatePinDisplay()
                            true
                        }
                    }
                }
                row.addView(tv)
            }
            container.addView(row)
        }

        tvPinDisplay.setOnLongClickListener {
            enteredPin.setLength(0)
            tvStatus.text = ""
            updatePinDisplay()
            true
        }
        tvPinDisplay.setOnClickListener {
            if (enteredPin.isNotEmpty()) {
                enteredPin.deleteCharAt(enteredPin.length - 1)
                updatePinDisplay()
            }
        }
    }

    private fun handleKey(key: String) {
        if (isVerifying) return
        if (sec.lockoutRemainingSeconds > 0) {
            checkLockoutTicker()
            return
        }
        when (key) {
            "FP" -> maybeLaunchBiometric()
            "CLR" -> {
                enteredPin.setLength(0)
                tvStatus.text = ""
                updatePinDisplay()
            }
            "DEL" -> {
                if (enteredPin.isNotEmpty()) {
                    enteredPin.deleteCharAt(enteredPin.length - 1)
                    updatePinDisplay()
                }
            }
            else -> {
                val targetLen = sec.pinLength
                val maxDigits = if (targetLen in 4..8) targetLen else 8
                if (enteredPin.length < maxDigits) {
                    enteredPin.append(key)
                    updatePinDisplay()
                    if (enteredPin.length == 1) {
                        tvStatus.text = ""
                    }
                    val current = enteredPin.toString()
                    // In Alert Mode, detect decoy code "0007" even if owner's real PIN is longer than 4 digits
                    if (isAlertDecoyStage && current == ALERT_DECOY_CODE) {
                        tvPinDisplay.postDelayed({
                            if (!isFinishing && !isDestroyed && !isVerifying && enteredPin.toString() == ALERT_DECOY_CODE) {
                                handleAlertDecoyOrRealPin(current)
                            }
                        }, 90L)
                    } else if (targetLen in 4..8 && enteredPin.length == targetLen) {
                        tvPinDisplay.postDelayed({
                            if (!isFinishing && !isDestroyed && !isVerifying && enteredPin.length == targetLen) {
                                verifyEnteredPin()
                            }
                        }, 90L)
                    }
                }
            }
        }
    }

    private fun handleAlertDecoyOrRealPin(code: String) {
        isVerifying = true
        sec.verifyPinAsync(code, prefs.maxFailedAttempts) { result ->
            isVerifying = false
            if (isFinishing || isDestroyed) return@verifyPinAsync
            if (result.status == SecurityManager.AuthResult.Status.SUCCESS) {
                logs.addLog(SecurityLogStore.LEVEL_INFO, "Owner unlocked $targetAppLabel in Alert Mode")
                unlockAndReturn()
            } else {
                // Always display "Password not correct" and capture owner-authorized security selfie
                shakeView(tvPinDisplay)
                tvStatus.text = "Password not correct"
                triggerIntruderSelfieIfEnabled(reason = "Alert decoy code ($code) entered", isDecoy = true)
                tvPinDisplay.postDelayed({
                    if (!isFinishing && !isDestroyed) {
                        enteredPin.setLength(0)
                        updatePinDisplay()
                    }
                }, 220L)
            }
        }
    }

    private fun triggerIntruderSelfieIfEnabled(reason: String, isDecoy: Boolean) {
        val level = if (isDecoy || prefs.isAlertEnabled) SecurityLogStore.LEVEL_ALERT else SecurityLogStore.LEVEL_WARN
        if (!prefs.isIntruderSelfieEnabled) {
            logs.addLog(level, "$reason on $targetAppLabel")
            return
        }
        if (!IntruderCameraHelper.hasCameraPermission(this)) {
            logs.addLog(level, "$reason on $targetAppLabel (Camera permission missing)")
            return
        }
        IntruderCameraHelper.captureFrontPhotoAsync(this) { result ->
            val path = result.privateFile?.absolutePath.orEmpty()
            val galleryTag = if (result.savedToGallery) " + Gallery (Pictures/VxxLock)" else ""
            if (path.isNotEmpty()) {
                logs.addLogWithPhoto(
                    level,
                    "$reason on $targetAppLabel — photo saved$galleryTag",
                    path
                )
            } else if (result.savedToGallery) {
                logs.addLog(level, "$reason on $targetAppLabel — photo saved to Gallery (Pictures/VxxLock)")
            } else {
                val err = result.error ?: "camera unavailable"
                logs.addLog(level, "$reason on $targetAppLabel ($err)")
            }
        }
    }

    private fun updatePinDisplay() {
        val len = enteredPin.length
        val targetLen = sec.pinLength
        tvPinDisplay.text = if (targetLen in 4..8) {
            (0 until targetLen).joinToString(" ") { idx -> if (idx < len) "●" else "_" }
        } else if (len == 0) {
            "_ _ _ _"
        } else {
            (0 until len).joinToString(" ") { "●" }
        }
    }

    private fun verifyEnteredPin() {
        val candidate = enteredPin.toString()
        if (!sec.isPinSet) {
            Toast.makeText(this, "No PIN set — unlocked.", Toast.LENGTH_SHORT).show()
            unlockAndReturn()
            return
        }
        if (candidate.isEmpty()) {
            tvStatus.text = "Enter correct password"
            return
        }
        isVerifying = true
        sec.verifyPinAsync(candidate, prefs.maxFailedAttempts) { result ->
            isVerifying = false
            if (isFinishing || isDestroyed) return@verifyPinAsync
            when (result.status) {
                SecurityManager.AuthResult.Status.SUCCESS -> {
                    logs.addLog(SecurityLogStore.LEVEL_INFO, "Unlocked $targetAppLabel via PIN")
                    unlockAndReturn()
                }
                SecurityManager.AuthResult.Status.WRONG -> {
                    shakeView(tvPinDisplay)
                    val left = (result.maxAttempts - result.attempts).coerceAtLeast(0)
                    tvStatus.text = if (isAlertDecoyStage) {
                        "Password not correct"
                    } else {
                        "Enter correct password ($left attempts left)"
                    }
                    triggerIntruderSelfieIfEnabled(
                        reason = "Wrong PIN (${result.attempts}/${result.maxAttempts})",
                        isDecoy = false
                    )
                    tvPinDisplay.postDelayed({
                        if (!isFinishing && !isDestroyed) {
                            enteredPin.setLength(0)
                            updatePinDisplay()
                        }
                    }, 220L)
                }
                SecurityManager.AuthResult.Status.LOCKED_OUT -> {
                    enteredPin.setLength(0)
                    updatePinDisplay()
                    shakeView(tvPinDisplay)
                    logs.addLog(
                        SecurityLogStore.LEVEL_ALERT,
                        "Lockout triggered (${result.lockoutSeconds}s) on $targetAppLabel"
                    )
                    checkLockoutTicker()
                }
                SecurityManager.AuthResult.Status.NO_PIN -> unlockAndReturn()
            }
        }
    }

    /**
     * Unlocks and returns straight to the protected target app — never opens VxxLock.
     */
    private fun unlockAndReturn() {
        val pkg = targetPackage
        if (pkg.isNotEmpty() && !isTestMode && pkg != packageName) {
            LockSessionManager.markUnlocked(pkg)
            try {
                val launch = packageManager.getLaunchIntentForPackage(pkg)?.apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                    )
                }
                if (launch != null) {
                    startActivity(launch)
                }
            } catch (_: Exception) {
                // Fall through to finishAndRemoveTask which exposes the previous task
            }
        }
        finishAndRemoveTask()
        overridePendingTransition(0, android.R.anim.fade_out)
    }

    private fun goHome() {
        val home = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        startActivity(home)
        finishAndRemoveTask()
    }

    private fun shakeView(v: View) {
        ObjectAnimator.ofFloat(v, View.TRANSLATION_X, 0f, -18f, 18f, -12f, 12f, -6f, 6f, 0f).apply {
            duration = 320L
            start()
        }
    }

    private fun checkLockoutTicker() {
        countdownHandler.removeCallbacks(lockoutTicker)
        if (sec.lockoutRemainingSeconds > 0) {
            countdownHandler.post(lockoutTicker)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        alertAnimator?.cancel()
        alertAnimator = null
        countdownHandler.removeCallbacks(lockoutTicker)
        if (::tvPinDisplay.isInitialized) {
            tvPinDisplay.removeCallbacks(null)
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_TARGET_PACKAGE = "extra_target_package"
        const val EXTRA_TEST_MODE = "extra_test_mode"
        private const val ALERT_DECOY_CODE = "0007"
    }
}
