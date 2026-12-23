package com.example.security

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * Wrapper around AndroidX BiometricPrompt supporting Fingerprint/Biometric unlock
 * safely across Android 7 (API 24) through Android 17 (API 37).
 */
object BiometricHelper {

    fun canUseBiometric(context: Context): Boolean {
        return try {
            val bm = BiometricManager.from(context)
            bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) ==
                BiometricManager.BIOMETRIC_SUCCESS
        } catch (e: Exception) {
            false
        }
    }

    fun getAvailabilityLabel(context: Context): String {
        return try {
            when (BiometricManager.from(context).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)) {
                BiometricManager.BIOMETRIC_SUCCESS -> "READY"
                BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> "NO SENSOR"
                BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> "SENSOR BUSY"
                BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> "NOT ENROLLED"
                else -> "UNAVAILABLE"
            }
        } catch (e: Exception) {
            "UNAVAILABLE"
        }
    }

    fun prompt(
        activity: FragmentActivity,
        title: String = "VxxLock Fingerprint",
        subtitle: String = "Touch sensor to verify owner identity",
        onSuccess: () -> Unit,
        onError: ((String) -> Unit)? = null
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (!canUseBiometric(activity)) {
            onError?.invoke("Biometric sensor not ready (${getAvailabilityLabel(activity)}).")
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                super.onAuthenticationSucceeded(result)
                if (!activity.isFinishing && !activity.isDestroyed) {
                    onSuccess()
                }
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                super.onAuthenticationError(errorCode, errString)
                if (errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON &&
                    errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                    errorCode != BiometricPrompt.ERROR_CANCELED
                ) {
                    onError?.invoke(errString.toString())
                }
            }
        }

        val prompt = BiometricPrompt(activity, executor, callback)
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButtonText("Use PIN")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK)
            .build()

        try {
            prompt.authenticate(info)
        } catch (e: Exception) {
            onError?.invoke("Unable to start biometric prompt.")
        }
    }
}
