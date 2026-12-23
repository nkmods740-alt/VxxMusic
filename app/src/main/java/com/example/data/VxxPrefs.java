package com.example.data;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.appcompat.app.AppCompatDelegate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Persistent preferences store for VxxLock settings, locked app package list,
 * Alert state, and terminal command history.
 */
public final class VxxPrefs {

    public static final String THEME_LIGHT = "light";
    public static final String THEME_NIGHT = "night";
    public static final String THEME_SYSTEM = "system";

    public static final String ICON_DEFAULT = "default";
    public static final String ICON_CALC = "calc";
    public static final String ICON_TERMINAL = "terminal";
    public static final String ICON_NOTES = "notes";

    public static final String DEFAULT_APP_NAME = "VxxLock";

    private static final String PREFS_NAME = "vxxlock_config_prefs";
    private static final String KEY_THEME = "theme_mode";
    private static final String KEY_APP_NAME = "custom_app_name";
    private static final String KEY_ICON_ALIAS = "active_icon_alias";
    private static final String KEY_LOCKED_APPS = "locked_packages";
    private static final String KEY_ALERT_ENABLED = "alert_enabled";
    private static final String KEY_MONITOR_ENABLED = "monitor_enabled";
    private static final String KEY_TIMEOUT_SECONDS = "lock_timeout_seconds";
    private static final String KEY_MAX_ATTEMPTS = "max_failed_attempts";
    private static final String KEY_AUTOLOCK_SCREEN = "auto_lock_screen_off";
    private static final String KEY_EXCLUDE_SYSTEM = "exclude_system_apps";
    private static final String KEY_HAPTIC = "haptic_enabled";
    private static final String KEY_BIOMETRIC = "biometric_enabled";
    private static final String KEY_INTRUDER_SELFIE = "intruder_selfie_enabled";
    private static final String KEY_SETUP_DONE = "setup_wizard_done";
    private static final String KEY_TERM_TRANSCRIPT = "terminal_transcript";
    private static final String KEY_CMD_HISTORY = "terminal_command_history";
    private static final String HISTORY_DELIM = "\u001F";
    private static final String TRANSCRIPT_DELIM = "\u001D";
    private static final String TRANSCRIPT_PAIR = "\u001E";
    private static final int MAX_HISTORY = 50;
    private static final int MAX_TRANSCRIPT_LINES = 120;

    private final SharedPreferences prefs;

