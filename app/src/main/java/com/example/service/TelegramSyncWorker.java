package com.example.service;

import android.content.Context;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.example.manager.FileManager;
import com.example.manager.OnlineTransferManager;
import com.example.manager.TransferHistoryManager;
import com.example.manager.ZipArchiver;
import com.example.model.BackendModels;
import com.example.model.FileItem;
import com.example.network.ApiClient;
import com.example.network.VxxApiService;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import retrofit2.Response;

/**
 * Background-only worker that communicates securely over HTTPS with the Vxx Share backend
 * to sync permitted file metadata and fulfill owner-confirmed Telegram Bot commands.
 * No bot tokens or proxy credentials exist in Android code or UI.
 */
public class TelegramSyncWorker extends Worker {

    private static final String UNIQUE_PERIODIC_NAME = "vxx_telegram_bg_sync";
    private static final String UNIQUE_IMMEDIATE_NAME = "vxx_telegram_bg_immediate";
    private static final String WORK_TAG = "vxx_telegram_sync";

    private static final Object COMMAND_LOCK = new Object();
    private static final Set<String> PROCESSED_COMMAND_IDS = Collections.synchronizedSet(new HashSet<>());

    public TelegramSyncWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    public static void schedule(Context context) {
        Constraints constraints = new Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build();

        OneTimeWorkRequest immediate = new OneTimeWorkRequest.Builder(TelegramSyncWorker.class)
                .setConstraints(constraints)
                .addTag(WORK_TAG)
                .build();

        PeriodicWorkRequest periodic = new PeriodicWorkRequest.Builder(TelegramSyncWorker.class, 15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .addTag(WORK_TAG)
                .build();

        WorkManager wm = WorkManager.getInstance(context.getApplicationContext());
        wm.enqueueUniqueWork(UNIQUE_IMMEDIATE_NAME, ExistingWorkPolicy.REPLACE, immediate);
        wm.enqueueUniquePeriodicWork(UNIQUE_PERIODIC_NAME, ExistingPeriodicWorkPolicy.KEEP, periodic);
    }

    public static void triggerImmediateSync(Context context) {
        Constraints constraints = new Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build();
        OneTimeWorkRequest immediate = new OneTimeWorkRequest.Builder(TelegramSyncWorker.class)
                .setConstraints(constraints)
                .addTag(WORK_TAG)
                .build();
        WorkManager.getInstance(context.getApplicationContext())
                .enqueueUniqueWork(UNIQUE_IMMEDIATE_NAME, ExistingWorkPolicy.REPLACE, immediate);
    }

    public static boolean canSyncWithBackend(ApiClient apiClient) {
        return apiClient != null && apiClient.isPaired();
    }

    @NonNull
    @Override
    public Result doWork() {
        return executeWork(getApplicationContext());
    }

    @NonNull
    public static Result executeWork(Context ctx) {
        ZipArchiver.cleanupStaleTempZips(ctx, 60L * 60L * 1000L);
        ApiClient apiClient = new ApiClient(ctx);
        if (!apiClient.isConfigured()) {
            OnlineTransferManager.setCurrentStatusText(
                    "Configuration Error: Backend HTTPS URL is not set. Configure in Settings."
            );
            return Result.failure();
        }

        // Security Fix: Never silently auto-register; require explicit one-time /pair verification first
        if (!canSyncWithBackend(apiClient)) {
            OnlineTransferManager.setCurrentStatusText("Pairing required • Pair via /pair in Settings");
            return Result.success();
        }

        try {
            VxxApiService api = apiClient.createService();

            // 1. Sync permitted file & folder index metadata (never hidden/private app data)
            FileManager fileManager = new FileManager(ctx);
            List<FileItem> items = fileManager.loadFiles(FileItem.Category.ALL, null);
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
            Response<BackendModels.GenericResponse> syncRes = api.syncPermittedIndex(new BackendModels.IndexSyncRequest(
                    apiClient.getOrCreateDeviceId(),
                    Build.MODEL != null ? Build.MODEL : "Android Device",
                    metaList
            )).execute();
            if (syncRes.code() == 401) {
                apiClient.clearPairingSession();
                OnlineTransferManager.setCurrentStatusText("Session revoked or expired • Re-pair in Settings");
                return Result.success();
            }
            if (!syncRes.isSuccessful()) {
                OnlineTransferManager.setCurrentStatusText("Sync Error (HTTP " + syncRes.code() + ") • Will retry");
                return Result.retry();
            }

            // 3. Poll & execute Telegram-confirmed commands in background
            Response<BackendModels.PendingCommandsResponse> pendingRes =
                    api.getPendingCommands(apiClient.getOrCreateDeviceId()).execute();
            if (pendingRes.code() == 401) {
                apiClient.clearPairingSession();
                OnlineTransferManager.setCurrentStatusText("Session revoked or expired • Re-pair in Settings");
                return Result.success();
            }
            if (!pendingRes.isSuccessful() || pendingRes.body() == null || pendingRes.body().pending == null) {
                OnlineTransferManager.setCurrentStatusText("Synced " + metaList.size() + " items • Ready");
                return Result.success();
            }

            TransferHistoryManager historyManager = new TransferHistoryManager(ctx);
            OnlineTransferManager onlineTransferManager = new OnlineTransferManager(ctx, fileManager, historyManager);

            synchronized (COMMAND_LOCK) {
                for (BackendModels.PendingCommand cmd : pendingRes.body().pending) {
                    if (cmd == null || cmd.commandId == null || PROCESSED_COMMAND_IDS.contains(cmd.commandId)) {
                        continue;
                    }
                    PROCESSED_COMMAND_IDS.add(cmd.commandId);

                    List<FileItem> matched = new ArrayList<>();
                    for (FileItem item : items) {
                        if (!item.isDirectory() && cmd.fileIds != null && cmd.fileIds.contains(item.getId())) {
                            matched.add(item);
                        }
                    }

                    if (matched.isEmpty()) {
                        api.respondToCommand(new BackendModels.CommandApprovalRequest(
                                cmd.commandId, false, "failed", "", "Requested files no longer exist in permitted storage"
                        )).execute();
                        continue;
                    }

                    // Report Transfer in progress
                    api.respondToCommand(new BackendModels.CommandApprovalRequest(
                            cmd.commandId, true, "in_progress", "Transfer in progress (" + matched.size() + " item(s))", null
                    )).execute();

                    if ("send_folder".equals(cmd.type)) {
                        executeFolderZipCommand(ctx, api, fileManager, onlineTransferManager, cmd, matched);
                    } else {
                        executeDirectFilesCommand(api, onlineTransferManager, cmd, matched);
                    }
                }
            }
            if (!OnlineTransferManager.isTransferActive()) {
                OnlineTransferManager.setCurrentStatusText("Synced " + metaList.size() + " items • Ready");
            }
            return Result.success();
        } catch (Exception e) {
            OnlineTransferManager.finishControlFlags("Connection error: " + e.getMessage());
            return Result.retry();
        }
    }

    private static void executeDirectFilesCommand(
            VxxApiService api,
            OnlineTransferManager onlineTransferManager,
            BackendModels.PendingCommand cmd,
            List<FileItem> matched
    ) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        final boolean[] uploadSuccess = {false};
        final String[] uploadSummary = {""};

        onlineTransferManager.uploadFilesToTelegram(matched, cmd.commandId, new OnlineTransferManager.UploadCallback() {
            @Override
            public void onProgress(String fileName, int percent, String statusText) {}

            @Override
            public void onComplete(boolean allOk, String summary) {
                uploadSuccess[0] = allOk;
                uploadSummary[0] = summary;
                latch.countDown();
            }
        });
        latch.await(15, TimeUnit.MINUTES);

        if (OnlineTransferManager.isTransferCancelled()) {
            api.respondToCommand(new BackendModels.CommandApprovalRequest(
                    cmd.commandId, false, "cancelled", "", "Cancelled on Android"
            )).execute();
        } else if (uploadSuccess[0]) {
            api.respondToCommand(new BackendModels.CommandApprovalRequest(
                    cmd.commandId, true, "completed", uploadSummary[0], null
            )).execute();
        } else {
            PROCESSED_COMMAND_IDS.remove(cmd.commandId);
            api.respondToCommand(new BackendModels.CommandApprovalRequest(
                    cmd.commandId, true, "failed", "", uploadSummary[0]
            )).execute();
        }
    }

