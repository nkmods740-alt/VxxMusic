package com.example.manager;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import com.example.model.BackendModels;
import com.example.model.FileItem;
import com.example.network.ApiClient;
import com.example.network.VxxApiService;

import java.util.ArrayList;
import java.util.List;

import retrofit2.Response;

public class TelegramBotManager {

    public interface StatusCallback {
        void onResult(boolean ok, String onlineStatus, String proxyStatus, String message);
    }

    public interface PairCallback {
        void onResult(boolean ok, String message);
    }

    public interface PendingCallback {
        void onResult(boolean ok, List<BackendModels.PendingCommand> commands, String message);
    }

    private static final String KEY_LAST_ONLINE_STATUS = "last_online_status";
    private static final String KEY_LAST_PROXY_STATUS = "last_proxy_status";

    private final ApiClient apiClient;
    private final SharedPreferences prefs;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public TelegramBotManager(Context context) {
        this.apiClient = new ApiClient(context);
        this.prefs = context.getApplicationContext().getSharedPreferences(ThemeManager.PREFS_NAME, Context.MODE_PRIVATE);
    }

    public ApiClient getApiClient() {
        return apiClient;
    }

    public String getCachedOnlineStatus() {
        if (!apiClient.isConfigured()) return "Backend HTTPS URL Not Set";
        return prefs.getString(
                KEY_LAST_ONLINE_STATUS,
                apiClient.isPaired()
                        ? "Paired (" + apiClient.getPairedTelegramUser() + ")"
                        : "Configured (Pairing Required)"
        );
    }

    public String getCachedProxyStatus() {
        return prefs.getString(KEY_LAST_PROXY_STATUS, "Direct / Backend Managed");
    }

    public void checkStatus(StatusCallback callback) {
        if (!apiClient.isConfigured()) {
            mainHandler.post(() -> callback.onResult(false, "Not Configured", "Direct", "Set an HTTPS backend URL first."));
            return;
        }
        new Thread(() -> {
            try {
                VxxApiService api = apiClient.createService();
                Response<BackendModels.HealthResponse> res = api.getHealth().execute();
                if (res.isSuccessful() && res.body() != null) {
                    BackendModels.HealthResponse h = res.body();
                    String online = h.telegramConnected
                            ? "Connected (@" + (h.botUsername != null ? h.botUsername : "bot") + ")"
                            : "Telegram Disconnected";
                    String proxy = h.proxyEnabled
                            ? (h.proxyType != null ? h.proxyType.toUpperCase() : "PROXY") + " • " + (h.proxyStatus != null ? h.proxyStatus : "Active")
                            : "Direct";
                    prefs.edit()
                            .putString(KEY_LAST_ONLINE_STATUS, online)
                            .putString(KEY_LAST_PROXY_STATUS, proxy)
                            .apply();
                    mainHandler.post(() -> callback.onResult(true, online, proxy, h.message != null ? h.message : "Backend healthy"));
                } else {
                    String err = "HTTP " + res.code();
                    mainHandler.post(() -> callback.onResult(false, "Error (" + err + ")", getCachedProxyStatus(), "Backend error: " + err));
                }
            } catch (Exception e) {
                mainHandler.post(() -> callback.onResult(false, "Offline / Unreachable", getCachedProxyStatus(), e.getMessage()));
            }
        }, "VxxBotStatus").start();
    }

    public void pairWithCode(String pairingCode, PairCallback callback) {
        if (!apiClient.isConfigured()) {
            mainHandler.post(() -> callback.onResult(false, "Save a valid https:// Backend URL first."));
            return;
        }
        new Thread(() -> {
            try {
                VxxApiService api = apiClient.createService();
                String deviceName = Build.MODEL != null ? Build.MODEL : "Android Device";
                Response<BackendModels.PairResponse> res = api.pairDevice(
                        new BackendModels.PairRequest(pairingCode, deviceName, apiClient.getOrCreateDeviceId())
                ).execute();
                if (res.isSuccessful() && res.body() != null && res.body().ok && res.body().token != null) {
                    apiClient.savePairingSession(res.body().token, res.body().telegramUsername);
                    prefs.edit().putString(KEY_LAST_ONLINE_STATUS, "Paired (" + res.body().telegramUsername + ")").apply();
                    mainHandler.post(() -> callback.onResult(true, "Paired with Telegram user " + res.body().telegramUsername));
                } else {
                    String msg = res.body() != null && res.body().message != null ? res.body().message : "Pairing failed (" + res.code() + ")";
                    mainHandler.post(() -> callback.onResult(false, msg));
                }
            } catch (Exception e) {
                mainHandler.post(() -> callback.onResult(false, "Pairing request failed: " + e.getMessage()));
            }
        }, "VxxBotPair").start();
    }

    public void syncPermittedIndex(List<FileItem> items, PairCallback callback) {
        if (!apiClient.isPaired()) {
            mainHandler.post(() -> callback.onResult(false, "Pair your Telegram account first."));
            return;
        }
        new Thread(() -> {
            try {
                List<BackendModels.IndexedFileMeta> metaList = new ArrayList<>();
                for (FileItem item : items) {
                    if (item.getName().startsWith(".")) continue;
                    metaList.add(new BackendModels.IndexedFileMeta(
                            item.getId(),
                            item.getName(),
                            item.getExtension(),
                            item.getSizeBytes(),
                            item.getSourceLabel(),
                            item.getRelativePath(),
                            item.getParentPath(),
                            item.getParentId(),
                            item.getLastModified(),
                            item.isDirectory()
                    ));
                }
                VxxApiService api = apiClient.createService();
                Response<BackendModels.GenericResponse> res = api.syncPermittedIndex(
                        new BackendModels.IndexSyncRequest(
                                apiClient.getOrCreateDeviceId(),
                                Build.MODEL != null ? Build.MODEL : "Android Device",
                                metaList
                        )
                ).execute();
                if (res.isSuccessful() && res.body() != null && res.body().ok) {
                    mainHandler.post(() -> callback.onResult(true, "Synced " + metaList.size() + " permitted file entries."));
                } else {
                    mainHandler.post(() -> callback.onResult(false, "Sync failed (HTTP " + res.code() + ")"));
                }
            } catch (Exception e) {
                mainHandler.post(() -> callback.onResult(false, "Sync error: " + e.getMessage()));
            }
        }, "VxxSyncIdx").start();
    }
}
