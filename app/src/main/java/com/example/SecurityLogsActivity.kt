package com.example

import android.Manifest
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.example.data.SecurityLogStore
import com.example.data.VxxPrefs
import com.example.security.IntruderCameraHelper
import com.example.ui.PinAuthHelper
import com.example.ui.VxxDialog
import java.io.File

class SecurityLogsActivity : AppCompatActivity() {

    private lateinit var prefs: VxxPrefs
    private lateinit var logs: SecurityLogStore
    private lateinit var listContainer: LinearLayout
    private lateinit var tvCount: TextView
    private lateinit var tvCameraBanner: TextView

    private val cameraLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val camOk = results[Manifest.permission.CAMERA] == true || IntruderCameraHelper.hasCameraPermission(this)
        if (camOk) {
            prefs.setIntruderSelfieEnabled(true)
            logs.addLog(SecurityLogStore.LEVEL_INFO, "Intruder Selfie enabled (Gallery: Pictures/VxxLock)")
            Toast.makeText(this, "Intruder Camera ON — saves to Gallery (Pictures/VxxLock).", Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(this, "Camera permission denied.", Toast.LENGTH_SHORT).show()
        }
        refreshCameraBanner()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = VxxPrefs(this)
        prefs.applyTheme()
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_security_logs)

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.logs_root)) { v, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(sysBars.left, sysBars.top, sysBars.right, sysBars.bottom)
            insets
        }

        logs = SecurityLogStore(this)
        listContainer = findViewById(R.id.logs_list_container)
        tvCount = findViewById(R.id.logs_count_label)
        tvCameraBanner = findViewById(R.id.logs_camera_banner)

        tvCameraBanner.setOnClickListener {
            val active = prefs.isIntruderSelfieEnabled && IntruderCameraHelper.hasCameraPermission(this)
            if (active) {
                prefs.setIntruderSelfieEnabled(false)
                Toast.makeText(this, "Intruder Camera OFF.", Toast.LENGTH_SHORT).show()
                refreshCameraBanner()
            } else {
                VxxDialog.showMessage(
                    context = this,
                    title = "ENABLE INTRUDER CAMERA",
                    message = "Saves a front-camera photo to BOTH Security Logs and Gallery (Pictures/VxxLock) on every wrong password or Alert decoy code (0007).\n\nNote: Android 12+ always displays the green camera dot when active.",
                    positiveText = "ENABLE",
                    onPositive = {
                        val perms = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                            arrayOf(Manifest.permission.CAMERA, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        } else {
                            arrayOf(Manifest.permission.CAMERA)
                        }
                        cameraLauncher.launch(perms)
                    },
                    negativeText = "CANCEL"
                )
            }
        }

        findViewById<ImageButton>(R.id.btn_logs_back).setOnClickListener { finish() }
        findViewById<TextView>(R.id.btn_logs_clear).setOnClickListener {
            PinAuthHelper.requirePin(
                context = this,
                title = "CLEAR SECURITY LOGS",
                subtitle = "Owner PIN required to wipe audit logs and saved photos."
            ) {
                logs.clearLogs()
                IntruderCameraHelper.clearAllPhotos(this)
                renderLogs()
                Toast.makeText(this, "Security logs & private photos cleared.", Toast.LENGTH_SHORT).show()
            }
        }

        refreshCameraBanner()
        renderLogs()
    }

    override fun onResume() {
        super.onResume()
        if (::tvCameraBanner.isInitialized) refreshCameraBanner()
    }

    private fun refreshCameraBanner() {
        val active = prefs.isIntruderSelfieEnabled && IntruderCameraHelper.hasCameraPermission(this)
        if (active) {
            tvCameraBanner.text = "● INTRUDER CAMERA: ON · Gallery: Pictures/VxxLock (tap to turn OFF)"
            tvCameraBanner.setBackgroundResource(R.drawable.bg_badge_active)
            tvCameraBanner.setTextColor(ContextCompat.getColor(this, R.color.vxx_accent_ink))
        } else {
            tvCameraBanner.text = "○ INTRUDER CAMERA: OFF · Tap to enable Gallery capture"
            tvCameraBanner.setBackgroundResource(R.drawable.bg_danger_button)
            tvCameraBanner.setTextColor(ContextCompat.getColor(this, R.color.vxx_danger))
        }
    }

    private fun renderLogs() {
        listContainer.removeAllViews()
        val entries = logs.logsNewestFirst
        tvCount.text = "${entries.size} LOCAL EVENTS RECORDED"
        val mono = ResourcesCompat.getFont(this, R.font.jetbrains_mono)

        if (entries.isEmpty()) {
            val empty = TextView(this).apply {
                text = "> No security events recorded yet.\nWrong PIN attempts, Alert blocks, intruder photos, unlocks, and recovery actions will appear here."
                setTextColor(ContextCompat.getColor(this@SecurityLogsActivity, R.color.vxx_text_secondary))
                typeface = mono
                textSize = 12.5f
                setPadding(dp(16), dp(28), dp(16), dp(28))
                setBackgroundResource(R.drawable.bg_terminal_box)
            }
            listContainer.addView(empty)
            return
        }

        entries.forEach { entry ->
            val colorRes = when (entry.level) {
                SecurityLogStore.LEVEL_ALERT -> R.color.vxx_danger
                SecurityLogStore.LEVEL_WARN -> R.color.vxx_warning
                else -> R.color.vxx_accent_ink
            }
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_cyber_card)
                setPadding(dp(14), dp(10), dp(14), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }
            val header = TextView(this).apply {
                text = "[${entry.level}]  ${entry.timestamp}"
                setTextColor(ContextCompat.getColor(this@SecurityLogsActivity, colorRes))
                typeface = android.graphics.Typeface.create(mono, android.graphics.Typeface.BOLD)
                textSize = 11f
            }
            val msg = TextView(this).apply {
                text = entry.message
                setTextColor(ContextCompat.getColor(this@SecurityLogsActivity, R.color.vxx_text_primary))
                typeface = mono
                textSize = 12.5f
                setPadding(0, dp(3), 0, 0)
            }
            card.addView(header)
            card.addView(msg)

            if (entry.photoPath.isNotEmpty()) {
                val photoFile = File(entry.photoPath)
                if (photoFile.exists()) {
                    val btnPhoto = TextView(this).apply {
                        text = "VIEW PHOTO"
                        setTextColor(ContextCompat.getColor(this@SecurityLogsActivity, R.color.vxx_accent_ink))
                        typeface = android.graphics.Typeface.create(mono, android.graphics.Typeface.BOLD)
                        textSize = 11f
                        gravity = Gravity.CENTER
                        setBackgroundResource(R.drawable.bg_outlined_neon)
                        setPadding(dp(12), dp(6), dp(12), dp(6))
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            dp(40)
                        ).apply { topMargin = dp(8) }
                        isClickable = true
                        isFocusable = true
                        setOnClickListener {
                            val bmp = decodeSampledBitmap(photoFile.absolutePath, 1024)
                            if (bmp == null) {
                                Toast.makeText(this@SecurityLogsActivity, "Unable to decode photo.", Toast.LENGTH_SHORT).show()
                                return@setOnClickListener
                            }
                            VxxDialog.showPhotoDialog(
                                context = this@SecurityLogsActivity,
                                title = "INTRUDER CAPTURE",
                                caption = "${entry.timestamp}\n${entry.message}",
                                bitmap = bmp,
                                onDelete = {
                                    try { photoFile.delete() } catch (_: Exception) {}
                                    renderLogs()
                                    Toast.makeText(this@SecurityLogsActivity, "Private copy deleted.", Toast.LENGTH_SHORT).show()
                                }
                            )
                        }
                    }
                    card.addView(btnPhoto)
                }
            }
            listContainer.addView(card)
        }
    }

    private fun decodeSampledBitmap(path: String, maxDimension: Int): android.graphics.Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sampleSize = 1
            while (bounds.outWidth / sampleSize > maxDimension || bounds.outHeight / sampleSize > maxDimension) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            BitmapFactory.decodeFile(path, decodeOpts)
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
