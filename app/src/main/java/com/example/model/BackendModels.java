package com.example.model;

import java.util.List;

public class BackendModels {

    public static class HealthResponse {
        public boolean ok;
        public String service;
        public boolean telegramConnected;
        public String botUsername;
        public boolean proxyEnabled;
        public boolean startupProxyValid;
        public String startupProxyError;
        public String proxyStatus;
        public String proxyType;
        public String message;
    }

    public static class PairRequest {
        public String pairingCode;
        public String deviceName;
        public String deviceId;

        public PairRequest(String pairingCode, String deviceName, String deviceId) {
            this.pairingCode = pairingCode;
            this.deviceName = deviceName;
            this.deviceId = deviceId;
        }
    }

    public static class PairResponse {
        public boolean ok;
        public String deviceId;
        public String deviceName;
        public String token;
        public String telegramUserId;
        public String telegramUsername;
        public String message;
    }

    public static class DeviceSummary {
        public String deviceId;
        public String deviceName;
        public String telegramUserId;
        public long lastSeen;
        public long updatedAt;
        public int fileCount;
        public boolean isActive;
    }

    public static class DevicesResponse {
        public boolean ok;
        public List<DeviceSummary> devices;
        public String currentDeviceId;
    }

    public static class ServerHistoryEntry {
        public String id;
        public String commandId;
        public String deviceId;
        public String fileName;
        public long sizeBytes;
        public String direction;
        public String status;
        public String details;
        public long createdAt;
    }

    public static class ServerHistoryResponse {
        public boolean ok;
        public List<ServerHistoryEntry> history;
    }

    public static class ProxyConfigRequest {
        public boolean enabled;
        public String type; // "mtproto", "socks5", "https", or "direct"
        public String host;
        public int port;
        public String username;
        public String password;

        public ProxyConfigRequest(boolean enabled, String type, String host, int port, String username, String password) {
            this.enabled = enabled;
            this.type = type;
            this.host = host;
            this.port = port;
            this.username = username;
            this.password = password;
        }
    }

    public static class GenericResponse {
        public boolean ok;
        public String message;
        public String status;
        public String error;
    }

    public static class IndexedFileMeta {
        public String id;
        public String name;
        public String extension;
        public long sizeBytes;
        public String location;
        public String relativePath;
        public String parentPath;
        public String parentId;
        public long lastModified;
        public boolean directory;

        public IndexedFileMeta(
                String id,
                String name,
                String extension,
                long sizeBytes,
                String location,
                String relativePath,
                String parentPath,
                String parentId,
                long lastModified,
                boolean directory
        ) {
            this.id = id;
            this.name = name;
            this.extension = extension;
            this.sizeBytes = sizeBytes;
            this.location = location;
            this.relativePath = relativePath;
            this.parentPath = parentPath;
            this.parentId = parentId;
            this.lastModified = lastModified;
            this.directory = directory;
        }
    }

    public static class IndexSyncRequest {
        public String deviceId;
        public String deviceName;
        public List<IndexedFileMeta> files;

        public IndexSyncRequest(String deviceId, String deviceName, List<IndexedFileMeta> files) {
            this.deviceId = deviceId;
            this.deviceName = deviceName;
            this.files = files;
        }
    }

    public static class PendingCommand {
        public String commandId;
        public String type; // "send_all", "send_file", "send_folder"
        public String command;
        public String requestedBy;
        public String filterExtension;
        public String targetName;
        public String folderId;
        public String folderName;
        public int splitPartIndex;
        public int splitTotalParts;
        public int fileCount;
        public long totalBytes;
        public List<String> fileIds;
        public List<String> fileNames;
        public String status;
        public long createdAt;
    }

    public static class PendingCommandsResponse {
        public boolean ok;
        public List<PendingCommand> pending;
    }

    public static class CommandApprovalRequest {
        public String commandId;
        public boolean approved;
        public String status;
        public String progressText;
        public String error;

        public CommandApprovalRequest(String commandId, boolean approved) {
            this.commandId = commandId;
            this.approved = approved;
        }

        public CommandApprovalRequest(String commandId, boolean approved, String status, String progressText, String error) {
            this.commandId = commandId;
            this.approved = approved;
            this.status = status;
            this.progressText = progressText;
            this.error = error;
        }
    }

    public static class UploadResponse {
        public boolean ok;
        public String fileName;
        public long sizeBytes;
        public String telegramMessageId;
        public String message;
    }
}
