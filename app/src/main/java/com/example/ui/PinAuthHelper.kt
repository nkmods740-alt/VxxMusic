package com.example.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.LayoutInflater
import android.view.Window
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.example.R
import com.example.data.SecurityLogStore
import com.example.data.VxxPrefs
import com.example.security.SecurityManager

/**
 * Reusable hacker-styled PIN verification, creation, and change flow helper.
 * Runs PBKDF2 hashing off the UI thread for zero lag on Android 7–17 devices
 * and records failed/lockout events to local SecurityLogStore.
 */
object PinAuthHelper {

    fun requirePin(
        context: Context,
        title: String = "PIN AUTHENTICATION",
        subtitle: String = "Enter your owner PIN to continue.",
        onCancel: (() -> Unit)? = null,
        onAuthenticated: () -> Unit
    ): Dialog? {
        if (!isContextAlive(context)) return null
        val sec = SecurityManager(context)
        if (!sec.isPinSet) {
            return showCreatePinFlow(
                context = context,
                title = "SET OWNER PIN",
                subtitle = "Create a 4–8 digit PIN to protect your apps & settings.",
                onCancel = onCancel
            ) {
                onAuthenticated()
            }
        }

        val prefs = VxxPrefs(context)
        val logs = SecurityLogStore(context)
        val dialog = createDialog(context)
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_pin_auth, null)
        dialog.setContentView(view)

        val tvTitle = view.findViewById<TextView>(R.id.dialog_pin_title)
        val tvSub = view.findViewById<TextView>(R.id.dialog_pin_subtitle)
        val etPin = view.findViewById<EditText>(R.id.dialog_pin_input)
        val tvError = view.findViewById<TextView>(R.id.dialog_pin_error)
        val btnCancel = view.findViewById<TextView>(R.id.btn_pin_cancel)
        val btnConfirm = view.findViewById<TextView>(R.id.btn_pin_confirm)

        tvTitle.text = title
        tvSub.text = subtitle
        btnConfirm.text = "VERIFY"

        val lockout = sec.lockoutRemainingSeconds
        if (lockout > 0) {
            tvError.text = "Locked out. Retry in ${lockout}s."
        }

        btnCancel.setOnClickListener {
            dismissSafely(dialog)
            onCancel?.invoke()
        }
        dialog.setOnCancelListener { onCancel?.invoke() }