    private static void executeFolderZipCommand(
            Context ctx,
            VxxApiService api,
            FileManager fileManager,
            OnlineTransferManager onlineTransferManager,
            BackendModels.PendingCommand cmd,
            List<FileItem> matched
    ) throws Exception {
        String folderDisplay = cmd.folderName != null ? cmd.folderName : (cmd.targetName != null ? cmd.targetName : "Folder");
        OnlineTransferManager.resetControlFlags(ctx, cmd.commandId, "Packaging folder " + folderDisplay + "…");
        AtomicBoolean cancelSignal = new AtomicBoolean(false);
        ZipArchiver.ArchiveResult archive = null;

        try {
            while (OnlineTransferManager.isTransferPaused() && !OnlineTransferManager.isTransferCancelled()) {
                OnlineTransferManager.setCurrentStatusText("Paused before packaging " + folderDisplay);
                Thread.sleep(250);
            }
            if (OnlineTransferManager.isTransferCancelled()) {
                cancelSignal.set(true);
                api.respondToCommand(new BackendModels.CommandApprovalRequest(
                        cmd.commandId, false, "cancelled", "", "Cancelled on Android"
                )).execute();
                OnlineTransferManager.finishControlFlags("Folder transfer cancelled");
                return;
            }

            archive = ZipArchiver.createSafeFolderArchive(
                    ctx,
                    fileManager,
                    folderDisplay,
                    cmd.folderId,
                    matched,
                    cmd.splitPartIndex,
                    cmd.splitTotalParts,
                    cancelSignal
            );

            if (OnlineTransferManager.isTransferCancelled()) {
                api.respondToCommand(new BackendModels.CommandApprovalRequest(
                        cmd.commandId, false, "cancelled", "", "Cancelled on Android"
                )).execute();
                OnlineTransferManager.finishControlFlags("Folder transfer cancelled");
                return;
            }

            String baseTail = folderDisplay.contains("/") ? folderDisplay.substring(folderDisplay.lastIndexOf('/') + 1) : folderDisplay;
            String zipName = cmd.splitTotalParts > 1
                    ? FileManager.sanitizeFileName(baseTail) + "_part" + cmd.splitPartIndex + "of" + cmd.splitTotalParts + ".zip"
                    : FileManager.sanitizeFileName(baseTail) + ".zip";
            String caption = "VXX SHARE\nFolder: " + folderDisplay
                    + (cmd.splitTotalParts > 1 ? (" (Part " + cmd.splitPartIndex + "/" + cmd.splitTotalParts + ")") : "")
                    + "\nFiles: " + archive.packagedCount
                    + "\nArchive Size: " + fileManager.formatSize(archive.zipFile.length());

            boolean ok = onlineTransferManager.uploadArchiveSync(
                    archive.zipFile,
                    zipName,
                    caption,
                    cmd.commandId,
                    "folder_zip_" + cmd.splitPartIndex
            );

            if (ok) {
                api.respondToCommand(new BackendModels.CommandApprovalRequest(
                        cmd.commandId, true, "completed", "Uploaded " + zipName, null
                )).execute();
                OnlineTransferManager.finishControlFlags("Uploaded " + zipName);
                TransferService.notifyCompleted(ctx, "Folder Sent to Telegram", zipName + " uploaded safely.");
            } else {
                PROCESSED_COMMAND_IDS.remove(cmd.commandId);
                api.respondToCommand(new BackendModels.CommandApprovalRequest(
                        cmd.commandId, true, "failed", "", "Backend rejected ZIP archive"
                )).execute();
                OnlineTransferManager.finishControlFlags("Folder upload failed");
            }
        } catch (Exception e) {
            PROCESSED_COMMAND_IDS.remove(cmd.commandId);
            api.respondToCommand(new BackendModels.CommandApprovalRequest(
                    cmd.commandId, true, "failed", "", e.getMessage()
            )).execute();
            OnlineTransferManager.finishControlFlags("Folder transfer failed: " + e.getMessage());
        } finally {
            if (archive != null) {
                ZipArchiver.deleteQuietly(archive.zipFile);
            }
            TransferService.stop(ctx);
        }
    }
}
