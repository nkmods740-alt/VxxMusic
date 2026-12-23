package com.example.data;

import android.app.AppOpsManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.PowerManager;
import android.os.Process;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Helper class for querying launchable apps, switching launcher activity-aliases,
 * and checking Android special permissions safely across API 24–37.
 */
public final class AppManagerHelper {

    private static final String[] ALIAS_CLASSES = new String[] {
            "com.example.IconDefaultAlias",
            "com.example.IconCalcAlias",
            "com.example.IconTerminalAlias",
            "com.example.IconNotesAlias"
    };

    private static final Set<String> CRITICAL_SYSTEM_PACKAGES = new HashSet<>(Arrays.asList(
            "android",
            "com.android.settings",
            "com.android.systemui",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.phone",
            "com.android.server.telecom",
            "com.android.dialer",
            "com.google.android.dialer",
            "com.android.vending"
    ));

    private static final ConcurrentHashMap<String, Boolean> SYSTEM_APP_CACHE = new ConcurrentHashMap<>();
    private static volatile String cachedLauncherPkg = "";
    private static volatile long launcherCacheTimeMs = 0L;
    private static final long LAUNCHER_CACHE_TTL_MS = 60_000L;

    private AppManagerHelper() {}

    public static final class AppItem {
        public final String packageName;
        public final String appName;
        public final Drawable icon;
        public final boolean isSystemApp;
        public boolean isLocked;
        public boolean isSelected;

        public AppItem(String packageName, String appName, Drawable icon, boolean isSystemApp, boolean isLocked) {
            this.packageName = packageName;
            this.appName = appName;
            this.icon = icon;
            this.isSystemApp = isSystemApp;
            this.isLocked = isLocked;
            this.isSelected = false;
        }
    }

    public static List<AppItem> loadLaunchableApps(Context context, Set<String> lockedPackages, boolean excludeSystem) {
        PackageManager pm = context.getPackageManager();
        String selfPkg = context.getPackageName();

        Intent launcherIntent = new Intent(Intent.ACTION_MAIN, null);
        launcherIntent.addCategory(Intent.CATEGORY_LAUNCHER);

        List<ResolveInfo> resolved;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            resolved = pm.queryIntentActivities(launcherIntent, PackageManager.ResolveInfoFlags.of(0));
        } else {
            resolved = pm.queryIntentActivities(launcherIntent, 0);
        }

        Map<String, AppItem> uniqueApps = new HashMap<>();
        Set<String> seen = new HashSet<>();

        for (ResolveInfo ri : resolved) {
            if (ri.activityInfo == null || ri.activityInfo.packageName == null) continue;
            String pkg = ri.activityInfo.packageName;
            if (pkg.equals(selfPkg) || seen.contains(pkg)) continue;
            seen.add(pkg);

            try {
                ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                boolean isSystem = isSystemApp(context, pkg, ai);
                // Strictly exclude system apps so a password is never applied to them.
                if (isSystem) continue;

                CharSequence labelCs = ri.loadLabel(pm);
                String label = (labelCs != null && labelCs.length() > 0) ? labelCs.toString() : pkg;
                Drawable icon = ri.loadIcon(pm);
                boolean locked = lockedPackages.contains(pkg);
                uniqueApps.put(pkg, new AppItem(pkg, label, icon, false, locked));
            } catch (Exception ignored) {
                // Gracefully skip uninstalled or restricted packages
            }
        }

