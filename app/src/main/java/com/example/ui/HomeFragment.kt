package com.example.ui

import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.example.AboutMeActivity
import com.example.MainActivity
import com.example.R
import com.example.SecurityLogsActivity
import com.example.SetupWizardActivity
import com.example.data.AppManagerHelper
import com.example.data.LockSessionManager
import com.example.data.SecurityLogStore
import com.example.data.VxxPrefs
import com.example.security.BiometricHelper
import com.example.security.SecurityManager
import com.example.service.AlertTileService
import com.example.service.AppLockMonitorService
import com.example.ui.views.VxxKeyboardView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class HomeFragment : Fragment() {

    private lateinit var prefs: VxxPrefs
    private lateinit var sec: SecurityManager
    private lateinit var logs: SecurityLogStore

    private lateinit var tvTitle: TextView
    private lateinit var tvStatusLine: TextView
    private lateinit var scrollTerminal: ScrollView
    private lateinit var tvOutput: TextView
    private lateinit var tvInput: TextView
    private lateinit var keyboard: VxxKeyboardView

    private val inputBuffer = StringBuilder()
    private val outputBuffer = SpannableStringBuilder()
    private var cursorVisible = true
    private var historyCursor = -1
    private val cursorHandler = Handler(Looper.getMainLooper())

    private val cursorRunnable = object : Runnable {
        override fun run() {
            cursorVisible = !cursorVisible
            renderInputLine()
            cursorHandler.postDelayed(this, 530L)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_home, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext()
        prefs = VxxPrefs(ctx)
        sec = SecurityManager(ctx)
        logs = SecurityLogStore(ctx)

        tvTitle = view.findViewById(R.id.home_title)
        tvStatusLine = view.findViewById(R.id.home_status_line)
        scrollTerminal = view.findViewById(R.id.terminal_scroll)
        tvOutput = view.findViewById(R.id.terminal_output)
        tvInput = view.findViewById(R.id.terminal_input_display)
        keyboard = view.findViewById(R.id.vxx_keyboard)

        val btnClear = view.findViewById<ImageButton>(R.id.btn_terminal_clear)
        val btnToggleKb = view.findViewById<ImageButton>(R.id.btn_keyboard_toggle)
        val btnCopy = view.findViewById<ImageButton>(R.id.btn_terminal_copy)
        val btnPaste = view.findViewById<ImageButton>(R.id.btn_terminal_paste)
        val btnRun = view.findViewById<TextView>(R.id.btn_terminal_run)
        val btnHistUp = view.findViewById<TextView>(R.id.btn_history_up)
        val btnHistDown = view.findViewById<TextView>(R.id.btn_history_down)

        keyboard.setHapticEnabled(prefs.isHapticEnabled)
        keyboard.setKeyListener(object : VxxKeyboardView.KeyListener {
            override fun onText(text: String) {
                inputBuffer.append(text)
                renderInputLine()
            }

            override fun onBackspace() {
                if (inputBuffer.isNotEmpty()) {
                    inputBuffer.deleteCharAt(inputBuffer.length - 1)
                    renderInputLine()
                }
            }

            override fun onEnter() {
                submitCommand()
            }

            override fun onClear() {
                inputBuffer.setLength(0)
                historyCursor = -1
                renderInputLine()
            }
        })

        btnRun.setOnClickListener { submitCommand() }
        btnClear.setOnClickListener { clearTerminal() }
        btnCopy.setOnClickListener { copyCommandToClipboard() }
        btnPaste.setOnClickListener { pasteCommandFromClipboard() }
        btnToggleKb.setOnClickListener {
            keyboard.visibility = if (keyboard.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        btnHistUp.setOnClickListener { stepHistory(-1) }
        btnHistDown.setOnClickListener { stepHistory(1) }

        tvInput.setOnLongClickListener { anchor ->
            val menu = PopupMenu(requireContext(), anchor)
            menu.menu.add(0, 1, 0, "Copy")
            menu.menu.add(0, 2, 1, "Paste")
            menu.menu.add(0, 3, 2, "Clear")
            menu.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> copyCommandToClipboard()
                    2 -> pasteCommandFromClipboard()
                    3 -> {
                        inputBuffer.setLength(0)
                        historyCursor = -1
                        renderInputLine()
                    }
                }
                true
            }
            menu.show()
            true
        }

        restoreOrPrintBanner()
        refreshHeader()
        renderInputLine()
        scrollToBottom()
    }

    override fun onResume() {
        super.onResume()
        refreshHeader()
        keyboard.setHapticEnabled(prefs.isHapticEnabled)
        cursorHandler.removeCallbacks(cursorRunnable)
        cursorHandler.postDelayed(cursorRunnable, 530L)
    }

    override fun onPause() {
        cursorHandler.removeCallbacks(cursorRunnable)
        super.onPause()
    }

    override fun onDestroyView() {
        cursorHandler.removeCallbacksAndMessages(null)
        super.onDestroyView()
    }

    private fun restoreOrPrintBanner() {
        outputBuffer.clear()
        val saved = prefs.terminalTranscript
        if (saved.isEmpty()) {
            printBanner(persist = true)
        } else {
            appendBatch(saved.map { it.text to it.colorTag }, persist = false)
        }
    }

    private fun stepHistory(direction: Int) {
        val history = prefs.commandHistory
        if (history.isEmpty()) {
            Toast.makeText(requireContext(), "No command history yet.", Toast.LENGTH_SHORT).show()
            return
        }
        if (historyCursor == -1) {
            historyCursor = if (direction < 0) history.size - 1 else return
        } else {
            historyCursor += direction
        }
        if (historyCursor < 0) historyCursor = 0
        if (historyCursor >= history.size) {
            historyCursor = -1
            inputBuffer.setLength(0)
        } else {
            inputBuffer.setLength(0)
            inputBuffer.append(history[historyCursor])
        }
        renderInputLine()
    }

    private fun copyCommandToClipboard() {
        val ctx = requireContext()
        val textToCopy = inputBuffer.toString().ifBlank {
            prefs.commandHistory.lastOrNull().orEmpty()
        }
        if (textToCopy.isBlank()) {
            Toast.makeText(ctx, "Nothing to copy.", Toast.LENGTH_SHORT).show()
            return
        }
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("VxxLock Command", textToCopy))
        Toast.makeText(ctx, "Copied: $textToCopy", Toast.LENGTH_SHORT).show()
    }

    private fun pasteCommandFromClipboard() {
        val ctx = requireContext()
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = cm?.primaryClip
        val raw = if (clip != null && clip.itemCount > 0) {
            clip.getItemAt(0).coerceToText(ctx)?.toString().orEmpty()
        } else ""
        val clean = raw.replace("\r", " ").replace("\n", " ").trim()
        if (clean.isEmpty()) {
            Toast.makeText(ctx, "Clipboard is empty.", Toast.LENGTH_SHORT).show()
            return
        }
        inputBuffer.append(clean)
        renderInputLine()
    }

    private fun refreshHeader() {
        tvTitle.text = prefs.customAppName
        val lockedCount = prefs.lockedPackages.size
        val monitorText = if (prefs.isMonitorEnabled) "MONITOR ON" else "MONITOR OFF"
        val alertText = if (prefs.isAlertEnabled) " · ALERT ON" else ""
        tvStatusLine.text = "GUARD: $lockedCount APPS · $monitorText$alertText"
        (activity as? MainActivity)?.syncAlertIndicator()
    }

    private fun renderInputLine() {
        val raw = inputBuffer.toString()
        tvInput.text = if (raw.isEmpty() && !cursorVisible) "" else raw + if (cursorVisible) "▌" else ""
    }

    private fun printBanner(persist: Boolean) {
        appendBatch(
            listOf(
                "╔══════════════════════════════╗" to "accent",
                "║   VxxLock TERMINAL v1.0.0    ║" to "accent",
                "║   DEV: NawabKingMods         ║" to "accent",
                "╚══════════════════════════════╝" to "accent",
                "Type #Help to view available commands." to "secondary"
            ),
            persist = persist
        )
    }

    private fun submitCommand() {
        val raw = inputBuffer.toString().trim()
        inputBuffer.setLength(0)
        historyCursor = -1
        renderInputLine()
        if (raw.isEmpty()) return

        prefs.addCommandHistory(raw)
        appendLine("root@vxxlock:~# $raw", "accent")

        // Support passwordless xlock/<appname> and xunlock/<appname> (including spaces in app names)
        val rawLower = raw.lowercase()
        if (rawLower.startsWith("xlock/")) {
            val target = raw.substring(6).trim()
            cmdQuickLockOrUnlock(target, lock = true)
            scrollToBottom()
            return
        }
        if (rawLower.startsWith("xunlock/")) {
            val target = raw.substring(8).trim()
            cmdQuickLockOrUnlock(target, lock = false)
            scrollToBottom()
            return
        }

        val parts = raw.split("\\s+".toRegex(), limit = 2)
        val cmd = parts[0].lowercase()
        val arg = parts.getOrNull(1)?.trim()

        when (cmd) {
            "#help", "help" -> cmdHelp()
            "#activealart", "#activealert" -> cmdSetAlert(true)
            "#disablealart", "#disablealert" -> cmdSetAlert(false)
            "#keypass" -> cmdKeyPass()
            "#aboutme" -> cmdAboutMe()
            "#version" -> cmdVersion()
            "#status" -> cmdStatus()
            "#sysinfo" -> cmdSysInfo()
            "#logs" -> cmdLogs(arg)
            "#lock" -> cmdLockOrUnlock(arg, lock = true)
            "#unlock" -> cmdLockOrUnlock(arg, lock = false)
            "#monitor" -> cmdMonitor(arg)
            "#setup" -> {
                appendLine("[OK] Launching Setup Wizard...", "accent")
                startActivity(Intent(requireContext(), SetupWizardActivity::class.java))
            }
            "#theme" -> cmdTheme(arg?.lowercase())
            "#clear", "clear" -> clearTerminal()
            "#history", "history" -> cmdHistory()
            "#settings" -> cmdOpenSettings()
            "#lockedapps" -> cmdLockedApps()
            else -> appendLine(
                "Unknown command: '$raw'. Type #Help for valid commands.",
                "warning"
            )
        }
        scrollToBottom()
    }

    private fun cmdHelp() {
        appendBatch(
            listOf(
                "─── AVAILABLE COMMANDS ───" to "accent",
                "xlock/<app>      Quick lock app (NO PIN)" to "accent",
                "xunlock/<app>    Quick unlock app (NO PIN)" to "accent",
                "#Help            Show all commands" to "primary",
                "#ActiveAlart     Enable Alert mode (PIN)" to "primary",
                "#DisableAlart    Disable Alert mode (PIN)" to "primary",
                "#KeyPass         Recovery key status (PIN)" to "primary",
                "#Lock <app>      Lock installed app (PIN)" to "primary",
                "#Unlock <app>    Unlock protected app (PIN)" to "primary",
                "#Monitor on|off  Control lock monitor" to "primary",
                "#Logs [clear]    View/open security logs" to "primary",
                "#SysInfo         Device & biometric info" to "primary",
                "#Setup           Open setup wizard" to "primary",
                "#AboutMe         App & developer info" to "primary",
                "#Version         Version & Android API" to "primary",
                "#Status          Live security diagnostics" to "primary",
                "#Theme [mode]    light | night | system" to "primary",
                "#LockedApps      List locked applications" to "primary",
                "#History         Show command history" to "primary",
                "#Settings        Open Settings tab" to "primary",
                "#Clear           Clear terminal output" to "primary"
            )
        )
    }

    private fun cmdSetAlert(enable: Boolean) {
        if (prefs.isAlertEnabled == enable) {
            appendLine("Alert Mode is already ${if (enable) "ACTIVE" else "INACTIVE"}.", "secondary")
            return
        }
        PinAuthHelper.requirePin(
            context = requireContext(),
            title = if (enable) "ACTIVATE ALERT" else "DEACTIVATE ALERT",
            subtitle = "Authenticate to ${if (enable) "enable" else "disable"} Alert protection."
        ) {
            prefs.setAlertEnabled(enable)
            AlertTileService.requestTileSync(requireContext())
            AppLockMonitorService.updateNotificationIfRunning(requireContext())
            logs.addLog(
                if (enable) SecurityLogStore.LEVEL_ALERT else SecurityLogStore.LEVEL_INFO,
                "Alert Mode ${if (enable) "ENABLED" else "DISABLED"} via terminal"
            )
            refreshHeader()
            appendLine(
                "[OK] Alert Mode is now ${if (enable) "ACTIVE" else "INACTIVE"}.",
                if (enable) "danger" else "accent"
            )
            scrollToBottom()
        }
    }

    private fun cmdKeyPass() {
        appendLine("Awaiting owner authentication for #KeyPass...", "secondary")
        PinAuthHelper.requirePin(
            context = requireContext(),
            title = "#KeyPass VERIFICATION",
            subtitle = "Owner PIN required to view recovery slot info."
        ) {
            val fp = sec.recoveryKeyFingerprint
            appendLine("─── RECOVERY KEY STATUS ───", "accent")
            appendLine("Vault Mode : PBKDF2-HMAC-SHA256 (hashed)", "primary")
            appendLine("Key Slot   : ACTIVE ($fp)", "primary")
            appendLine("Policy     : Secret key & PIN are never shown in plaintext.", "warning")
            appendLine("Tip        : About Me → tap Version 7× for Recovery Console.", "secondary")
            scrollToBottom()
        }
    }

    private fun cmdLogs(arg: String?) {
        if (arg?.equals("clear", ignoreCase = true) == true) {
            PinAuthHelper.requirePin(
                requireContext(),
                title = "CLEAR SECURITY LOGS",
                subtitle = "Owner PIN required to wipe audit logs."
            ) {
                logs.clearLogs()
                appendLine("[OK] Security logs cleared.", "accent")
                scrollToBottom()
            }
            return
        }
        val entries = logs.logsNewestFirst
        if (entries.isEmpty()) {
            appendLine("Security log is empty.", "secondary")
        } else {
            val batch = mutableListOf<Pair<String, String>>()
            batch.add("─── SECURITY LOGS (latest ${entries.take(8).size}/${entries.size}) ───" to "accent")
            entries.take(8).forEach { e ->
                val color = when (e.level) {
                    SecurityLogStore.LEVEL_ALERT -> "danger"
                    SecurityLogStore.LEVEL_WARN -> "warning"
                    else -> "primary"
                }
                batch.add("[${e.timestamp.takeLast(8)}] ${e.level}: ${e.message}" to color)
            }
            appendBatch(batch)
        }
        startActivity(Intent(requireContext(), SecurityLogsActivity::class.java))
    }

    /**
     * Passwordless quick lock/unlock command: xlock/<appname> or xunlock/<appname>.
     * System apps remain strictly blocked from locking.
     */
    private fun cmdQuickLockOrUnlock(query: String, lock: Boolean) {
        if (query.isBlank()) {
            appendLine("Usage: ${if (lock) "xlock/" else "xunlock/"}<app name or package>", "warning")
            return
        }
        val ctx = requireContext()
        viewLifecycleOwner.lifecycleScope.launch {
            val match = findAppMatch(ctx, query, preferLocked = !lock)
            if (!isAdded) return@launch
            if (match == null) {
                val msg = if (lock && AppManagerHelper.isSystemApp(ctx, query)) {
                    "[BLOCKED] System apps cannot be locked."
                } else {
                    "No ${if (lock) "lockable user" else "matching"} app found for '$query'."
                }
                appendLine(msg, "warning")
                scrollToBottom()
                return@launch
            }
            if (lock && AppManagerHelper.isSystemApp(ctx, match.packageName)) {
                appendLine("[BLOCKED] System apps cannot be locked.", "warning")
                scrollToBottom()
                return@launch
            }
            applyLockState(ctx, match.packageName, match.appName, lock, sourceTag = if (lock) "xlock" else "xunlock")
        }
    }

    private fun cmdLockOrUnlock(query: String?, lock: Boolean) {
        if (query.isNullOrBlank()) {
            appendLine("Usage: ${if (lock) "#Lock" else "#Unlock"} <app name or package>", "warning")
            return
        }
        val ctx = requireContext()
        viewLifecycleOwner.lifecycleScope.launch {
            val match = findAppMatch(ctx, query, preferLocked = !lock)
            if (!isAdded) return@launch
            if (match == null) {
                val msg = if (lock && AppManagerHelper.isSystemApp(ctx, query)) {
                    "[BLOCKED] System apps cannot be locked."
                } else {
                    "No lockable user app found matching '$query'."
                }
                appendLine(msg, "warning")
                scrollToBottom()
                return@launch
            }
            if (lock && AppManagerHelper.isSystemApp(ctx, match.packageName)) {
                appendLine("[BLOCKED] System apps cannot be locked.", "warning")
                scrollToBottom()
                return@launch
            }
            PinAuthHelper.requirePin(
                context = ctx,
                title = if (lock) "LOCK ${match.appName}" else "UNLOCK ${match.appName}",
                subtitle = "Owner PIN required to update protection."
            ) {
                applyLockState(ctx, match.packageName, match.appName, lock, sourceTag = "terminal")
            }
        }
    }

    private suspend fun findAppMatch(
        ctx: Context,
        query: String,
        preferLocked: Boolean
    ): AppManagerHelper.AppItem? = withContext(Dispatchers.IO) {
        val q = query.lowercase()
        val lockedPkgs = prefs.lockedPackages
        val apps = AppManagerHelper.loadLaunchableApps(ctx, lockedPkgs, true)
        if (preferLocked && lockedPkgs.isNotEmpty()) {
            val lockedApps = apps.filter { it.isLocked }
            val lockedHit = lockedApps.firstOrNull {
                it.packageName.equals(query, ignoreCase = true) ||
                    it.appName.equals(query, ignoreCase = true)
            } ?: lockedApps.firstOrNull {
                it.appName.lowercase().contains(q) || it.packageName.lowercase().contains(q)
            }
            if (lockedHit != null) return@withContext lockedHit
            // Handle case where a locked package is not currently listed by launcher query
            val rawLockedPkg = lockedPkgs.firstOrNull { pkg ->
                pkg.equals(query, ignoreCase = true) ||
                    AppManagerHelper.resolveAppName(ctx, pkg).equals(query, ignoreCase = true)
            } ?: lockedPkgs.firstOrNull { pkg ->
                pkg.lowercase().contains(q) ||
                    AppManagerHelper.resolveAppName(ctx, pkg).lowercase().contains(q)
            }
            if (rawLockedPkg != null) {
                return@withContext AppManagerHelper.AppItem(
                    rawLockedPkg,
                    AppManagerHelper.resolveAppName(ctx, rawLockedPkg),
                    null,
                    false,
                    true
                )
            }
        }
        apps.firstOrNull {
            it.packageName.equals(query, ignoreCase = true) ||
                it.appName.equals(query, ignoreCase = true)
        } ?: apps.firstOrNull {
            it.appName.lowercase().contains(q) || it.packageName.lowercase().contains(q)
        }
    }

    private fun applyLockState(
        ctx: Context,
        packageName: String,
        appName: String,
        lock: Boolean,
        sourceTag: String
    ) {
        prefs.setPackageLocked(packageName, lock)
        if (!lock) {
            LockSessionManager.removeSession(packageName)
        }
        var warnNoPin = false
        if (lock) {
            if (!sec.isPinSet) {
                warnNoPin = true
            } else if (AppManagerHelper.hasUsageAccessPermission(ctx)) {
                prefs.setMonitorEnabled(true)
                AppLockMonitorService.startIfPermitted(ctx)
            }
        }
        AppLockMonitorService.updateNotificationIfRunning(ctx)
        logs.addLog(
            SecurityLogStore.LEVEL_INFO,
            "${if (lock) "Locked" else "Unlocked"} $appName via $sourceTag"
        )
        refreshHeader()
        val lines = mutableListOf(
            "[OK] $appName ($packageName) is now ${if (lock) "LOCKED" else "UNLOCKED"}." to "accent"
        )
        if (warnNoPin) {
            lines.add("[WARN] Set an owner PIN in Settings to activate locking." to "warning")
        }
        appendBatch(lines)
        scrollToBottom()
    }

    private fun cmdMonitor(arg: String?) {
        val ctx = requireContext()
        when (arg?.lowercase()) {
            "on", "start" -> {
                if (!sec.isPinSet) {
                    appendLine("[WARN] Set an owner PIN in Settings first.", "warning")
                    return
                }
                if (!AppManagerHelper.hasUsageAccessPermission(ctx)) {
                    appendLine("[WARN] Grant Usage Access first. Opening settings...", "warning")
                    try {
                        startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                    } catch (ignored: Exception) {}
                    return
                }
                prefs.setMonitorEnabled(true)
                AppLockMonitorService.startIfPermitted(ctx)
                logs.addLog(SecurityLogStore.LEVEL_INFO, "App Lock Monitor started via terminal")
                refreshHeader()
                appendLine("[OK] App Lock Monitor STARTED.", "accent")
            }
            "off", "stop" -> {
                prefs.setMonitorEnabled(false)
                AppLockMonitorService.stopService(ctx)
                logs.addLog(SecurityLogStore.LEVEL_WARN, "App Lock Monitor stopped via terminal")
                refreshHeader()
                appendLine("[OK] App Lock Monitor STOPPED.", "warning")
            }
            else -> {
                val running = AppLockMonitorService.isServiceRunning
                appendLine("Monitor Setting : ${if (prefs.isMonitorEnabled) "ON" else "OFF"}", "primary")
                appendLine("Service Running : ${if (running) "YES" else "NO"}", if (running) "accent" else "secondary")
                appendLine("Usage: #Monitor on | #Monitor off", "secondary")
            }
        }
    }

    private fun cmdSysInfo() {
        val ctx = requireContext()
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val totalMb = memInfo.totalMem / (1024 * 1024)
        val availMb = memInfo.availMem / (1024 * 1024)

        appendBatch(
            listOf(
                "─── SYSTEM TELEMETRY ───" to "accent",
                "Model     : ${Build.MANUFACTURER} ${Build.MODEL}" to "primary",
                "Android   : ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})" to "primary",
                "RAM       : ${availMb}MB free / ${totalMb}MB total" to "primary",
                "Biometric : ${BiometricHelper.getAvailabilityLabel(ctx)}" to "primary",
                "BatteryOpt: ${if (AppManagerHelper.isBatteryOptimizationIgnored(ctx)) "UNRESTRICTED" else "OPTIMIZED"}" to "primary",
                "Package   : ${ctx.packageName}" to "secondary"
            )
        )
    }

    private fun cmdAboutMe() {
        appendBatch(
            listOf(
                "─── ABOUT VxxLock ───" to "accent",
                "App Name  : ${prefs.customAppName}" to "primary",
                "Package   : ${requireContext().packageName}" to "primary",
                "Version   : ${getString(R.string.app_version)}" to "primary",
                "Developer : ${getString(R.string.dev_name)}" to "primary",
                "YouTube   : ${getString(R.string.dev_youtube)}" to "primary",
                "Telegram  : ${getString(R.string.dev_telegram)}" to "primary"
            )
        )
        startActivity(Intent(requireContext(), AboutMeActivity::class.java))
    }

    private fun cmdVersion() {
        appendBatch(
            listOf(
                "VxxLock v${getString(R.string.app_version)} (Build 1)" to "accent",
                "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})" to "primary",
                "Device: ${Build.MANUFACTURER} ${Build.MODEL}" to "secondary"
            )
        )
    }

    private fun cmdStatus() {
        val ctx = requireContext()
        val usageOk = AppManagerHelper.hasUsageAccessPermission(ctx)
        val overlayOk = AppManagerHelper.hasOverlayPermission(ctx)
        val batteryOk = AppManagerHelper.isBatteryOptimizationIgnored(ctx)
        appendBatch(
            listOf(
                "─── SECURITY STATUS ───" to "accent",
                "PIN Set      : ${if (sec.isPinSet) "YES (PBKDF2)" else "NO"}" to "primary",
                "Biometric    : ${if (prefs.isBiometricEnabled) "ENABLED" else "OFF"} (${BiometricHelper.getAvailabilityLabel(ctx)})" to "primary",
                "Alert Mode   : ${if (prefs.isAlertEnabled) "ACTIVE" else "INACTIVE"}" to if (prefs.isAlertEnabled) "danger" else "primary",
                "Monitor      : ${if (prefs.isMonitorEnabled) "ON" else "OFF"} (Running: ${AppLockMonitorService.isServiceRunning})" to "primary",
                "Locked Apps  : ${prefs.lockedPackages.size}" to "primary",
                "Security Logs: ${logs.count} entries" to "primary",
                "Lock Timeout : ${prefs.timeoutLabel}" to "primary",
                "Usage Access : ${if (usageOk) "GRANTED" else "MISSING"}" to if (usageOk) "accent" else "warning",
                "Overlay Perm : ${if (overlayOk) "GRANTED" else "MISSING"}" to if (overlayOk) "accent" else "warning",
                "Battery Unres: ${if (batteryOk) "YES" else "NO"}" to "secondary"
            )
        )
    }

    private fun cmdTheme(arg: String?) {
        val target = when (arg) {
            "light" -> VxxPrefs.THEME_LIGHT
            "night", "dark" -> VxxPrefs.THEME_NIGHT
            "system" -> VxxPrefs.THEME_SYSTEM
            else -> when (prefs.themeMode) {
                VxxPrefs.THEME_LIGHT -> VxxPrefs.THEME_NIGHT
                VxxPrefs.THEME_NIGHT -> VxxPrefs.THEME_SYSTEM
                else -> VxxPrefs.THEME_LIGHT
            }
        }
        prefs.setThemeMode(target)
        appendLine("[OK] Switching theme to: ${target.uppercase()}", "accent")
        cursorHandler.postDelayed({ prefs.applyTheme() }, 180L)
    }

    private fun cmdHistory() {
        val history = prefs.commandHistory
        if (history.isEmpty()) {
            appendLine("Command history is empty.", "secondary")
            return
        }
        val batch = mutableListOf<Pair<String, String>>()
        batch.add("─── COMMAND HISTORY (${history.size}) ───" to "accent")
        history.forEachIndexed { i, entry ->
            batch.add("${i + 1}. $entry" to "primary")
        }
        appendBatch(batch)
    }

    private fun cmdOpenSettings() {
        appendLine("[OK] Opening Settings...", "accent")
        (activity as? MainActivity)?.switchToTab(2, updateNav = true)
    }

    private fun cmdLockedApps() {
        val locked = prefs.lockedPackages
        if (locked.isEmpty()) {
            appendLine("No apps are currently locked. Go to Apps tab or run xlock/<app>.", "secondary")
            return
        }
        val ctx = requireContext()
        val batch = mutableListOf<Pair<String, String>>()
        batch.add("─── LOCKED APPS (${locked.size}) ───" to "accent")
        locked.sorted().forEachIndexed { idx, pkg ->
            val label = AppManagerHelper.resolveAppName(ctx, pkg)
            batch.add("${idx + 1}. $label ($pkg)" to "primary")
        }
        appendBatch(batch)
    }

    private fun clearTerminal() {
        outputBuffer.clear()
        prefs.clearTerminalTranscript()
        tvOutput.text = ""
        printBanner(persist = true)
    }

    private fun appendLine(text: String, colorTag: String, persist: Boolean = true) {
        appendBatch(listOf(text to colorTag), persist)
    }

    private fun appendBatch(lines: List<Pair<String, String>>, persist: Boolean = true) {
        if (lines.isEmpty()) return
        if (persist) {
            prefs.appendTerminalTranscriptBatch(
                lines.map { (text, tag) -> VxxPrefs.TerminalLine(tag, text) }
            )
        }
        val ctx = context ?: return
        lines.forEach { (text, colorTag) ->
            val colorRes = when (colorTag) {
                "accent" -> R.color.vxx_accent_ink
                "secondary" -> R.color.vxx_text_secondary
                "warning" -> R.color.vxx_warning
                "danger" -> R.color.vxx_danger
                else -> R.color.vxx_text_primary
            }
            val start = outputBuffer.length
            if (start > 0) outputBuffer.append('\n')
            val lineStart = outputBuffer.length
            outputBuffer.append(text)
            val color = ContextCompat.getColor(ctx, colorRes)
            outputBuffer.setSpan(
                ForegroundColorSpan(color),
                lineStart,
                outputBuffer.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        tvOutput.text = outputBuffer
    }

    private fun scrollToBottom() {
        scrollTerminal.post {
            scrollTerminal.fullScroll(View.FOCUS_DOWN)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
