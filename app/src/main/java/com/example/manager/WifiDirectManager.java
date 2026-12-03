package com.example.manager;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pDevice;
import android.net.wifi.p2p.WifiP2pDeviceList;
import android.net.wifi.p2p.WifiP2pInfo;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Build;
import android.os.Looper;

import com.example.model.PeerDevice;

import java.util.ArrayList;
import java.util.List;

public class WifiDirectManager {

    public interface Listener {
        void onPeersUpdated(List<PeerDevice> peers);
        void onGroupConnected(WifiP2pInfo info);
        void onStatusChanged(String status);
    }

    private final Context context;
    private final WifiP2pManager manager;
    private final WifiP2pManager.Channel channel;
    private final Listener listener;
    private boolean registered = false;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        @Override
        public void onReceive(Context ctx, Intent intent) {
            String action = intent.getAction();
            if (WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION.equals(action)) {
                if (manager != null && channel != null) {
                    manager.requestPeers(channel, peerListListener);
                }
            } else if (WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION.equals(action)) {
                if (manager != null && channel != null) {
                    manager.requestConnectionInfo(channel, info -> {
                        if (info != null && info.groupFormed) {
                            listener.onGroupConnected(info);
                        }
                    });
                }
            } else if (WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION.equals(action)) {
                int state = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1);
                if (state == WifiP2pManager.WIFI_P2P_STATE_DISABLED) {
                    listener.onStatusChanged("Wi-Fi Direct is disabled. Please turn on Wi-Fi.");
                }
            }
        }
    };

    private final WifiP2pManager.PeerListListener peerListListener = new WifiP2pManager.PeerListListener() {
        @Override
        public void onPeersAvailable(WifiP2pDeviceList peerList) {
            List<PeerDevice> devices = new ArrayList<>();
            for (WifiP2pDevice d : peerList.getDeviceList()) {
                devices.add(new PeerDevice(
                        d.deviceAddress,
                        d.deviceName != null && !d.deviceName.isEmpty() ? d.deviceName : "Wi-Fi Direct Device",
                        d.deviceAddress,
                        0,
                        PeerDevice.Transport.WIFI_DIRECT,
                        statusToText(d.status)
                ));
            }
            listener.onPeersUpdated(devices);
        }
    };

    public WifiDirectManager(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        this.manager = (WifiP2pManager) this.context.getSystemService(Context.WIFI_P2P_SERVICE);
        this.channel = manager != null ? manager.initialize(this.context, Looper.getMainLooper(), null) : null;
    }

    public boolean isSupported() {
        return manager != null && channel != null;
    }

    public void register() {
        if (registered) return;
        IntentFilter filter = new IntentFilter();
        filter.addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION);
        filter.addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION);
        filter.addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION);
        filter.addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            context.registerReceiver(receiver, filter);
        }
        registered = true;
    }

    public void unregister() {
        if (!registered) return;
        try {
            context.unregisterReceiver(receiver);
        } catch (Exception ignored) {}
        registered = false;
    }

    @SuppressLint("MissingPermission")
    public void discoverPeers() {
        if (!isSupported()) {
            listener.onStatusChanged("Wi-Fi Direct not supported on this device.");
            return;
        }
        register();
        manager.discoverPeers(channel, new WifiP2pManager.ActionListener() {
            @Override
            public void onSuccess() {
                listener.onStatusChanged("Scanning nearby Wi-Fi Direct devices…");
            }

            @Override
            public void onFailure(int reason) {
                listener.onStatusChanged("Wi-Fi Direct scan failed (code " + reason + "). Ensure Wi-Fi is ON.");
            }
        });
    }

    @SuppressLint("MissingPermission")
    public void createGroup() {
        if (!isSupported()) return;
        register();
        manager.createGroup(channel, new WifiP2pManager.ActionListener() {
            @Override
            public void onSuccess() {
                listener.onStatusChanged("Wi-Fi Direct group active");
            }

            @Override
            public void onFailure(int reason) {
                // Group may already exist or device is on standard Wi-Fi LAN; non-fatal
            }
        });
    }

    @SuppressLint("MissingPermission")
    public void removeGroup() {
        if (!isSupported()) return;
        manager.removeGroup(channel, null);
    }

    @SuppressLint("MissingPermission")
    public void connect(String deviceAddress) {
        if (!isSupported()) return;
        WifiP2pConfig config = new WifiP2pConfig();
        config.deviceAddress = deviceAddress;
        manager.connect(channel, config, new WifiP2pManager.ActionListener() {
            @Override
            public void onSuccess() {
                listener.onStatusChanged("Connecting via Wi-Fi Direct…");
            }

            @Override
            public void onFailure(int reason) {
                listener.onStatusChanged("Wi-Fi Direct connect failed (code " + reason + ")");
            }
        });
    }

    private static String statusToText(int status) {
        switch (status) {
            case WifiP2pDevice.AVAILABLE: return "Available";
            case WifiP2pDevice.INVITED: return "Invited";
            case WifiP2pDevice.CONNECTED: return "Connected";
            case WifiP2pDevice.FAILED: return "Failed";
            default: return "Nearby";
        }
    }
}
