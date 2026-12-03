package com.example.model;

public class TransferRecord {
    private String id;
    private String fileName;
    private long fileSizeBytes;
    private String transferType; // "Wi-Fi Direct", "Local Wi-Fi", "Bluetooth", "Telegram Bot"
    private String direction;    // "Sent" or "Received"
    private String peerName;
    private long timestamp;
    private String status;       // "Success", "Failed", "Cancelled"
    private String details;

    public TransferRecord(
            String id,
            String fileName,
            long fileSizeBytes,
            String transferType,
            String direction,
            String peerName,
            long timestamp,
            String status,
            String details
    ) {
        this.id = id;
        this.fileName = fileName;
        this.fileSizeBytes = fileSizeBytes;
        this.transferType = transferType;
        this.direction = direction;
        this.peerName = peerName;
        this.timestamp = timestamp;
        this.status = status;
        this.details = details;
    }

    public String getId() { return id; }
    public String getFileName() { return fileName; }
    public long getFileSizeBytes() { return fileSizeBytes; }
    public String getTransferType() { return transferType; }
    public String getDirection() { return direction; }
    public String getPeerName() { return peerName; }
    public long getTimestamp() { return timestamp; }
    public String getStatus() { return status; }
    public String getDetails() { return details; }
}
