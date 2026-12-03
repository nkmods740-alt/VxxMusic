package com.example.manager;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;

import com.example.model.PeerDevice;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public class BluetoothTransferManager {

    public static final UUID VXX_BT_UUID = UUID.fromString("8a4d2c70-9c1f-4d3e-b8c4-567890abcdef");
    public static final String SERVICE_NAME = "VxxShareSecureBT";

    public interface Listener {
        void onBluetoothPeersUpdated(List<PeerDevice> devices);
        void onBluetoothStatus(String status);
        void onBluetoothSocketConnected(BluetoothSocket socket, boolean isServer);
    }

    private final Context context;
    private final BluetoothAdapter adapter;
    private final Listener listener;
    private final List<PeerDevice> discovered = new ArrayList<>();
    private BluetoothServerSocket serverSocket;
    private volatile boolean listening = false;
    private boolean receiverRegistered = false;

    private final BroadcastReceiver btReceiver = new BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        @Override
        public void onReceive(Context ctx, Intent intent) {
            String action = intent.getAction();
            if (BluetoothDevice.ACTION_FOUND.equals(action)) {
                BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (device != null && device.getAddress() != null) {
                    String name = device.getName() != null ? device.getName() : "Bluetooth Device";
                    addOrUpdatePeer(new PeerDevice(
                            device.getAddress(),
                            name,
                            device.getAddress(),
                            0,
                            PeerDevice.Transport.BLUETOOTH,
                            device.getBondState() == BluetoothDevice.BOND_BONDED ? "Paired" : "Discovered"
                    ));
                }
            } else if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(action)) {
                listener.onBluetoothStatus("Bluetooth scan complete (" + discovered.size() + " devices)");
            }
        }
    };

    public BluetoothTransferManager(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        BluetoothManager bm = (BluetoothManager) this.context.getSystemService(Context.BLUETOOTH_SERVICE);
        this.adapter = bm != null ? bm.getAdapter() : BluetoothAdapter.getDefaultAdapter();
    }

    public boolean isSupported() {
        return adapter != null;
    }

    public boolean isEnabled() {
        return adapter != null && adapter.isEnabled();
    }

    @SuppressLint("MissingPermission")
    public String getLocalAddressHint() {
        if (adapter == null) return "";
        try {
            return adapter.getName() != null ? adapter.getName() : "Android BT";
        } catch (Exception e) {
            return "";
        }
    }

    @SuppressLint("MissingPermission")
    public void discoverDevices() {
        if (!isSupported()) {
            listener.onBluetoothStatus("Bluetooth not supported on this device.");
            return;
        }
        if (!isEnabled()) {
            listener.onBluetoothStatus("Bluetooth is disabled. Enable Bluetooth to discover fallback peers.");
            return;
        }
        discovered.clear();
        Set<BluetoothDevice> bonded = adapter.getBondedDevices();
        if (bonded != null) {
            for (BluetoothDevice d : bonded) {
                String name = d.getName() != null ? d.getName() : "Paired BT Device";
                discovered.add(new PeerDevice(
                        d.getAddress(),
                        name,
                        d.getAddress(),
                        0,
                        PeerDevice.Transport.BLUETOOTH,
                        "Paired"
                ));
            }
        }
        listener.onBluetoothPeersUpdated(new ArrayList<>(discovered));

        if (!receiverRegistered) {
            IntentFilter filter = new IntentFilter();
            filter.addAction(BluetoothDevice.ACTION_FOUND);
            filter.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(btReceiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                context.registerReceiver(btReceiver, filter);
            }
            receiverRegistered = true;
        }

        if (adapter.isDiscovering()) {
            adapter.cancelDiscovery();
        }
        adapter.startDiscovery();
        listener.onBluetoothStatus("Scanning Bluetooth devices (fallback)…");
    }

    private void addOrUpdatePeer(PeerDevice device) {
        for (int i = 0; i < discovered.size(); i++) {
            if (discovered.get(i).getAddress().equals(device.getAddress())) {
                discovered.set(i, device);
                listener.onBluetoothPeersUpdated(new ArrayList<>(discovered));
                return;
            }
        }
        discovered.add(device);
        listener.onBluetoothPeersUpdated(new ArrayList<>(discovered));
    }

    @SuppressLint("MissingPermission")
    public void startServerListener() {
        if (!isEnabled() || listening) return;
        listening = true;
        new Thread(() -> {
            try {
                serverSocket = adapter.listenUsingRfcommWithServiceRecord(SERVICE_NAME, VXX_BT_UUID);
                while (listening) {
                    BluetoothSocket client = serverSocket.accept();
                    if (client != null) {
                        listener.onBluetoothSocketConnected(client, true);
                    }
                }
            } catch (IOException ignored) {
            } finally {
                listening = false;
            }
        }, "VxxBtServer").start();
    }

    @SuppressLint("MissingPermission")
    public void connectToDevice(String macAddress) {
        if (!isEnabled()) {
            listener.onBluetoothStatus("Enable Bluetooth first.");
            return;
        }
        new Thread(() -> {
            try {
                if (adapter.isDiscovering()) adapter.cancelDiscovery();
                BluetoothDevice device = adapter.getRemoteDevice(macAddress);
                BluetoothSocket socket = device.createRfcommSocketToServiceRecord(VXX_BT_UUID);
                socket.connect();
                listener.onBluetoothSocketConnected(socket, false);
            } catch (Exception e) {
                listener.onBluetoothStatus("Bluetooth connection failed: " + e.getMessage());
            }
        }, "VxxBtClient").start();
    }

    public void stop() {
        listening = false;
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (IOException ignored) {}
        if (receiverRegistered) {
            try {
                context.unregisterReceiver(btReceiver);
            } catch (Exception ignored) {}
            receiverRegistered = false;
        }
    }
}
