package com.example

import android.os.Bundle
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import com.example.data.VxxPrefs
import com.example.service.AppLockMonitorService
import com.example.ui.AppsFragment
import com.example.ui.HomeFragment
import com.example.ui.SettingsFragment
import com.example.ui.views.NeonWaveNavView

class MainActivity : AppCompatActivity() {

    private lateinit var navView: NeonWaveNavView
    private lateinit var prefs: VxxPrefs
    private var currentTab = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = VxxPrefs(this)
        prefs.applyTheme()
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)

        val container = findViewById<FrameLayout>(R.id.fragment_container)
        navView = findViewById(R.id.neon_wave_nav)

        // Apply proper edge-to-edge safe insets for status bar and bottom navigation bar
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main_root)) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            container.setPadding(sysBars.left, sysBars.top, sysBars.right, 0)
            navView.setBottomInset(sysBars.bottom)
            insets
        }

        navView.setOnTabSelectedListener { index ->
            switchToTab(index, updateNav = false)
        }

        val initialTab = savedInstanceState?.getInt(KEY_TAB, 0) ?: 0
        switchToTab(initialTab, updateNav = true)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (currentTab != 0) {
                    switchToTab(0, updateNav = true)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        // Keep foreground lock monitor synced with user setting
        if (prefs.isMonitorEnabled && com.example.security.SecurityManager(this).isPinSet) {
            AppLockMonitorService.startIfPermitted(this)
        }
        syncAlertIndicator()
    }

    override fun onResume() {
        super.onResume()
        syncAlertIndicator()
    }

    fun syncAlertIndicator() {
        if (::navView.isInitialized) {
            navView.setAlertActive(prefs.isAlertEnabled)
        }
    }

    fun switchToTab(index: Int, updateNav: Boolean = true) {
        currentTab = index.coerceIn(0, 2)
        if (updateNav && ::navView.isInitialized) {
            navView.setSelectedIndex(currentTab, true)
        }
        val tag = "tab_$currentTab"
        val existing = supportFragmentManager.findFragmentByTag(tag)
        val fragment: Fragment = existing ?: when (currentTab) {
            1 -> AppsFragment()
            2 -> SettingsFragment()
            else -> HomeFragment()
        }
        supportFragmentManager.beginTransaction()
            .setCustomAnimations(android.R.anim.fade_in, android.R.anim.fade_out)
            .replace(R.id.fragment_container, fragment, tag)
            .commitAllowingStateLoss()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_TAB, currentTab)
    }

    companion object {
        private const val KEY_TAB = "active_tab_index"
    }
}
