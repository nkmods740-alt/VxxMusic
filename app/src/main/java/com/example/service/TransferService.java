package com.example.service;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import com.example.R;

public class TransferService extends Service {
    public static final String CHANNEL_ID = "vxx_transfer_channel";
    public static final int NOTIF_ID_ACTIVE = 4001;
    public static final int NOTIF_ID_COMPLETE = 4002;

    public static final String ACTION_UPDATE = "com.example.action.TRANSFER_UPDATE";
    public static final String ACTION_COMPLETE = "com.example.action.TRANSFER_COMPLETE";
    public static final String ACTION_STOP = "com.example.action.TRANSFER_STOP";

    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_TEXT = "text";
    public static final String EXTRA_PROGRESS = "progress";

    @Override
    public void onCreate() {
        super.onCreate();
        ensureChannel(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }

        String title = intent.getStringExtra(EXTRA_TITLE);
        String text = intent.getStringExtra(EXTRA_TEXT);
        int progress = intent.getIntExtra(EXTRA_PROGRESS, 0);

        if (ACTION_COMPLETE.equals(intent.getAction())) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            showCompletionNotification(this, title != null ? title : "Transfer Complete", text != null ? text : "All files transferred safely.");
            stopSelf();
            return START_NOT_STICKY;
        }

        Notification notif = buildProgressNotification(
                title != null ? title : "Vxx Share Transfer",
                text != null ? text : "Transferring…",
                progress
        );

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                    NOTIF_ID_ACTIVE,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC | ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            );
        } else {
            startForeground(NOTIF_ID_ACTIVE, notif);
        }
        return START_NOT_STICKY;
    }

    private Notification buildProgressNotification(String title, String text, int progress) {
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_transfer)
                .setContentTitle(title)
                .setContentText(text)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setProgress(100, Math.max(0, Math.min(100, progress)), progress <= 0)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build();
    }

    public static void showCompletionNotification(Context context, String title, String text) {
        ensureChannel(context);
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        Notification notif = new NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_shield)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build();
        try {
            nm.notify(NOTIF_ID_COMPLETE, notif);
        } catch (SecurityException ignored) {}
    }

    public static void ensureChannel(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel channel = new NotificationChannel(
                        CHANNEL_ID,
                        context.getString(R.string.notif_channel_transfer_name),
                        NotificationManager.IMPORTANCE_LOW
                );
                channel.setDescription(context.getString(R.string.notif_channel_transfer_desc));
                nm.createNotificationChannel(channel);
            }
        }
    }

    public static void startOrUpdate(Context context, String title, String text, int progress) {
        Intent intent = new Intent(context, TransferService.class);
        intent.setAction(ACTION_UPDATE);
        intent.putExtra(EXTRA_TITLE, title);
        intent.putExtra(EXTRA_TEXT, text);
        intent.putExtra(EXTRA_PROGRESS, progress);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    public static void notifyCompleted(Context context, String title, String text) {
        Intent intent = new Intent(context, TransferService.class);
        intent.setAction(ACTION_COMPLETE);
        intent.putExtra(EXTRA_TITLE, title);
        intent.putExtra(EXTRA_TEXT, text);
        context.startService(intent);
    }

    public static void stop(Context context) {
        Intent intent = new Intent(context, TransferService.class);
        intent.setAction(ACTION_STOP);
        context.startService(intent);
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
