package com.example.manager;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.work.WorkManager;

import com.example.model.BackendModels;
import com.example.model.FileItem;
import com.example.network.ApiClient;
import com.example.network.VxxApiService;
import com.example.service.TransferService;

import java.io.File;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.RequestBody;
import retrofit2.Response;

public class OnlineTransferManager {

    public static final long TELEGRAM_BOT_MAX_BYTES = 50L * 1024L * 1024L;

    public interface UploadCallback {
        void onProgress(String fileName, int percent, String statusText);
        void onComplete(boolean allOk, String summary);
    }

    private static final AtomicBoolean PAUSED = new AtomicBoolean(false);
    private static final AtomicBoolean CANCELLED = new AtomicBoolean(false);
    private static final AtomicBoolean ACTIVE = new AtomicBoolean(false);
    private static volatile String CURRENT_STATUS = "Idle • Ready for Telegram commands";
    private static volatile String ACTIVE_COMMAND_ID = "";

    private final Context context;
    private final FileManager fileManager;
    private final TransferHistoryManager historyManager;
    private final ApiClient apiClient;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public OnlineTransferManager(Context context, FileManager fileManager, TransferHistoryManager historyManager) {
        this.context = context.getApplicationContext();
        this.fileManager = fileManager;
        this.historyManager = historyManager;
        this.apiClient = new ApiClient(context);
    }

    public static boolean isTransferPaused() {
        return PAUSED.get();
    }

    public static void setTransferPaused(boolean paused) {
        PAUSED.set(paused);
        if (ACTIVE.get()) {
            CURRENT_STATUS = paused ? "Paused by user" : "Resuming Telegram transfer…";
        }
    }

    public static boolean isTransferCancelled() {
        return CANCELLED.get();
    }

    public static void cancelActiveTransfer() {
        CANCELLED.set(true);
        PAUSED.set(false);
        if (ACTIVE.get()) {
            CURRENT_STATUS = "Cancelling transfer…";
        }
        if (nullSafeAppContext != null) {
            TransferService.stop(nullSafeAppContext);
        }
    }

    public static void cancelActiveTransfer(Context ctx) {
        if (ctx != null) {
            nullSafeAppContext = ctx.getApplicationContext();
        }
        cancelActiveTransfer();
    }

    private static volatile Context nullSafeAppContext;

    public static void resetControlFlags(Context ctx, String commandId, String initialStatus) {
        nullSafeAppContext = ctx.getApplicationContext();
        CANCELLED.set(false);
        PAUSED.set(false);
        ACTIVE.set(true);
        ACTIVE_COMMAND_ID = commandId != null ? commandId : "";
        CURRENT_STATUS = initialStatus != null ? initialStatus : "Transfer in progress…";
    }

    public static void finishControlFlags(String finalStatus) {
        ACTIVE.set(false);
        ACTIVE_COMMAND_ID = "";
        PAUSED.set(false);
        CURRENT_STATUS = finalStatus != null ? finalStatus : "Idle • Ready";
    }

    public static boolean isTransferActive() {
        return ACTIVE.get();
    }

    public static String getCurrentStatusText() {
        return CURRENT_STATUS;
    }

    public static void setCurrentStatusText(String status) {
        CURRENT_STATUS = status;
    }

    public static String getActiveCommandId() {
        return ACTIVE_COMMAND_ID;
    }

    /**
     * Revokes device JWT on backend (if reachable), clears local tokens, cancels workers,
     * and releases all persistent SAF folder grants.
     */
    public static void revokeAllAccess(Context ctx, Runnable onDone) {
        Context appCtx = ctx.getApplicationContext();
        nullSafeAppContext = appCtx;
        CANCELLED.set(true);
        PAUSED.set(false);
        ACTIVE.set(false);
        ACTIVE_COMMAND_ID = "";
        CURRENT_STATUS = "Revoking access…";

        WorkManager.getInstance(appCtx).cancelAllWorkByTag("vxx_telegram_sync");
        TransferService.stop(appCtx);

        new Thread(() -> {
            ApiClient client = new ApiClient(appCtx);
            if (client.isPaired()) {
                try {
                    client.createService().revokeDevice().execute();
                } catch (Exception ignored) {}
            }
            client.clearPairingSession();
            int released = new FileManager(appCtx).revokeAllPersistedGrants();
            CURRENT_STATUS = "Access revoked (" + released + " folder grant(s) cleared)";
            if (onDone != null) {
                new Handler(Looper.getMainLooper()).post(onDone);
            }
        }, "VxxRevokeAccess").start();
    }

