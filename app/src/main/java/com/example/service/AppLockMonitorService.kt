package com.example.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.LockScreenActivity
import com.example.MainActivity
import com.example.R
import com.example.VxxLockApp
import com.example.data.AppManagerHelper
import com.example.data.LockSessionManager
import com.example.data.SecurityLogStore
import com.example.data.VxxPrefs
import com.example.security.SecurityManager

/**
 * Battery-friendly foreground service that monitors foreground app transitions via
 * UsageStatsManager on a dedicated background HandlerThread only while the screen
 * is interactive — zero main-thread lag and pauses completely when screen is off.
 * Handles Android 7 (API 24) through Android 17 (API 37) safely.
 */
class AppLockMonitorService : Service() {

    private var pollThread: HandlerThread? = null
    private lateinit var handler: Handler
    private lateinit var prefs: VxxPrefs
    private lateinit var sec: SecurityManager
    private lateinit var logs: SecurityLogStore
    private var usageStatsManager: UsageStatsManager? = null
    @Volatile
    private var isScreenInteractive = true
    private var lastEventTimeMs = 0L
    private var lastLockLaunchMs = 0L
    private var lastLockPkg: String? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    isScreenInteractive = false
                    handler.removeCallbacks(pollRunnable)
                    lastLockPkg = null
                    if (prefs.isAutoLockOnScreenOff) {
                        LockSessionManager.onScreenOff()
                    }
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    isScreenInteractive = true
                    lastEventTimeMs = System.currentTimeMillis() - 1500L
                    schedulePoll()
                }
            }
        }
    }

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!isScreenInteractive || !prefs.isMonitorEnabled) return
            if (!AppManagerHelper.hasUsageAccessPermission(this@AppLockMonitorService)) {
                prefs.setMonitorEnabled(false)
                logs.addLog(SecurityLogStore.LEVEL_WARN, "Monitor paused: Usage Access revoked")
                stopSelf()
                return
            }
            checkForegroundApp()
            handler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        isServiceRunning = true
        pollThread = HandlerThread("vxx_monitor_poll").apply { start() }
        handler = Handler(pollThread!!.looper)
        prefs = VxxPrefs(this)
        sec = SecurityManager(this)
        logs = SecurityLogStore(this)
        usageStatsManager = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        isScreenInteractive = pm?.isInteractive ?: true
        lastEventTimeMs = System.currentTimeMillis() - 2000L

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenReceiver, filter)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always satisfy startForeground() contract on Android 8–17 so
        // ForegroundServiceDidNotStartInTimeException can never occur.
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_REFRESH_NOTIF) {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.notify(NOTIF_ID, notification)
            schedulePoll()
            return START_STICKY
        }

        if (!prefs.isMonitorEnabled || !AppManagerHelper.hasUsageAccessPermission(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        schedulePoll()
        return START_STICKY
    }

    private fun schedulePoll() {
        handler.removeCallbacks(pollRunnable)
        if (isScreenInteractive && prefs.isMonitorEnabled) {
            handler.postDelayed(pollRunnable, POLL_INTERVAL_MS)
        }
    }

    private fun checkForegroundApp() {
        if (!sec.isPinSet) {
            prefs.setMonitorEnabled(false)
            stopSelf()
            return
        }
        val lockedApps = prefs.lockedPackages
        if (lockedApps.isEmpty()) return

        val usm = usageStatsManager ?: return
        val now = System.currentTimeMillis()
        if (now <= lastEventTimeMs) return

        val events = try {
            usm.queryEvents(lastEventTimeMs, now)
        } catch (e: Exception) {
            return
        } ?: return

        val event = UsageEvents.Event()
        var foregroundPkg: String? = null
        var maxTs = lastEventTimeMs
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val isMoveToFg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                event.eventType == UsageEvents.Event.ACTIVITY_RESUMED
            } else {
                @Suppress("DEPRECATION")
                event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
            }
            if (isMoveToFg && !event.packageName.isNullOrEmpty()) {
                foregroundPkg = event.packageName
                if (event.timeStamp >= maxTs) {
                    maxTs = event.timeStamp + 1L
                }
            }
        }
        lastEventTimeMs = maxTs

        val pkg = foregroundPkg ?: return
        if (pkg == packageName) return
        if (AppManagerHelper.isSystemApp(this, pkg)) return

        val timeoutSec = prefs.lockTimeoutSeconds
        LockSessionManager.onForegroundChanged(pkg, timeoutSec, packageName)

        if (lockedApps.contains(pkg) && !LockSessionManager.isTemporarilyUnlocked(pkg, timeoutSec)) {
            val nowMs = System.currentTimeMillis()
            // Debounce duplicate launches within 900ms for the same package
            if (pkg == lastLockPkg && nowMs - lastLockLaunchMs < 900L) return
            lastLockPkg = pkg
            lastLockLaunchMs = nowMs

            if (prefs.isAlertEnabled) {
                val appName = AppManagerHelper.resolveAppName(this, pkg)
                logs.addLog(SecurityLogStore.LEVEL_ALERT, "Alert blocked launch of $appName")
            }

            val lockIntent = Intent(this, LockScreenActivity::class.java).apply {
                putExtra(LockScreenActivity.EXTRA_TARGET_PACKAGE, pkg)
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
            }
            try {
                startActivity(lockIntent)
            } catch (ignored: Exception) {
                // Gracefully ignore OEM background launch restrictions
            }
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(
            this,
            101,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val count = prefs.lockedPackages.size
        val alertState = if (prefs.isAlertEnabled) "ON" else "OFF"
        return NotificationCompat.Builder(this, VxxLockApp.CHANNEL_MONITOR)
            .setSmallIcon(R.drawable.ic_alert_shield)
            .setContentTitle(getString(R.string.notif_monitor_title))
            .setContentText(getString(R.string.notif_monitor_text, count, alertState))
            .setContentIntent(pi)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    override fun onDestroy() {
        isServiceRunning = false
        handler.removeCallbacksAndMessages(null)
        try {
            pollThread?.quitSafely()
        } catch (_: Exception) {
        }
        pollThread = null
        try {
            unregisterReceiver(screenReceiver)
        } catch (ignored: Exception) {
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val POLL_INTERVAL_MS = 650L
        private const val NOTIF_ID = 7001
        private const val ACTION_REFRESH_NOTIF = "com.example.vxxlock.REFRESH_NOTIF"

        @Volatile
        var isServiceRunning: Boolean = false
            private set

        fun startIfPermitted(context: Context) {
            if (!AppManagerHelper.hasUsageAccessPermission(context)) return
            val intent = Intent(context, AppLockMonitorService::class.java)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (ignored: Exception) {
            }
        }

        fun updateNotificationIfRunning(context: Context) {
            if (!isServiceRunning || !VxxPrefs(context).isMonitorEnabled) return
            val intent = Intent(context, AppLockMonitorService::class.java).apply {
                action = ACTION_REFRESH_NOTIF
            }
            try {
                context.startService(intent)
            } catch (ignored: Exception) {
            }
        }

        fun stopService(context: Context) {
            context.stopService(Intent(context, AppLockMonitorService::class.java))
        }
    }
}
