package com.example.manager;

import android.content.Context;
import android.content.SharedPreferences;

import com.example.model.TransferRecord;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class TransferHistoryManager {
    private static final String KEY_HISTORY_JSON = "transfer_history_json";
    private static final int MAX_RECORDS = 200;

    private final SharedPreferences prefs;
    private final Gson gson = new Gson();

    public TransferHistoryManager(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(ThemeManager.PREFS_NAME, Context.MODE_PRIVATE);
    }

    public synchronized List<TransferRecord> getHistory() {
        String raw = prefs.getString(KEY_HISTORY_JSON, "[]");
        Type type = new TypeToken<List<TransferRecord>>() {}.getType();
        List<TransferRecord> list = gson.fromJson(raw, type);
        return list == null ? new ArrayList<>() : list;
    }

    public synchronized void addRecord(
            String fileName,
            long fileSizeBytes,
            String transferType,
            String direction,
            String peerName,
            String status,
            String details
    ) {
        List<TransferRecord> current = getHistory();
        TransferRecord record = new TransferRecord(
                UUID.randomUUID().toString(),
                fileName,
                fileSizeBytes,
                transferType,
                direction,
                peerName,
                System.currentTimeMillis(),
                status,
                details
        );
        current.add(0, record);
        if (current.size() > MAX_RECORDS) {
            current = new ArrayList<>(current.subList(0, MAX_RECORDS));
        }
        prefs.edit().putString(KEY_HISTORY_JSON, gson.toJson(current)).apply();
    }

    public synchronized void clearHistory() {
        prefs.edit().remove(KEY_HISTORY_JSON).apply();
    }
}