    public VxxPrefs(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public String getThemeMode() {
        return prefs.getString(KEY_THEME, THEME_NIGHT);
    }

    public void setThemeMode(String mode) {
        prefs.edit().putString(KEY_THEME, mode).apply();
    }

    public void applyTheme() {
        String mode = getThemeMode();
        if (THEME_LIGHT.equals(mode)) {
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO);
        } else if (THEME_NIGHT.equals(mode)) {
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES);
        } else {
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);
        }
    }

    public String getCustomAppName() {
        String saved = prefs.getString(KEY_APP_NAME, DEFAULT_APP_NAME);
        return (saved == null || saved.trim().isEmpty()) ? DEFAULT_APP_NAME : saved.trim();
    }

    public void setCustomAppName(String name) {
        String cleaned = (name == null || name.trim().isEmpty()) ? DEFAULT_APP_NAME : name.trim();
        if (cleaned.length() > 24) {
            cleaned = cleaned.substring(0, 24);
        }
        prefs.edit().putString(KEY_APP_NAME, cleaned).apply();
    }

    public String getActiveIconAlias() {
        return prefs.getString(KEY_ICON_ALIAS, ICON_DEFAULT);
    }

    public void setActiveIconAlias(String alias) {
        prefs.edit().putString(KEY_ICON_ALIAS, alias).apply();
    }

    public Set<String> getLockedPackages() {
        Set<String> stored = prefs.getStringSet(KEY_LOCKED_APPS, null);
        return stored == null ? new HashSet<String>() : new HashSet<String>(stored);
    }

    public void setLockedPackages(Set<String> packages) {
        prefs.edit().putStringSet(KEY_LOCKED_APPS, new HashSet<String>(packages)).apply();
    }

    public void setPackageLocked(String packageName, boolean locked) {
        Set<String> current = getLockedPackages();
        if (locked) {
            current.add(packageName);
        } else {
            current.remove(packageName);
        }
        setLockedPackages(current);
    }

    public boolean isPackageLocked(String packageName) {
        return getLockedPackages().contains(packageName);
    }

    public void clearAllLockedApps() {
        prefs.edit().putStringSet(KEY_LOCKED_APPS, new HashSet<String>()).apply();
    }

    public boolean isAlertEnabled() {
        return prefs.getBoolean(KEY_ALERT_ENABLED, false);
    }

    public void setAlertEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_ALERT_ENABLED, enabled).apply();
    }

    public boolean isMonitorEnabled() {
        return prefs.getBoolean(KEY_MONITOR_ENABLED, false);
    }

    public void setMonitorEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_MONITOR_ENABLED, enabled).apply();
    }

    public int getLockTimeoutSeconds() {
        return prefs.getInt(KEY_TIMEOUT_SECONDS, 0);
    }

    public void setLockTimeoutSeconds(int seconds) {
        prefs.edit().putInt(KEY_TIMEOUT_SECONDS, seconds).apply();
    }

    public String getTimeoutLabel() {
        int sec = getLockTimeoutSeconds();
        if (sec == 0) return "Immediate";
        if (sec == 15) return "15 seconds";
        if (sec == 60) return "1 minute";
        if (sec == 300) return "5 minutes";
        return "After screen off";
    }

    public int getMaxFailedAttempts() {
        return prefs.getInt(KEY_MAX_ATTEMPTS, 5);
    }

    public void setMaxFailedAttempts(int max) {
        prefs.edit().putInt(KEY_MAX_ATTEMPTS, Math.max(3, Math.min(10, max))).apply();
    }

    public boolean isAutoLockOnScreenOff() {
        return prefs.getBoolean(KEY_AUTOLOCK_SCREEN, true);
    }

    public void setAutoLockOnScreenOff(boolean enabled) {
        prefs.edit().putBoolean(KEY_AUTOLOCK_SCREEN, enabled).apply();
    }

    public boolean isExcludeSystemApps() {
        return prefs.getBoolean(KEY_EXCLUDE_SYSTEM, true);
    }

    public void setExcludeSystemApps(boolean enabled) {
        prefs.edit().putBoolean(KEY_EXCLUDE_SYSTEM, enabled).apply();
    }

    public boolean isHapticEnabled() {
        return prefs.getBoolean(KEY_HAPTIC, true);
    }

    public void setHapticEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_HAPTIC, enabled).apply();
    }

    public List<String> getCommandHistory() {
        String raw = prefs.getString(KEY_CMD_HISTORY, "");
        List<String> list = new ArrayList<>();
        if (raw != null && !raw.isEmpty()) {
            list.addAll(Arrays.asList(raw.split(HISTORY_DELIM)));
        }
        return list;
    }

    public void addCommandHistory(String command) {
        if (command == null || command.trim().isEmpty()) return;
        List<String> list = getCommandHistory();
        list.add(command.trim());
        while (list.size() > MAX_HISTORY) {
            list.remove(0);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(HISTORY_DELIM);
            sb.append(list.get(i));
        }
        prefs.edit().putString(KEY_CMD_HISTORY, sb.toString()).apply();
    }

    public void clearCommandHistory() {
        prefs.edit().remove(KEY_CMD_HISTORY).apply();
    }

    public boolean isBiometricEnabled() {
        return prefs.getBoolean(KEY_BIOMETRIC, true);
    }

    public void setBiometricEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_BIOMETRIC, enabled).apply();
    }

    public boolean isIntruderSelfieEnabled() {
        return prefs.getBoolean(KEY_INTRUDER_SELFIE, false);
    }

    public void setIntruderSelfieEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_INTRUDER_SELFIE, enabled).apply();
    }

    public boolean isSetupWizardDone() {
        return prefs.getBoolean(KEY_SETUP_DONE, false);
    }

    public void setSetupWizardDone(boolean done) {
        prefs.edit().putBoolean(KEY_SETUP_DONE, done).apply();
    }

    public static final class TerminalLine {
        public final String colorTag;
        public final String text;

        public TerminalLine(String colorTag, String text) {
            this.colorTag = colorTag;
            this.text = text;
        }
    }

    public synchronized List<TerminalLine> getTerminalTranscript() {
        String raw = prefs.getString(KEY_TERM_TRANSCRIPT, "");
        List<TerminalLine> list = new ArrayList<>();
        if (raw != null && !raw.isEmpty()) {
            String[] entries = raw.split(TRANSCRIPT_DELIM);
            for (String e : entries) {
                int sep = e.indexOf(TRANSCRIPT_PAIR);
                if (sep > 0) {
                    list.add(new TerminalLine(e.substring(0, sep), e.substring(sep + 1)));
                }
            }
        }
        return list;
    }

    public synchronized void appendTerminalTranscript(String colorTag, String text) {
        if (text == null) return;
        String safeText = text.replace(TRANSCRIPT_DELIM, " ").replace(TRANSCRIPT_PAIR, " ");
        List<TerminalLine> current = getTerminalTranscript();
        current.add(new TerminalLine(colorTag == null ? "primary" : colorTag, safeText));
        while (current.size() > MAX_TRANSCRIPT_LINES) {
            current.remove(0);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < current.size(); i++) {
            if (i > 0) sb.append(TRANSCRIPT_DELIM);
            TerminalLine line = current.get(i);
            sb.append(line.colorTag).append(TRANSCRIPT_PAIR).append(line.text);
        }
        prefs.edit().putString(KEY_TERM_TRANSCRIPT, sb.toString()).apply();
    }

    public synchronized void appendTerminalTranscriptBatch(List<TerminalLine> lines) {
        if (lines == null || lines.isEmpty()) return;
        List<TerminalLine> current = getTerminalTranscript();
        for (TerminalLine l : lines) {
            if (l == null || l.text == null) continue;
            String safeText = l.text.replace(TRANSCRIPT_DELIM, " ").replace(TRANSCRIPT_PAIR, " ");
            current.add(new TerminalLine(l.colorTag == null ? "primary" : l.colorTag, safeText));
        }
        while (current.size() > MAX_TRANSCRIPT_LINES) {
            current.remove(0);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < current.size(); i++) {
            if (i > 0) sb.append(TRANSCRIPT_DELIM);
            TerminalLine line = current.get(i);
            sb.append(line.colorTag).append(TRANSCRIPT_PAIR).append(line.text);
        }
        prefs.edit().putString(KEY_TERM_TRANSCRIPT, sb.toString()).apply();
    }

    public synchronized void clearTerminalTranscript() {
        prefs.edit().remove(KEY_TERM_TRANSCRIPT).apply();
    }

    public void resetSecuritySettingsOnly() {
        prefs.edit()
                .putBoolean(KEY_ALERT_ENABLED, false)
                .putInt(KEY_TIMEOUT_SECONDS, 0)
                .putInt(KEY_MAX_ATTEMPTS, 5)
                .putBoolean(KEY_AUTOLOCK_SCREEN, true)
                .putBoolean(KEY_BIOMETRIC, true)
                .apply();
    }

    public void resetAllPreferences(boolean clearLockedApps) {
        Set<String> keepApps = clearLockedApps ? new HashSet<String>() : getLockedPackages();
        prefs.edit()
                .putString(KEY_THEME, THEME_NIGHT)
                .putString(KEY_APP_NAME, DEFAULT_APP_NAME)
                .putString(KEY_ICON_ALIAS, ICON_DEFAULT)
                .putStringSet(KEY_LOCKED_APPS, keepApps)
                .putBoolean(KEY_ALERT_ENABLED, false)
                .putBoolean(KEY_MONITOR_ENABLED, false)
                .putInt(KEY_TIMEOUT_SECONDS, 0)
                .putInt(KEY_MAX_ATTEMPTS, 5)
                .putBoolean(KEY_AUTOLOCK_SCREEN, true)
                .putBoolean(KEY_EXCLUDE_SYSTEM, true)
                .putBoolean(KEY_HAPTIC, true)
                .putBoolean(KEY_BIOMETRIC, true)
                .putBoolean(KEY_INTRUDER_SELFIE, false)
                .remove(KEY_SETUP_DONE)
                .remove(KEY_CMD_HISTORY)
                .remove(KEY_TERM_TRANSCRIPT)
                .apply();
    }
}