        btnConfirm.setOnClickListener {
            val entered = etPin.text?.toString().orEmpty().trim()
            if (entered.isEmpty()) {
                tvError.text = "Please enter your PIN."
                return@setOnClickListener
            }
            btnConfirm.isEnabled = false
            tvError.text = "Verifying..."
            sec.verifyPinAsync(entered, prefs.maxFailedAttempts) { result ->
                if (!isContextAlive(context) || !dialog.isShowing) return@verifyPinAsync
                btnConfirm.isEnabled = true
                when (result.status) {
                    SecurityManager.AuthResult.Status.SUCCESS -> {
                        dismissSafely(dialog)
                        onAuthenticated()
                    }
                    SecurityManager.AuthResult.Status.WRONG -> {
                        etPin.text?.clear()
                        val left = (result.maxAttempts - result.attempts).coerceAtLeast(0)
                        tvError.text = "Wrong PIN (${result.attempts}/${result.maxAttempts}). $left attempts left."
                        logs.addLog(SecurityLogStore.LEVEL_WARN, "Wrong PIN on dialog: $title")
                    }
                    SecurityManager.AuthResult.Status.LOCKED_OUT -> {
                        etPin.text?.clear()
                        tvError.text = "Too many attempts. Wait ${result.lockoutSeconds}s."
                        logs.addLog(SecurityLogStore.LEVEL_ALERT, "PIN lockout (${result.lockoutSeconds}s) on: $title")
                    }
                    SecurityManager.AuthResult.Status.NO_PIN -> {
                        dismissSafely(dialog)
                        onAuthenticated()
                    }
                }
            }
        }
        if (!showSafely(context, dialog)) return null
        dialog.window?.setLayout(
            (context.resources.displayMetrics.widthPixels * 0.90).toInt(),
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        )
        return dialog
    }

    fun showCreatePinFlow(
        context: Context,
        title: String = "NEW PIN",
        subtitle: String = "Choose a 4–8 digit numeric PIN.",
        onCancel: (() -> Unit)? = null,
        onSaved: () -> Unit
    ): Dialog? {
        if (!isContextAlive(context)) return null
        val sec = SecurityManager(context)
        val logs = SecurityLogStore(context)
        val dialog = createDialog(context)
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_pin_auth, null)
        dialog.setContentView(view)

        val tvTitle = view.findViewById<TextView>(R.id.dialog_pin_title)
        val tvSub = view.findViewById<TextView>(R.id.dialog_pin_subtitle)
        val etPin = view.findViewById<EditText>(R.id.dialog_pin_input)
        val tvError = view.findViewById<TextView>(R.id.dialog_pin_error)
        val btnCancel = view.findViewById<TextView>(R.id.btn_pin_cancel)
        val btnConfirm = view.findViewById<TextView>(R.id.btn_pin_confirm)

        var firstPin: String? = null
        tvTitle.text = title
        tvSub.text = subtitle
        btnConfirm.text = "NEXT"

        btnCancel.setOnClickListener {
            dismissSafely(dialog)
            onCancel?.invoke()
        }
        dialog.setOnCancelListener { onCancel?.invoke() }

        btnConfirm.setOnClickListener {
            val entered = etPin.text?.toString().orEmpty().trim()
            if (entered.length !in 4..8 || !entered.all { it.isDigit() }) {
                tvError.text = "PIN must be 4 to 8 digits."
                return@setOnClickListener
            }
            if (firstPin == null) {
                firstPin = entered
                etPin.text?.clear()
                tvError.text = ""
                tvTitle.text = "CONFIRM PIN"
                tvSub.text = "Re-enter the same PIN to confirm."
                btnConfirm.text = "SAVE"
            } else if (entered != firstPin) {
                tvError.text = "PINs did not match. Try again."
                etPin.text?.clear()
                firstPin = null
                tvTitle.text = title
                tvSub.text = subtitle
                btnConfirm.text = "NEXT"
            } else {
                btnConfirm.isEnabled = false
                tvError.text = "Encrypting PIN..."
                sec.setPinAsync(entered) { ok ->
                    if (!isContextAlive(context) || !dialog.isShowing) return@setPinAsync
                    btnConfirm.isEnabled = true
                    if (ok) {
                        logs.addLog(SecurityLogStore.LEVEL_INFO, "Owner PIN updated (PBKDF2-SHA256)")
                        Toast.makeText(context.applicationContext, "PIN saved securely.", Toast.LENGTH_SHORT).show()
                        dismissSafely(dialog)
                        onSaved()
                    } else {
                        tvError.text = "Failed to save PIN. Please retry."
                    }
                }
            }
        }
        if (!showSafely(context, dialog)) return null
        dialog.window?.setLayout(
            (context.resources.displayMetrics.widthPixels * 0.90).toInt(),
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        )
        return dialog
    }

    fun dismissSafely(dialog: Dialog?) {
        if (dialog == null) return
        try {
            if (dialog.isShowing) dialog.dismiss()
        } catch (_: IllegalArgumentException) {
            // Window already detached from dying Activity
        } catch (_: Exception) {
        }
    }

    private fun createDialog(context: Context): Dialog {
        val dialog = Dialog(context).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setCanceledOnTouchOutside(false)
        }
        attachAutoDismiss(context, dialog)
        return dialog
    }

    private fun showSafely(context: Context, dialog: Dialog): Boolean {
        if (!isContextAlive(context)) return false
        return try {
            dialog.show()
            true
        } catch (_: Exception) {
            false
        }
    }

    fun attachAutoDismiss(context: Context, dialog: Dialog) {
        val owner = (findActivity(context) as? LifecycleOwner) ?: (context as? LifecycleOwner) ?: return
        lateinit var observer: LifecycleEventObserver
        observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY) {
                owner.lifecycle.removeObserver(observer)
                dismissSafely(dialog)
            }
        }
        owner.lifecycle.addObserver(observer)
        dialog.setOnDismissListener {
            owner.lifecycle.removeObserver(observer)
        }
    }

    private fun isContextAlive(context: Context): Boolean {
        val activity = findActivity(context) ?: return true
        return !activity.isFinishing && !activity.isDestroyed
    }

    private fun findActivity(context: Context): Activity? {
        var ctx: Context? = context
        while (ctx is ContextWrapper) {
            if (ctx is Activity) return ctx
            ctx = ctx.baseContext
        }
        return null
    }
}
