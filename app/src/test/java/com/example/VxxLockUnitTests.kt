package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.LockSessionManager
import com.example.data.SecurityLogStore
import com.example.data.VxxPrefs
import com.example.security.SecurityManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VxxLockUnitTests {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        SecurityManager(context).clearPin()
        SecurityManager(context).resetSecurityCounters()
        VxxPrefs(context).resetAllPreferences(true)
        SecurityLogStore(context).clearLogs()
        LockSessionManager.clearAll()
    }

    @Test
    fun pinHashVerifyAndLockoutWorkCorrectly() {
        val sec = SecurityManager(context)
        assertFalse(sec.isPinSet)
        assertFalse(sec.setPin("12")) // too short
        assertTrue(sec.setPin("2580"))
        assertTrue(sec.isPinSet)

        assertEquals(
            SecurityManager.AuthResult.Status.SUCCESS,
            sec.verifyPin("2580", 3).status
        )
        assertEquals(
            SecurityManager.AuthResult.Status.WRONG,
            sec.verifyPin("1111", 3).status
        )
        assertEquals(
            SecurityManager.AuthResult.Status.WRONG,
            sec.verifyPin("2222", 3).status
        )
        val thirdFail = sec.verifyPin("3333", 3)
        assertEquals(SecurityManager.AuthResult.Status.LOCKED_OUT, thirdFail.status)
        assertTrue(sec.lockoutRemainingSeconds > 0L)
    }

    @Test
    fun terminalTranscriptAndHistoryPersist() {
        val prefs = VxxPrefs(context)
        prefs.addCommandHistory("#Status")
        prefs.addCommandHistory("#SysInfo")
        assertEquals(listOf("#Status", "#SysInfo"), prefs.commandHistory)

        prefs.appendTerminalTranscript("accent", "VxxLock Ready")
        prefs.appendTerminalTranscript("warning", "Check permissions")
        val lines = prefs.terminalTranscript
        assertEquals(2, lines.size)
        assertEquals("accent", lines[0].colorTag)
        assertEquals("VxxLock Ready", lines[0].text)

        prefs.clearTerminalTranscript()
        assertTrue(prefs.terminalTranscript.isEmpty())
    }

    @Test
    fun securityLogsStoreNewestFirstAndClear() {
        val logs = SecurityLogStore(context)
        logs.addLog(SecurityLogStore.LEVEL_INFO, "First event")
        logs.addLog(SecurityLogStore.LEVEL_ALERT, "Second event")
        val entries = logs.logsNewestFirst
        assertEquals(2, entries.size)
        assertEquals("Second event", entries[0].message)
        assertEquals(SecurityLogStore.LEVEL_ALERT, entries[0].level)
        logs.clearLogs()
        assertEquals(0, logs.count)
    }

    @Test
    fun lockSessionManagerClearsOnScreenOff() {
        LockSessionManager.markUnlocked("com.example.target")
        assertTrue(LockSessionManager.isTemporarilyUnlocked("com.example.target", -1))
        LockSessionManager.onScreenOff()
        assertFalse(LockSessionManager.isTemporarilyUnlocked("com.example.target", -1))
    }

    @Test
    fun prefsPersistFlagsAndBiometricDefaults() {
        val prefs = VxxPrefs(context)
        assertTrue(prefs.isBiometricEnabled)
        prefs.setBiometricEnabled(false)
        assertFalse(prefs.isBiometricEnabled)

        assertFalse(prefs.isSetupWizardDone)
        prefs.setSetupWizardDone(true)
        assertTrue(prefs.isSetupWizardDone)
    }

    @Test
    fun pinLengthAndClearLockedAppsWork() {
        val sec = SecurityManager(context)
        val prefs = VxxPrefs(context)

        assertEquals(0, sec.pinLength)
        assertTrue(sec.setPin("1234"))
        assertEquals(4, sec.pinLength)
        assertEquals(
            SecurityManager.AuthResult.Status.SUCCESS,
            sec.verifyPin("1234", 5).status
        )
        assertEquals(
            SecurityManager.AuthResult.Status.WRONG,
            sec.verifyPin("1233", 5).status
        )

        prefs.setPackageLocked("com.example.whatsapp", true)
        prefs.setPackageLocked("com.example.telegram", true)
        assertEquals(2, prefs.lockedPackages.size)

        // Simulating password disable clearing all app locks
        sec.clearPin()
        prefs.clearAllLockedApps()
        assertEquals(0, sec.pinLength)
        assertTrue(prefs.lockedPackages.isEmpty())
    }

    @Test
    fun photoLogAndIntruderPrefPersist() {
        val prefs = VxxPrefs(context)
        assertFalse(prefs.isIntruderSelfieEnabled)
        prefs.setIntruderSelfieEnabled(true)
        assertTrue(prefs.isIntruderSelfieEnabled)

        val logs = SecurityLogStore(context)
        logs.addLogWithPhoto(SecurityLogStore.LEVEL_ALERT, "Decoy entered", "/tmp/alert_test.jpg")
        val newest = logs.logsNewestFirst[0]
        assertEquals(SecurityLogStore.LEVEL_ALERT, newest.level)
        assertEquals("/tmp/alert_test.jpg", newest.photoPath)
    }

    @Test
    fun terminalTranscriptBatchPreservesOrder() {
        val prefs = VxxPrefs(context)
        prefs.appendTerminalTranscriptBatch(
            listOf(
                VxxPrefs.TerminalLine("accent", "Line 1"),
                VxxPrefs.TerminalLine("primary", "Line 2"),
                VxxPrefs.TerminalLine("warning", "Line 3")
            )
        )
        val lines = prefs.terminalTranscript
        assertEquals(3, lines.size)
        assertEquals("accent", lines[0].colorTag)
        assertEquals("Line 1", lines[0].text)
        assertEquals("Line 2", lines[1].text)
        assertEquals("warning", lines[2].colorTag)
        assertEquals("Line 3", lines[2].text)
    }

    @Test
    fun lockSessionRemoveSinglePackageLeavesOthers() {
        LockSessionManager.markUnlocked("com.example.one")
        LockSessionManager.markUnlocked("com.example.two")
        LockSessionManager.removeSession("com.example.one")
        assertFalse(LockSessionManager.isTemporarilyUnlocked("com.example.one", -1))
        assertTrue(LockSessionManager.isTemporarilyUnlocked("com.example.two", -1))
    }
}