        List<AppItem> result = new ArrayList<>(uniqueApps.values());
        Collections.sort(result, new Comparator<AppItem>() {
            @Override
            public int compare(AppItem a, AppItem b) {
                return a.appName.compareToIgnoreCase(b.appName);
            }
        });
        return result;
    }

    public static boolean isSystemApp(Context context, String packageName) {
        if (packageName == null || packageName.isEmpty()) return true;
        if (CRITICAL_SYSTEM_PACKAGES.contains(packageName)) return true;
        if (packageName.equals(getDefaultLauncherPackage(context))) return true;
        Boolean cached = SYSTEM_APP_CACHE.get(packageName);
        if (cached != null) return cached;
        try {
            ApplicationInfo ai = context.getPackageManager().getApplicationInfo(packageName, 0);
            boolean sys = isSystemApp(context, packageName, ai);
            SYSTEM_APP_CACHE.put(packageName, sys);
            return sys;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isSystemApp(Context context, String packageName, ApplicationInfo ai) {
        if (CRITICAL_SYSTEM_PACKAGES.contains(packageName)) return true;
        if (packageName.equals(getDefaultLauncherPackage(context))) return true;
        return (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                && (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0;
    }

    private static String getDefaultLauncherPackage(Context context) {
        long now = System.currentTimeMillis();
        if (!cachedLauncherPkg.isEmpty() && (now - launcherCacheTimeMs) < LAUNCHER_CACHE_TTL_MS) {
            return cachedLauncherPkg;
        }
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            ResolveInfo ri = context.getPackageManager().resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
            if (ri != null && ri.activityInfo != null && ri.activityInfo.packageName != null) {
                cachedLauncherPkg = ri.activityInfo.packageName;
                launcherCacheTimeMs = now;
                return cachedLauncherPkg;
            }
        } catch (Exception ignored) {
        }
        return cachedLauncherPkg;
    }

    /**
     * Removes any system packages from the locked list so system apps are never blocked.
     */
    public static int pruneSystemAppsFromLocked(Context context, VxxPrefs prefs) {
        Set<String> current = prefs.getLockedPackages();
        if (current.isEmpty()) return 0;
        Set<String> cleaned = new HashSet<>();
        int removed = 0;
        for (String pkg : current) {
            if (isSystemApp(context, pkg)) {
                removed++;
            } else {
                cleaned.add(pkg);
            }
        }
        if (removed > 0) {
            prefs.setLockedPackages(cleaned);
        }
        return removed;
    }

    public static String resolveAppName(Context context, String packageName) {
        try {
            PackageManager pm = context.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(packageName, 0);
            CharSequence label = pm.getApplicationLabel(ai);
            return label != null ? label.toString() : packageName;
        } catch (Exception e) {
            return packageName;
        }
    }

    public static Drawable resolveAppIcon(Context context, String packageName) {
        try {
            return context.getPackageManager().getApplicationIcon(packageName);
        } catch (Exception e) {
            return null;
        }
    }

    public static void switchLauncherIcon(Context context, String aliasKey) {
        String targetClass;
        switch (aliasKey) {
            case VxxPrefs.ICON_CALC:
                targetClass = ALIAS_CLASSES[1];
                break;
            case VxxPrefs.ICON_TERMINAL:
                targetClass = ALIAS_CLASSES[2];
                break;
            case VxxPrefs.ICON_NOTES:
                targetClass = ALIAS_CLASSES[3];
                break;
            default:
                targetClass = ALIAS_CLASSES[0];
                break;
        }

        PackageManager pm = context.getPackageManager();
        String pkg = context.getPackageName();
        for (String cls : ALIAS_CLASSES) {
            int state = cls.equals(targetClass)
                    ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    : PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
            try {
                pm.setComponentEnabledSetting(
                        new ComponentName(pkg, cls),
                        state,
                        PackageManager.DONT_KILL_APP
                );
            } catch (Exception ignored) {
                // Ignore if launcher blocks rapid alias toggling
            }
        }
        new VxxPrefs(context).setActiveIconAlias(aliasKey);
    }

    public static boolean hasUsageAccessPermission(Context context) {
        try {
            AppOpsManager appOps = (AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
            if (appOps == null) return false;
            int mode;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                mode = appOps.unsafeCheckOpNoThrow(
                        AppOpsManager.OPSTR_GET_USAGE_STATS,
                        Process.myUid(),
                        context.getPackageName()
                );
            } else {
                mode = appOps.checkOpNoThrow(
                        AppOpsManager.OPSTR_GET_USAGE_STATS,
                        Process.myUid(),
                        context.getPackageName()
                );
            }
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean hasOverlayPermission(Context context) {
        return Settings.canDrawOverlays(context);
    }

    public static boolean isBatteryOptimizationIgnored(Context context) {
        try {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(context.getPackageName());
        } catch (Exception e) {
            return false;
        }
    }
}
