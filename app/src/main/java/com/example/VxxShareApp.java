package com.example;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.work.Configuration;

import com.example.manager.ThemeManager;
import com.example.service.TelegramSyncWorker;
import com.example.service.TransferService;

public class VxxShareApp extends Application implements Configuration.Provider {

    @NonNull
    @Override
    public Configuration getWorkManagerConfiguration() {
        return new Configuration.Builder()
                .setMinimumLoggingLevel(android.util.Log.INFO)
                .build();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ThemeManager themeManager = new ThemeManager(this);
        ThemeManager.applyNightMode(themeManager.getThemeMode());
        TransferService.ensureChannel(this);
        TelegramSyncWorker.schedule(this);
    }
}
