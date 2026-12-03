package com.example.manager;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;

import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import androidx.documentfile.provider.DocumentFile;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

public class PermissionManager {

    private static final String KEY_ONBOARDING_COMPLETED = "vxx_welcome_setup_completed";

    public static final int STEP_ALL_FILES = 0;
    public static final int STEP_STORAGE = 1;
    public static final int STEP_CAMERA = 2;
    public static final int STEP_INTERNET = 3;
    public static final int STEP_BLUETOOTH = 4;
    public static final int STEP_NEARBY_WIFI = 5;
    public static final int STEP_NOTIFICATIONS = 6;
    public static final int TOTAL_STEPS = 7;

    private final Context context;
    private final SharedPreferences prefs;

    public PermissionManager(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences(ThemeManager.PREFS_NAME, Context.MODE_PRIVATE);
    }

    public boolean isOnboardingCompleted() {
        return prefs.getBoolean(KEY_ONBOARDING_COMPLETED, false);
    }

    public void setOnboardingCompleted(boolean completed) {
        prefs.edit().putBoolean(KEY_ONBOARDING_COMPLETED, completed).apply();
    }

    /**
     * Real OS verification of direct shared storage access:
     * - Android 11+ (API 30+): Environment.isExternalStorageManager()
     * - Android 10 (API 29) & below: runtime READ_EXTERNAL_STORAGE (+ WRITE_EXTERNAL_STORAGE on <= 29)
     */
    public boolean isAllFilesManagerGranted() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                return Environment.isExternalStorageManager();
            } catch (Throwable ignored) {
                try {
                    File extDir = Environment.getExternalStorageDirectory();
                    if (extDir == null) {
                        extDir = new File("/storage/emulated/0");
                    }
                    return Environment.isExternalStorageManager(extDir);
                } catch (Throwable ignored2) {
                    return false;
                }
            }
        }
        return hasLegacyExternalStoragePermissions();
    }

    public boolean hasLegacyExternalStoragePermissions() {
        boolean readOk = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
            boolean writeOk = ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    == PackageManager.PERMISSION_GRANTED;
            return readOk && writeOk;
        }
        return readOk;
    }

    public String[] getRequiredLegacyStoragePermissions() {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
            return new String[]{
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
            };
        } else if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
            return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
        }
        return new String[0];
    }

    /**
     * Step 1: Full All Files Access (MANAGE_EXTERNAL_STORAGE on Android 11+ or legacy storage permission)
     * with Storage Access Framework folder grants as supported fallback.
     * Never relies on any saved boolean preference.
     */
    public boolean hasAllFilesAccess() {
        return isAllFilesManagerGranted() || getPersistedSafFolderCount() > 0;
    }

    public boolean hasDirectSharedStorageAccess() {
        return isAllFilesManagerGranted();
    }

    /**
     * Step 2: Storage & Scoped Media readiness verified against actual OS permissions.
     */
    public boolean hasStoragePermission() {
        if (!isScopedStorageWritable()) {
            return false;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return isAllFilesManagerGranted() || getPersistedSafFolderCount() > 0;
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return isAllFilesManagerGranted()
                    || getPersistedSafFolderCount() > 0
                    || hasLegacyExternalStoragePermissions();
        } else {
            return hasLegacyExternalStoragePermissions() || getPersistedSafFolderCount() > 0;
        }
    }

    public boolean isScopedStorageWritable() {
        File ext = context.getExternalFilesDir(null);
        File root = new File(ext != null ? ext : context.getFilesDir(), "VxxShare");
        if (!root.exists()) {
            root.mkdirs();
        }
        return root.exists() && root.canWrite();
    }

    public String getAndroidStorageVersionSummary() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return "Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + "): All Files Access / SAF";
        } else if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
            return "Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + "): Storage Permission & SAF";
        } else {
            return "Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + "): Shared & App Storage";
        }
    }

    /**
     * Step 3: Camera permission for QR code scanning.
     */
    public boolean hasCameraPermission() {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * Step 4: Manifest-level Internet & Network State check.
     */
    public boolean hasInternetManifestPermissions() {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.INTERNET)
                == PackageManager.PERMISSION_GRANTED
                && ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_NETWORK_STATE)
                == PackageManager.PERMISSION_GRANTED;
    }

    public boolean hasInternetPermission() {
        return hasInternetManifestPermissions();
    }

    public boolean isNetworkCurrentlyAvailable() {
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return false;
        Network network = cm.getActiveNetwork();
        if (network == null) return false;
        NetworkCapabilities caps = cm.getNetworkCapabilities(network);
        return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
    }

    /**
     * Step 5: Bluetooth permissions (Android 12+ nearby vs Android 7-11 location-based discovery).
     */
    public boolean hasBluetoothPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN)
                    == PackageManager.PERMISSION_GRANTED
                    && ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT)
                    == PackageManager.PERMISSION_GRANTED
                    && ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_ADVERTISE)
                    == PackageManager.PERMISSION_GRANTED;
        } else {
            return ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
                    == PackageManager.PERMISSION_GRANTED;
        }
    }

    public String[] getRequiredBluetoothPermissions() {
        List<String> perms = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_SCAN);
            perms.add(Manifest.permission.BLUETOOTH_CONNECT);
            perms.add(Manifest.permission.BLUETOOTH_ADVERTISE);
        } else {
            perms.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        return perms.toArray(new String[0]);
    }

    /**
     * Step 6: Nearby Wi-Fi Devices (Android 13+) or Fine Location (Android 7-12).
     */
    public boolean hasNearbyWifiPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(context, Manifest.permission.NEARBY_WIFI_DEVICES)
                    == PackageManager.PERMISSION_GRANTED;
        } else {
            return ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
                    == PackageManager.PERMISSION_GRANTED;
        }
    }

    public String[] getRequiredNearbyWifiPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return new String[]{Manifest.permission.NEARBY_WIFI_DEVICES};
        } else {
            return new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
        }
    }

    /**
     * Step 7: Notifications permission (POST_NOTIFICATIONS on Android 13+, system channel state on all versions).
     */
    public boolean hasNotificationPermission() {
        boolean channelEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED && channelEnabled;
        }
        return channelEnabled;
    }

    public boolean isNotificationStepGranted() {
        return hasNotificationPermission();
    }

    public boolean isStepGranted(int step) {
        switch (step) {
            case STEP_ALL_FILES:
                return hasAllFilesAccess();
            case STEP_STORAGE:
                return hasStoragePermission();
            case STEP_CAMERA:
                return hasCameraPermission();
            case STEP_INTERNET:
                return hasInternetPermission();
            case STEP_BLUETOOTH:
                return hasBluetoothPermissions();
            case STEP_NEARBY_WIFI:
                return hasNearbyWifiPermissions();
            case STEP_NOTIFICATIONS:
                return isNotificationStepGranted();
            default:
                return false;
        }
    }

    public boolean areAllMandatoryPermissionsGranted() {
        for (int i = 0; i < TOTAL_STEPS; i++) {
            if (!isStepGranted(i)) return false;
        }
        return true;
    }

    public int getGrantedMandatoryCount() {
        int count = 0;
        for (int i = 0; i < TOTAL_STEPS; i++) {
            if (isStepGranted(i)) count++;
        }
        return count;
    }

    public int getPersistedSafFolderCount() {
        List<UriPermission> list = context.getContentResolver().getPersistedUriPermissions();
        int count = 0;
        for (UriPermission perm : list) {
            if (perm.isReadPermission()) {
                try {
                    DocumentFile doc = DocumentFile.fromTreeUri(context, perm.getUri());
                    if (doc != null && doc.exists() && doc.isDirectory()) {
                        count++;
                    }
                } catch (Exception ignored) {}
            }
        }
        return count;
    }

    public int getRawPersistedSafGrantCount() {
        List<UriPermission> list = context.getContentResolver().getPersistedUriPermissions();
        int count = 0;
        for (UriPermission perm : list) {
            if (perm.isReadPermission()) count++;
        }
        return count;
    }

    public boolean hasAnyStorageFolderGrant() {
        return hasAllFilesAccess();
    }

    public String getAllFilesStatusText() {
        if (isAllFilesManagerGranted()) {
            return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                    ? "Granted (All Files Access to /storage/emulated/0/)"
                    : "Granted (Shared Storage Access active)";
        }
        int safCount = getPersistedSafFolderCount();
        if (safCount > 0) {
            return "Granted via SAF Fallback (" + safCount + " folder" + (safCount > 1 ? "s" : "") + ")";
        }
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                ? "Required (Allow All Files Access in Settings or use SAF fallback)"
                : "Required (Grant Storage Permission or select SAF folder)";
    }

    public String getStorageStatusText() {
        if (hasStoragePermission()) {
            if (isAllFilesManagerGranted()) {
                return "Granted (Full Shared Storage & App Storage active)";
            }
            return "Granted (App Storage & SAF Fallback active)";
        }
        return "Required (Grant Storage / All Files Access or SAF folder)";
    }

    public static boolean isAllFilesSettingsSupported(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false;
        PackageManager pm = context.getPackageManager();
        Intent appIntent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.fromParts("package", context.getPackageName(), null));
        if (appIntent.resolveActivity(pm) != null) return true;
        Intent globalIntent = new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
        return globalIntent.resolveActivity(pm) != null;
    }

    public static Intent createAllFilesAccessSettingsIntent(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            PackageManager pm = context.getPackageManager();
            Intent appIntent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
            appIntent.setData(Uri.fromParts("package", context.getPackageName(), null));
            if (appIntent.resolveActivity(pm) != null) {
                return appIntent;
            }
            Intent globalIntent = new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
            if (globalIntent.resolveActivity(pm) != null) {
                return globalIntent;
            }
        }
        return createAppSettingsIntent(context);
    }

    public static Intent createAppSettingsIntent(Context context) {
        Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        intent.setData(Uri.fromParts("package", context.getPackageName(), null));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return intent;
    }

    public static Intent createNotificationSettingsIntent(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            intent.putExtra(Settings.EXTRA_APP_PACKAGE, context.getPackageName());
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            return intent;
        }
        return createAppSettingsIntent(context);
    }
}