    public void uploadFilesToTelegram(List<FileItem> files, String commandId, UploadCallback callback) {
        if (!apiClient.isPaired()) {
            mainHandler.post(() -> callback.onComplete(false, "Pair with your HTTPS Telegram backend first."));
            return;
        }
        if (files == null || files.isEmpty()) {
            mainHandler.post(() -> callback.onComplete(false, "No files selected to upload."));
            return;
        }

        new Thread(() -> {
            resetControlFlags(context, commandId, "Uploading " + files.size() + " file(s) to Telegram…");
            VxxApiService api = apiClient.createService();
            int success = 0;
            int skippedTooLarge = 0;
            int failed = 0;

            for (int i = 0; i < files.size(); i++) {
                while (PAUSED.get() && !CANCELLED.get()) {
                    CURRENT_STATUS = "Paused (" + success + "/" + files.size() + " sent)";
                    try { Thread.sleep(250); } catch (InterruptedException ignored) { break; }
                }
                if (CANCELLED.get()) break;

                FileItem item = files.get(i);
                if (item.getSizeBytes() > TELEGRAM_BOT_MAX_BYTES) {
                    skippedTooLarge++;
                    historyManager.addRecord(
                            item.getName(),
                            item.getSizeBytes(),
                            "Telegram Bot",
                            "Sent",
                            "Telegram Bot",
                            "Failed",
                            "Exceeds 50 MB Telegram Bot API upload limit"
                    );
                    continue;
                }

                try {
                    MediaType mediaType = MediaType.parse(item.getMimeType());
                    ApiClient.StreamingProgressRequestBody body = new ApiClient.StreamingProgressRequestBody(
                            fileManager,
                            item,
                            mediaType != null ? mediaType : MediaType.parse("application/octet-stream"),
                            (written, total) -> {
                                int pct = total > 0 ? (int) ((written * 100L) / total) : 100;
                                String status = "Uploading " + item.getName() + " (" + pct + "%)";
                                CURRENT_STATUS = status;
                                mainHandler.post(() -> callback.onProgress(item.getName(), pct,
                                        "Uploading " + fileManager.formatSize(written) + " / " + fileManager.formatSize(total)));
                                TransferService.startOrUpdate(context, "Uploading to Telegram", item.getName(), pct);
                            }
                    );
                    MultipartBody.Part part = MultipartBody.Part.createFormData("file", item.getName(), body);
                    RequestBody namePart = RequestBody.create(MediaType.parse("text/plain"), item.getName());
                    RequestBody captionPart = RequestBody.create(MediaType.parse("text/plain"),
                            "VXX SHARE\nFile: " + item.getName() + "\nSize: " + fileManager.formatSize(item.getSizeBytes()));
                    RequestBody cmdPart = RequestBody.create(MediaType.parse("text/plain"), commandId != null ? commandId : "");
                    RequestBody fileIdPart = RequestBody.create(MediaType.parse("text/plain"), item.getId());

                    Response<BackendModels.UploadResponse> res = api.uploadFileToTelegram(part, namePart, captionPart, cmdPart, fileIdPart).execute();
                    if (res.isSuccessful() && res.body() != null && res.body().ok) {
                        success++;
                        historyManager.addRecord(
                                item.getName(),
                                item.getSizeBytes(),
                                "Telegram Bot",
                                "Sent",
                                "Telegram Bot",
                                "Success",
                                "Sent via HTTPS backend"
                        );
                    } else if (res.code() == 409) {
                        historyManager.addRecord(
                                item.getName(),
                                item.getSizeBytes(),
                                "Telegram Bot",
                                "Sent",
                                "Telegram Bot",
                                "Skipped",
                                "Duplicate upload blocked by backend"
                        );
                    } else {
                        failed++;
                        String msg = res.body() != null && res.body().message != null ? res.body().message : "HTTP " + res.code();
                        historyManager.addRecord(
                                item.getName(),
                                item.getSizeBytes(),
                                "Telegram Bot",
                                "Sent",
                                "Telegram Bot",
                                "Failed",
                                msg
                        );
                    }
                } catch (Exception e) {
                    failed++;
                    historyManager.addRecord(
                            item.getName(),
                            item.getSizeBytes(),
                            "Telegram Bot",
                            "Sent",
                            "Telegram Bot",
                            "Failed",
                            e.getMessage()
                    );
                }
            }

            if (CANCELLED.get()) {
                finishControlFlags("Transfer cancelled");
                TransferService.stop(context);
                mainHandler.post(() -> callback.onComplete(false, "Transfer cancelled by user."));
                return;
            }

            String summary = "Uploaded " + success + "/" + files.size() + " file(s) to Telegram."
                    + (skippedTooLarge > 0 ? " (" + skippedTooLarge + " skipped >50MB)" : "");
            boolean allOk = success > 0 && failed == 0;
            finishControlFlags(allOk ? "Last transfer completed (" + success + " file(s))" : "Completed with errors: " + summary);
            TransferService.notifyCompleted(context, "Telegram Upload Complete", summary);
            mainHandler.post(() -> callback.onComplete(allOk, summary));
        }, "VxxOnlineUpload").start();
    }

