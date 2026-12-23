package com.example.data;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Local-only security audit log storing failed PIN attempts, lockouts, Alert toggles,
 * biometric/PIN unlocks, and recovery events. No plaintext PINs or keys are ever logged.
 */
public final class SecurityLogStore {

    public static final String LEVEL_INFO = "INFO";
    public static final String LEVEL_WARN = "WARN";
    public static final String LEVEL_ALERT = "ALERT";

    private static final String PREFS_NAME = "vxxlock_sec_logs";
    private static final String KEY_ENTRIES = "log_entries";
    private static final String ENTRY_DELIM = "\u001D";
    private static final String FIELD_DELIM = "\u001E";
    private static final int MAX_ENTRIES = 120;

    private final SharedPreferences prefs;

    public SecurityLogStore(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static final class LogEntry {
        public final String timestamp;
        public final String level;
        public final String message;
        public final String photoPath;

        public LogEntry(String timestamp, String level, String message) {
            this(timestamp, level, message, "");
        }

        public LogEntry(String timestamp, String level, String message, String photoPath) {
            this.timestamp = timestamp;
            this.level = level;
            this.message = message;
            this.photoPath = photoPath == null ? "" : photoPath;
        }
    }

    public synchronized void addLog(String level, String message) {
        addLogWithPhoto(level, message, "");
    }

    public synchronized void addLogWithPhoto(String level, String message, String photoPath) {
        String safeLevel = (level == null || level.isEmpty()) ? LEVEL_INFO : level;
        String safeMsg = (message == null) ? "" : message
                .replace(ENTRY_DELIM, " ")
                .replace(FIELD_DELIM, " ")
                .trim();
        String safePhoto = (photoPath == null) ? "" : photoPath
                .replace(ENTRY_DELIM, "")
                .replace(FIELD_DELIM, "")
                .trim();
        if (safeMsg.isEmpty()) return;

        String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
        List<String> rawList = loadRawList();
        rawList.add(ts + FIELD_DELIM + safeLevel + FIELD_DELIM + safeMsg + FIELD_DELIM + safePhoto);
        while (rawList.size() > MAX_ENTRIES) {
            rawList.remove(0);
        }
        saveRawList(rawList);
    }

    public synchronized List<LogEntry> getLogsNewestFirst() {
        List<String> rawList = loadRawList();
        List<LogEntry> result = new ArrayList<>(rawList.size());
        for (String raw : rawList) {
            String[] parts = raw.split(FIELD_DELIM, 4);
            if (parts.length == 4) {
                result.add(new LogEntry(parts[0], parts[1], parts[2], parts[3]));
            } else if (parts.length == 3) {
                result.add(new LogEntry(parts[0], parts[1], parts[2], ""));
            }
        }
        Collections.reverse(result);
        return result;
    }

    public synchronized int getCount() {
        return loadRawList().size();
    }

    public synchronized void clearLogs() {
        prefs.edit().remove(KEY_ENTRIES).apply();
    }

    private List<String> loadRawList() {
        String raw = prefs.getString(KEY_ENTRIES, "");
        List<String> list = new ArrayList<>();
        if (raw != null && !raw.isEmpty()) {
            String[] parts = raw.split(ENTRY_DELIM);
            for (String p : parts) {
                if (!p.isEmpty()) list.add(p);
            }
        }
        return list;
    }

    private void saveRawList(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(ENTRY_DELIM);
            sb.append(list.get(i));
        }
        prefs.edit().putString(KEY_ENTRIES, sb.toString()).apply();
    }
}
