package com.example.ui;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothSocket;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.net.wifi.p2p.WifiP2pInfo;
import android.os.Build;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.R;
import com.example.adapter.PeerAdapter;
import com.example.manager.BluetoothTransferManager;
import com.example.manager.FileManager;
import com.example.manager.OfflineTransferManager;
import com.example.manager.PermissionManager;
import com.example.manager.TransferHistoryManager;
import com.example.manager.WifiDirectManager;
import com.example.model.FileItem;
import com.example.model.PeerDevice;
import com.example.model.TransferSessionInfo;
import com.example.ui.widget.RadarPulseView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.gson.Gson;

import java.util.ArrayList;
import java.util.List;

public class TransferFragment extends Fragment implements
        OfflineTransferManager.TransferEvents,
        WifiDirectManager.Listener,
        BluetoothTransferManager.Listener {

    private FileManager fileManager;
    private PermissionManager permissionManager;
    private TransferHistoryManager historyManager;
    private OfflineTransferManager offlineManager;
    private WifiDirectManager wifiDirectManager;
    private BluetoothTransferManager bluetoothManager;

    private final List<FileItem> sendQueue = new ArrayList<>();
    private final List<PeerDevice> combinedPeers = new ArrayList<>();
    private PeerAdapter peerAdapter;
    private final Gson gson = new Gson();

    private View cardSend, cardReceive, layoutSenderSession, cardActiveTransfer;
    private MaterialCardView cardTabSend, cardTabReceive;
    private RadarPulseView radarPulseView;
    private TextView tvSendQueueSummary, tvConnectionCode, tvSessionEndpoint, tvConnectedPeerInfo;
    private TextView tvDiscoveryStatus, tvPeersEmpty, tvActiveFileName, tvActiveStats;
    private ImageView ivSessionQr;
    private LinearProgressIndicator progressActive;
    private MaterialButton btnCreateSession, btnPauseResume;

    private boolean isSessionActive = false;
    private boolean pendingQrScan = false;
    private boolean pendingWifiDiscovery = false;
    private boolean pendingBtDiscovery = false;
    private String activeBtCode = "";

    private ActivityResultLauncher<String[]> pickOfflineFilesLauncher;
    private ActivityResultLauncher<Uri> pickOfflineFolderLauncher;
    private ActivityResultLauncher<Intent> qrScannerLauncher;
    private ActivityResultLauncher<String> cameraPermLauncher;
    private ActivityResultLauncher<String[]> nearbyPermLauncher;
    private ActivityResultLauncher<String[]> btPermLauncher;
    private ActivityResultLauncher<String> notifPermLauncher;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        fileManager = new FileManager(requireContext());
        permissionManager = new PermissionManager(requireContext());
        historyManager = new TransferHistoryManager(requireContext());
        offlineManager = new OfflineTransferManager(requireContext(), fileManager, historyManager, this);
        wifiDirectManager = new WifiDirectManager(requireContext(), this);
        bluetoothManager = new BluetoothTransferManager(requireContext(), this);

        pickOfflineFilesLauncher = registerForActivityResult(new ActivityResultContracts.OpenMultipleDocuments(), uris -> {
            if (uris != null && !uris.isEmpty()) {
                for (Uri u : uris) {
                    FileItem item = fileManager.buildItemFromUri(u, "Transfer Queue");
                    if (item != null) sendQueue.add(item);
                }
                updateQueueSummaries();
            }
        });

        pickOfflineFolderLauncher = registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(), treeUri -> {
            if (treeUri != null) {
                new Thread(() -> {
                    List<FileItem> folderFiles = fileManager.enumerateFolderFiles(treeUri);
                    if (!isAdded()) return;
                    requireActivity().runOnUiThread(() -> {
                        sendQueue.addAll(folderFiles);
                        updateQueueSummaries();
                        Toast.makeText(requireContext(), "Added " + folderFiles.size() + " file(s) from folder.", Toast.LENGTH_SHORT).show();
                    });
                }).start();
            }
        });

        qrScannerLauncher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), res -> {
            if (res.getResultCode() == Activity.RESULT_OK && res.getData() != null) {
                String payload = res.getData().getStringExtra(QrScannerActivity.EXTRA_QR_PAYLOAD);
                if (payload != null) {
                    try {
                        TransferSessionInfo info = gson.fromJson(payload, TransferSessionInfo.class);
                        if (info != null && info.isValid()) {
                            Toast.makeText(requireContext(), "Connecting to " + info.deviceName + "…", Toast.LENGTH_SHORT).show();
                            offlineManager.connectAndReceiveTcp(info);
                        } else {
                            Toast.makeText(requireContext(),
                                    info != null && info.isExpired() ? "QR session expired. Ask sender for a new QR." : "Invalid Vxx Share QR code.",
                                    Toast.LENGTH_LONG).show();
                        }
                    } catch (Exception e) {
                        Toast.makeText(requireContext(), "Invalid Vxx Share QR code.", Toast.LENGTH_SHORT).show();
                    }
                }
            }
        });

        cameraPermLauncher = registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
            if (granted && pendingQrScan) {
                pendingQrScan = false;
                qrScannerLauncher.launch(new Intent(requireContext(), QrScannerActivity.class));
            } else if (!granted) {
                Toast.makeText(requireContext(), "Camera permission is needed to scan QR codes.", Toast.LENGTH_LONG).show();
            }
        });

        nearbyPermLauncher = registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), map -> {
            if (permissionManager.hasNearbyWifiPermissions() && pendingWifiDiscovery) {
                pendingWifiDiscovery = false;
                startWifiDiscovery();
            } else {
                Toast.makeText(requireContext(), "Nearby Wi-Fi permission is required for Wi-Fi Direct discovery.", Toast.LENGTH_LONG).show();
            }
        });

        btPermLauncher = registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), map -> {
            if (permissionManager.hasBluetoothPermissions() && pendingBtDiscovery) {
                pendingBtDiscovery = false;
                bluetoothManager.discoverDevices();
            } else {
                Toast.makeText(requireContext(), "Bluetooth permission is required for Bluetooth discovery.", Toast.LENGTH_LONG).show();
            }
        });

        notifPermLauncher = registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {});
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_transfer, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        cardSend = view.findViewById(R.id.card_offline_send);
        cardReceive = view.findViewById(R.id.card_offline_receive);
        cardTabSend = view.findViewById(R.id.btn_tab_send);
        cardTabReceive = view.findViewById(R.id.btn_tab_receive);
        radarPulseView = view.findViewById(R.id.radar_pulse_view);
        layoutSenderSession = view.findViewById(R.id.layout_sender_session);
        cardActiveTransfer = view.findViewById(R.id.card_active_transfer);

        tvSendQueueSummary = view.findViewById(R.id.tv_send_queue_summary);
        ivSessionQr = view.findViewById(R.id.iv_session_qr);
        tvConnectionCode = view.findViewById(R.id.tv_connection_code);
        tvSessionEndpoint = view.findViewById(R.id.tv_session_endpoint);
        tvConnectedPeerInfo = view.findViewById(R.id.tv_connected_peer_info);
        tvDiscoveryStatus = view.findViewById(R.id.tv_discovery_status);
        tvPeersEmpty = view.findViewById(R.id.tv_peers_empty);
        tvActiveFileName = view.findViewById(R.id.tv_active_file_name);
        tvActiveStats = view.findViewById(R.id.tv_active_transfer_stats);
        progressActive = view.findViewById(R.id.progress_active_transfer);
        btnCreateSession = view.findViewById(R.id.btn_create_session);
        btnPauseResume = view.findViewById(R.id.btn_pause_resume);

        RecyclerView rvPeers = view.findViewById(R.id.rv_nearby_peers);
        peerAdapter = new PeerAdapter(this::handlePeerConnectClick);
        rvPeers.setLayoutManager(new LinearLayoutManager(requireContext()));
        rvPeers.setAdapter(peerAdapter);

        cardTabSend.setOnClickListener(v -> showSendTab());
        cardTabReceive.setOnClickListener(v -> showReceiveTab());
        showSendTab();

        view.findViewById(R.id.btn_pick_send_files).setOnClickListener(v -> pickOfflineFilesLauncher.launch(new String[]{"*/*"}));
        view.findViewById(R.id.btn_pick_send_folder).setOnClickListener(v -> pickOfflineFolderLauncher.launch(null));

        btnCreateSession.setOnClickListener(v -> {
            if (isSessionActive) {
                offlineManager.stopSession();
                bluetoothManager.stop();
                wifiDirectManager.removeGroup();
            } else {
                requestNotificationPermissionIfNeeded();
                if (permissionManager.hasNearbyWifiPermissions()) {
                    wifiDirectManager.createGroup();
                }
                if (permissionManager.hasBluetoothPermissions() && bluetoothManager.isEnabled()) {
                    bluetoothManager.startServerListener();
                }
                offlineManager.startSenderSession(sendQueue, bluetoothManager.getLocalAddressHint());
            }
        });

        view.findViewById(R.id.btn_scan_qr).setOnClickListener(v -> {
            if (permissionManager.hasCameraPermission()) {
                qrScannerLauncher.launch(new Intent(requireContext(), QrScannerActivity.class));
            } else {
                pendingQrScan = true;
                new MaterialAlertDialogBuilder(requireContext())
                        .setTitle("Camera Permission")
                        .setMessage("Camera access is used only to scan Vxx Share pairing QR codes.")
                        .setPositiveButton("Allow", (d, w) -> cameraPermLauncher.launch(Manifest.permission.CAMERA))
                        .setNegativeButton("Cancel", null)
                        .show();
            }
        });

        view.findViewById(R.id.btn_discover_wifi_p2p).setOnClickListener(v -> {
            if (permissionManager.hasNearbyWifiPermissions()) {
                startWifiDiscovery();
            } else {
                pendingWifiDiscovery = true;
                new MaterialAlertDialogBuilder(requireContext())
                        .setTitle("Nearby Devices Permission")
                        .setMessage("Vxx Share needs Nearby Wi-Fi permission to discover nearby devices offline without internet.")
                        .setPositiveButton("Allow", (d, w) -> nearbyPermLauncher.launch(permissionManager.getRequiredNearbyWifiPermissions()))
                        .setNegativeButton("Cancel", null)
                        .show();
            }
        });

        view.findViewById(R.id.btn_discover_bluetooth).setOnClickListener(v -> {
            if (permissionManager.hasBluetoothPermissions()) {
                if (radarPulseView != null) radarPulseView.setScanningActive(true);
                bluetoothManager.discoverDevices();
            } else {
                pendingBtDiscovery = true;
                new MaterialAlertDialogBuilder(requireContext())
                        .setTitle("Bluetooth Permission")
                        .setMessage("Bluetooth permission enables offline device discovery & fallback transfers.")
                        .setPositiveButton("Allow", (d, w) -> btPermLauncher.launch(permissionManager.getRequiredBluetoothPermissions()))
                        .setNegativeButton("Cancel", null)
                        .show();
            }
        });

        btnPauseResume.setOnClickListener(v -> {
            boolean next = !offlineManager.isPaused();
            offlineManager.setPaused(next);
            btnPauseResume.setText(next ? R.string.btn_resume : R.string.btn_pause);
            btnPauseResume.setIconResource(next ? R.drawable.ic_play : R.drawable.ic_pause);
        });

        view.findViewById(R.id.btn_cancel_transfer).setOnClickListener(v -> offlineManager.cancelActiveTransfer());

        updateQueueSummaries();
    }

    public void enqueueFilesFromHome(List<FileItem> items) {
        showSendTab();
        if (items == null || items.isEmpty()) return;
        sendQueue.clear();
        sendQueue.addAll(items);
        updateQueueSummaries();
    }

    private void updateQueueSummaries() {
        if (tvSendQueueSummary != null && fileManager != null) {
            long total = 0;
            for (FileItem f : sendQueue) total += f.getSizeBytes();
            tvSendQueueSummary.setText(sendQueue.size() + " file(s) queued (" + fileManager.formatSize(total) + ")");
        }
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !permissionManager.hasNotificationPermission()) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
        }
    }

    private void showSendTab() {
        if (cardSend != null) cardSend.setVisibility(View.VISIBLE);
        if (cardReceive != null) cardReceive.setVisibility(View.GONE);
        if (radarPulseView != null) radarPulseView.setScanningActive(false);
        if (cardTabSend != null && cardTabReceive != null && isAdded()) {
            int mint = androidx.core.content.ContextCompat.getColor(requireContext(), R.color.vxx_primary);
            int outline = androidx.core.content.ContextCompat.getColor(requireContext(), R.color.vxx_outline);
            cardTabSend.setStrokeColor(mint);
            cardTabSend.setStrokeWidth(dp(2));
            cardTabReceive.setStrokeColor(outline);
            cardTabReceive.setStrokeWidth(dp(1));
        }
    }

    private void showReceiveTab() {
        if (cardSend != null) cardSend.setVisibility(View.GONE);
        if (cardReceive != null) cardReceive.setVisibility(View.VISIBLE);
        if (cardTabSend != null && cardTabReceive != null && isAdded()) {
            int mint = androidx.core.content.ContextCompat.getColor(requireContext(), R.color.vxx_primary);
            int outline = androidx.core.content.ContextCompat.getColor(requireContext(), R.color.vxx_outline);
            cardTabReceive.setStrokeColor(mint);
            cardTabReceive.setStrokeWidth(dp(2));
            cardTabSend.setStrokeColor(outline);
            cardTabSend.setStrokeWidth(dp(1));
        }
        startAutomaticNearbyDiscovery();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void startAutomaticNearbyDiscovery() {
        updatePeerEmptyState();
        boolean startedAny = false;
        if (permissionManager.hasNearbyWifiPermissions()) {
            startWifiDiscovery();
            startedAny = true;
        } else {
            if (radarPulseView != null) radarPulseView.setScanningActive(true);
            offlineManager.discoverLocalWifiPeers();
            startedAny = true;
        }
        if (permissionManager.hasBluetoothPermissions() && bluetoothManager.isEnabled()) {
            bluetoothManager.discoverDevices();
            startedAny = true;
        }
        if (tvDiscoveryStatus != null && startedAny) {
            tvDiscoveryStatus.setText("Searching for nearby Vxx Share devices…");
        }
    }

    private void startWifiDiscovery() {
        if (radarPulseView != null) radarPulseView.setScanningActive(true);
        combinedPeers.clear();
        peerAdapter.setPeers(combinedPeers);
        updatePeerEmptyState();
        wifiDirectManager.discoverPeers();
        offlineManager.discoverLocalWifiPeers();
    }

    private void handlePeerConnectClick(PeerDevice peer) {
        if (peer.getTransport() == PeerDevice.Transport.WIFI_DIRECT) {
            wifiDirectManager.connect(peer.getAddress());
        } else if (peer.getTransport() == PeerDevice.Transport.LOCAL_WIFI) {
            showPeerVerificationDialog(peer);
        } else if (peer.getTransport() == PeerDevice.Transport.BLUETOOTH) {
            showBluetoothConnectDialog(peer);
        }
    }

    private void showPeerVerificationDialog(@NonNull PeerDevice peer) {
        LinearLayout layout = new LinearLayout(requireContext());
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(48, 24, 48, 8);

        EditText etCode = new EditText(requireContext());
        etCode.setHint("Session Code (e.g., VXX-7K9P2M)");
        layout.addView(etCode);

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle("Connect to " + peer.getName())
                .setMessage("Enter the verification code shown on the sender device to start an encrypted session.")
                .setView(layout)
                .setPositiveButton("Connect", (d, w) -> {
                    String code = etCode.getText().toString().trim().toUpperCase();
                    if (code.isEmpty()) {
                        Toast.makeText(requireContext(), "Enter the sender's verification code.", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    int port = peer.getPort() > 0 ? peer.getPort() : OfflineTransferManager.DEFAULT_TRANSFER_PORT;
                    TransferSessionInfo info = new TransferSessionInfo(
                            peer.getName(), peer.getAddress(), port, code, "ECDH_P256", "");
                    offlineManager.connectAndReceiveTcp(info);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showBluetoothConnectDialog(PeerDevice peer) {
        LinearLayout layout = new LinearLayout(requireContext());
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(48, 24, 48, 8);

        EditText etCode = new EditText(requireContext());
        etCode.setHint("Session Code (e.g., VXX-7K9P2M)");
        layout.addView(etCode);

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle("Bluetooth Transfer: " + peer.getName())
                .setView(layout)
                .setPositiveButton("Connect", (d, w) -> {
                    activeBtCode = etCode.getText().toString().trim().toUpperCase();
                    bluetoothManager.connectToDevice(peer.getAddress());
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    @Override
    public void onSessionStarted(TransferSessionInfo info, Bitmap qrBitmap) {
        isSessionActive = true;
        if (!isAdded() || getView() == null) return;
        btnCreateSession.setText(R.string.btn_stop_session);
        layoutSenderSession.setVisibility(View.VISIBLE);
        ivSessionQr.setImageBitmap(qrBitmap);
        tvConnectionCode.setText("CODE: " + info.code);
        tvSessionEndpoint.setText("Nearby Wi-Fi Direct / LAN & Bluetooth Ready\nSecurity: ECDH P-256 + AES-256-GCM");
        tvConnectedPeerInfo.setText("Waiting for receiver to scan QR or select this device…");
    }

    @Override
    public void onSessionStopped() {
        isSessionActive = false;
        if (btnCreateSession != null) btnCreateSession.setText(R.string.btn_start_session);
        if (layoutSenderSession != null) layoutSenderSession.setVisibility(View.GONE);
    }

    @Override
    public void onPeerConnected(String peerName, String transportLabel) {
        if (!isAdded()) return;
        tvConnectedPeerInfo.setText("Connected: " + peerName + " via " + transportLabel + " (Encrypted)");
    }

    @Override
    public void onIncomingConsentRequested(String senderName, String transportLabel, List<OfflineTransferManager.IncomingFileOffer> files, OfflineTransferManager.ConsentCallback callback) {
        if (!isAdded()) {
            callback.onRejectAll();
            return;
        }
        String[] labels = new String[files.size()];
        boolean[] checked = new boolean[files.size()];
        for (int i = 0; i < files.size(); i++) {
            OfflineTransferManager.IncomingFileOffer f = files.get(i);
            labels[i] = f.name + " (" + fileManager.formatSize(f.size) + ")";
            checked[i] = true;
            f.accepted = true;
        }
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle("Incoming Files from " + senderName)
                .setCancelable(false)
                .setMultiChoiceItems(labels, checked, (dialog, which, isChecked) -> files.get(which).accepted = isChecked)
                .setPositiveButton("Accept Selected", (d, w) -> callback.onAcceptSelected(files))
                .setNegativeButton("Reject All", (d, w) -> callback.onRejectAll())
                .show();
    }

    @Override
    public void onProgress(String fileName, long transferredBytes, long totalBytes, double speedMBps, boolean paused) {
        if (!isAdded()) return;
        cardActiveTransfer.setVisibility(View.VISIBLE);
        tvActiveFileName.setText(fileName + (paused ? " (PAUSED)" : ""));
        long remaining = Math.max(0L, totalBytes - transferredBytes);
        tvActiveStats.setText(fileManager.formatSize(transferredBytes) + " / " + fileManager.formatSize(totalBytes)
                + " • " + String.format(java.util.Locale.US, "%.2f MB/s", speedMBps)
                + " • Left: " + fileManager.formatSize(remaining));
        int pct = totalBytes > 0 ? (int) ((transferredBytes * 100L) / totalBytes) : 100;
        progressActive.setProgress(pct);
    }

    @Override
    public void onFileIntegrityVerified(String fileName, boolean valid) {
        if (!isAdded()) return;
        Toast.makeText(requireContext(),
                valid ? fileName + " verified (SHA-256 OK)" : fileName + " checksum mismatch!",
                Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onTransferCompleted(String summary) {
        if (!isAdded()) return;
        cardActiveTransfer.setVisibility(View.GONE);
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle("Transfer Complete")
                .setMessage(summary)
                .setPositiveButton("OK", null)
                .show();
    }

    @Override
    public void onTransferError(String message) {
        if (!isAdded()) return;
        cardActiveTransfer.setVisibility(View.GONE);
        Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show();
    }

    @Override
    public void onLocalPeersDiscovered(List<PeerDevice> peers) {
        mergePeers(peers);
    }

    @Override
    public void onPeersUpdated(List<PeerDevice> peers) {
        mergePeers(peers);
    }

    @Override
    public void onGroupConnected(WifiP2pInfo info) {
        if (!isAdded()) return;
        if (info.groupFormed && !info.isGroupOwner && info.groupOwnerAddress != null) {
            String ownerIp = info.groupOwnerAddress.getHostAddress();
            int resolvedPort = OfflineTransferManager.DEFAULT_TRANSFER_PORT;
            for (PeerDevice peer : combinedPeers) {
                if (peer.getTransport() == PeerDevice.Transport.LOCAL_WIFI
                        && ownerIp != null && ownerIp.equals(peer.getAddress()) && peer.getPort() > 0) {
                    resolvedPort = peer.getPort();
                    break;
                }
            }
            tvDiscoveryStatus.setText("Wi-Fi Direct connected to sender.");
            offlineManager.discoverLocalWifiPeers();
            showPeerVerificationDialog(new PeerDevice("p2p-owner", "Wi-Fi Direct Sender",
                    ownerIp, resolvedPort,
                    PeerDevice.Transport.WIFI_DIRECT, "Connected"));
        } else if (info.groupFormed && info.isGroupOwner) {
            String ownerIp = info.groupOwnerAddress != null ? info.groupOwnerAddress.getHostAddress() : "192.168.49.1";
            offlineManager.refreshGroupOwnerIp(ownerIp);
            tvDiscoveryStatus.setText("Wi-Fi Direct Group active — ready for receiver.");
        }
    }

    @Override
    public void onStatusChanged(String status) {
        if (isAdded() && tvDiscoveryStatus != null) {
            tvDiscoveryStatus.setText(status);
        }
    }

    @Override
    public void onBluetoothPeersUpdated(List<PeerDevice> devices) {
        mergePeers(devices);
    }

    @Override
    public void onBluetoothStatus(String status) {
        Activity activity = getActivity();
        if (isAdded() && activity != null && tvDiscoveryStatus != null) {
            activity.runOnUiThread(() -> {
                if (isAdded() && tvDiscoveryStatus != null) {
                    tvDiscoveryStatus.setText(status);
                }
            });
        }
    }

    @Override
    public void onBluetoothSocketConnected(BluetoothSocket socket, boolean isServer) {
        if (isServer) {
            offlineManager.handleBluetoothSenderSocket(socket);
        } else {
            offlineManager.connectAndReceiveBluetooth(socket, activeBtCode);
        }
    }

    private void updatePeerEmptyState() {
        if (tvPeersEmpty != null) {
            tvPeersEmpty.setVisibility(combinedPeers.isEmpty() ? View.VISIBLE : View.GONE);
        }
    }

    private void mergePeers(List<PeerDevice> incoming) {
        if (!isAdded()) return;
        for (PeerDevice p : incoming) {
            boolean replaced = false;
            for (int i = 0; i < combinedPeers.size(); i++) {
                if (combinedPeers.get(i).getAddress().equals(p.getAddress())
                        && combinedPeers.get(i).getTransport() == p.getTransport()) {
                    combinedPeers.set(i, p);
                    replaced = true;
                    break;
                }
            }
            if (!replaced) combinedPeers.add(p);
        }
        Activity activity = getActivity();
        if (activity != null) {
            activity.runOnUiThread(() -> {
                if (!isAdded() || getView() == null) return;
                if (peerAdapter != null) peerAdapter.setPeers(combinedPeers);
                updatePeerEmptyState();
                if (tvDiscoveryStatus != null) {
                    tvDiscoveryStatus.setText(combinedPeers.isEmpty()
                            ? "No nearby devices found yet"
                            : "Found " + combinedPeers.size() + " nearby device(s)");
                }
            });
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        offlineManager.stopSession();
        offlineManager.stopNsdDiscovery();
        wifiDirectManager.unregister();
        bluetoothManager.stop();
    }
}
