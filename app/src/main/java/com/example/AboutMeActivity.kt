package com.example

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.example.data.VxxPrefs

class AboutMeActivity : AppCompatActivity() {

    private var versionTapCount = 0
    private var lastTapMs = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        VxxPrefs(this).applyTheme()
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_about_me)

        val root = findViewById<View>(R.id.about_root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(sysBars.left, sysBars.top, sysBars.right, sysBars.bottom)
            insets
        }

        findViewById<ImageButton>(R.id.btn_about_back).setOnClickListener { finish() }
        findViewById<TextView>(R.id.about_app_name).text = VxxPrefs(this).customAppName
        findViewById<TextView>(R.id.about_package_text).text = "Package     : $packageName"
        findViewById<TextView>(R.id.about_version_text).text = "Version     : ${getString(R.string.app_version)}"
        val tvHint = findViewById<TextView>(R.id.about_dev_hint)

        findViewById<View>(R.id.row_about_version).setOnClickListener {
            val now = System.currentTimeMillis()
            if (now - lastTapMs > 2500L) {
                versionTapCount = 0
            }
            lastTapMs = now
            versionTapCount++

            val remaining = 7 - versionTapCount
            when {
                remaining > 0 && versionTapCount >= 3 -> {
                    tvHint.text = "Developer Recovery Mode: $remaining taps remaining..."
                }
                remaining <= 0 -> {
                    versionTapCount = 0
                    tvHint.text = ""
                    startActivity(Intent(this, HiddenDevActivity::class.java))
                }
            }
        }

        findViewById<TextView>(R.id.btn_about_youtube).setOnClickListener {
            openExternal(getString(R.string.dev_youtube_url))
        }
        findViewById<TextView>(R.id.btn_about_telegram).setOnClickListener {
            openExternal(getString(R.string.dev_telegram_url))
        }
    }

    private fun openExternal(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Toast.makeText(this, "No app available to open link.", Toast.LENGTH_SHORT).show()
        }
    }
}
