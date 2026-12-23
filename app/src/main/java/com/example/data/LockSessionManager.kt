package com.example.data

import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks temporarily unlocked app packages in memory and enforces lock timeout rules.
 */
object LockSessionManager {

    private val unlockedAtElapsedMs = ConcurrentHashMap<String, Long>()

    @Volatile
    private var lastForegroundPkg: String? = null

    fun markUnlocked(packageName: String) {
        unlockedAtElapsedMs[packageName] = SystemClock.elapsedRealtime()
        lastForegroundPkg = packageName
    }

    fun isTemporarilyUnlocked(packageName: String, timeoutSeconds: Int): Boolean {
        val unlockedAt = unlockedAtElapsedMs[packageName] ?: return false
        return when {
            // Immediate lock: keep unlocked only while continuously in foreground
            timeoutSeconds == 0 -> packageName == lastForegroundPkg
            // After screen off: stay unlocked until onScreenOff() clears sessions
            timeoutSeconds < 0 -> true
            else -> {
                val elapsedSec = (SystemClock.elapsedRealtime() - unlockedAt) / 1000L
                if (elapsedSec <= timeoutSeconds) {
                    true
                } else {
                    unlockedAtElapsedMs.remove(packageName)
                    false
                }
            }
        }
    }

    fun onForegroundChanged(packageName: String, timeoutSeconds: Int, selfPackage: String) {
        if (packageName == selfPackage) return
        val prev = lastForegroundPkg
        if (prev != null && prev != packageName && timeoutSeconds == 0) {
            unlockedAtElapsedMs.remove(prev)
        }
        lastForegroundPkg = packageName
    }

    fun removeSession(packageName: String) {
        unlockedAtElapsedMs.remove(packageName)
        if (lastForegroundPkg == packageName) {
            lastForegroundPkg = null
        }
    }

    fun onScreenOff() {
        unlockedAtElapsedMs.clear()
        lastForegroundPkg = null
    }

    fun clearAll() {
        unlockedAtElapsedMs.clear()
        lastForegroundPkg = null
    }
}
