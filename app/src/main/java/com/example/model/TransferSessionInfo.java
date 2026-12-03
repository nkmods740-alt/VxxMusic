package com.example.model;

public class TransferSessionInfo {
    public static final long DEFAULT_TTL_MS = 15L * 60L * 1000L;

    public String app = "VXX_SHARE";
    public int version = 1;
    public String deviceName;
    public String ip;
    public int port;
    public String code;
    public String keyHex;
    public String btAddress;
    public long expiresAt;

    public TransferSessionInfo() {}

    public TransferSessionInfo(String deviceName, String ip, int port, String code, String keyHex, String btAddress) {
        this.deviceName = deviceName;
        this.ip = ip;
        this.port = port;
        this.code = code;
        this.keyHex = keyHex;
        this.btAddress = btAddress;
        this.expiresAt = System.currentTimeMillis() + DEFAULT_TTL_MS;
    }

    public boolean isExpired() {
        return expiresAt > 0L && System.currentTimeMillis() > expiresAt;
    }

    public boolean isValid() {
        return "VXX_SHARE".equals(app)
                && ip != null && !ip.trim().isEmpty()
                && code != null && !code.trim().isEmpty()
                && port >= 1 && port <= 65535
                && !isExpired();
    }
}