    public boolean uploadArchiveSync(
            File zipFile,
            String displayArchiveName,
            String caption,
            String commandId,
            String fileId
    ) throws Exception {
        if (!apiClient.isPaired()) {
            throw new IllegalStateException("Device not paired.");
        }
        if (CANCELLED.get()) {
            return false;
        }
        if (zipFile == null || !zipFile.exists()) {
            throw new IllegalStateException("Archive file missing.");
        }
        if (zipFile.length() > TELEGRAM_BOT_MAX_BYTES) {
            throw new IllegalStateException("Archive exceeds 50 MB Telegram upload limit.");
        }

        VxxApiService api = apiClient.createService();
        ApiClient.StreamingProgressRequestBody body = new ApiClient.StreamingProgressRequestBody(
                zipFile,
                MediaType.parse("application/zip"),
                (written, total) -> {
                    int pct = total > 0 ? (int) ((written * 100L) / total) : 100;
                    CURRENT_STATUS = "Uploading " + displayArchiveName + " (" + pct + "%)";
                    TransferService.startOrUpdate(context, "Uploading Folder Archive", displayArchiveName, pct);
                }
        );

        MultipartBody.Part part = MultipartBody.Part.createFormData("file", displayArchiveName, body);
        RequestBody namePart = RequestBody.create(MediaType.parse("text/plain"), displayArchiveName);
        RequestBody captionPart = RequestBody.create(MediaType.parse("text/plain"), caption);
        RequestBody cmdPart = RequestBody.create(MediaType.parse("text/plain"), commandId != null ? commandId : "");
        RequestBody fileIdPart = RequestBody.create(MediaType.parse("text/plain"), fileId != null ? fileId : "");

        Response<BackendModels.UploadResponse> res = api.uploadFileToTelegram(part, namePart, captionPart, cmdPart, fileIdPart).execute();
        boolean ok = res.isSuccessful() && res.body() != null && res.body().ok;
        historyManager.addRecord(
                displayArchiveName,
                zipFile.length(),
                "Telegram Bot (ZIP)",
                "Sent",
                "Telegram Bot",
                ok ? "Success" : "Failed",
                ok ? "Folder archive uploaded" : ("HTTP " + res.code())
        );
        return ok;
    }
}
