package com.example.model;

public class PeerDevice {
    public enum Transport {
        WIFI_DIRECT,
        LOCAL_WIFI,
        BLUETOOTH
    }

    private final String id;
    private final String name;
    private final String address;
    private final int port;
    private final Transport transport;
    private final String statusLabel;

    public PeerDevice(String id, String name, String address, int port, Transport transport, String statusLabel) {
        this.id = id;
        this.name = name;
        this.address = address;
        this.port = port;
        this.transport = transport;
        this.statusLabel = statusLabel;
    }

    public String getId() { return id; }
    public String getName() { return name; }
    public String getAddress() { return address; }
    public int getPort() { return port; }
    public Transport getTransport() { return transport; }
    public String getStatusLabel() { return statusLabel; }
}
