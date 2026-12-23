package com.example

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import com.example.data.VxxPrefs

class SplashActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private var launched = false

    private val bootLines = listOf(
        "> INIT VxxLock KERNEL v1.0.0...",
        "> MOUNTING PBKDF2-SHA256 VAULT [OK]",
        "> BINDING NEON TERMINAL SHELL [OK]",
        "> ACCESS READY // NawabKingMods"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        val prefs = VxxPrefs(this)
        prefs.applyTheme()
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_splash)

        val root = findViewById<View>(R.id.splash_root)
        val logo = findViewById<ImageView>(R.id.splash_logo)
        val appName = findViewById<TextView>(R.id.splash_app_name)
        val bootLog = findViewById<TextView>(R.id.splash_boot_log)

        appName.text = VxxPrefs(this).customAppName

        // Logo cyber pulse entry
        logo.scaleX = 0.6f
        logo.scaleY = 0.6f
        logo.alpha = 0f
        AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(logo, View.SCALE_X, 0.6f, 1.0f),
                ObjectAnimator.ofFloat(logo, View.SCALE_Y, 0.6f, 1.0f),
                ObjectAnimator.ofFloat(logo, View.ALPHA, 0f, 1f)
            )
            duration = 620L
            interpolator = OvershootInterpolator(1.3f)
            start()
        }

        // Terminal boot sequence text reveal
        val builder = StringBuilder()
        bootLines.forEachIndexed { idx, line ->
            handler.postDelayed({
                if (idx > 0) builder.append('\n')
                builder.append(line)
                bootLog.text = builder.toString()
            }, 240L + idx * 340L)
        }

        root.setOnClickListener { proceedToMain() }
        handler.postDelayed({ proceedToMain() }, 1950L)
    }

    private fun proceedToMain() {
        if (launched || isFinishing || isDestroyed) return
        launched = true
        handler.removeCallbacksAndMessages(null)
        val prefs = VxxPrefs(this)
        val sec = com.example.security.SecurityManager(this)
        val target = if (!prefs.isSetupWizardDone && !sec.isPinSet) {
            Intent(this, SetupWizardActivity::class.java).apply {
                putExtra(SetupWizardActivity.EXTRA_LAUNCH_MAIN, true)
            }
        } else {
            Intent(this, MainActivity::class.java)
        }
        startActivity(target)
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        finish()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
