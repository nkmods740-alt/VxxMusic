package com.example.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.example.MainActivity;
import com.example.R;
import com.example.manager.FileManager;
import com.example.manager.PermissionManager;
import com.example.manager.TransferHistoryManager;
import com.google.android.material.progressindicator.LinearProgressIndicator;

public class DashboardFragment extends Fragment {

    private FileManager fileManager;
    private PermissionManager permissionManager;
    private TransferHistoryManager historyManager;

    private TextView tvDashStatusLine, tvDashStoragePill, tvDashPermissionsPill, tvDashHistoryCount;
    private LinearProgressIndicator progressDashStorage;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        fileManager = new FileManager(requireContext());
        permissionManager = new PermissionManager(requireContext());
        historyManager = new TransferHistoryManager(requireContext());
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_dashboard, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        tvDashStatusLine = view.findViewById(R.id.tv_dash_status_line);
        tvDashStoragePill = view.findViewById(R.id.tv_dash_storage_pill);
        tvDashPermissionsPill = view.findViewById(R.id.tv_dash_permissions_pill);
        tvDashHistoryCount = view.findViewById(R.id.tv_dash_history_count);
        progressDashStorage = view.findViewById(R.id.progress_dash_storage);

        view.findViewById(R.id.card_dash_offline_share).setOnClickListener(v -> {
            if (getActivity() instanceof MainActivity) {
                ((MainActivity) getActivity()).openOfflineShare();
            }
        });
        view.findViewById(R.id.card_dash_file_manager).setOnClickListener(v -> {
            if (getActivity() instanceof MainActivity) {
                ((MainActivity) getActivity()).openFileManager();
            }
        });
        view.findViewById(R.id.card_dash_history).setOnClickListener(v -> {
            if (getActivity() instanceof MainActivity) {
                ((MainActivity) getActivity()).openTransferHistory();
            }
        });
        view.findViewById(R.id.card_dash_settings).setOnClickListener(v -> {
            if (getActivity() instanceof MainActivity) {
                ((MainActivity) getActivity()).openSettings();
            }
        });

        refreshSummary();
    }

    @Override
    public void onResume() {
        super.onResume();
        refreshSummary();
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (!hidden && isAdded()) {
            refreshSummary();
        }
    }

    public void refreshSummary() {
        if (!isAdded() || tvDashStatusLine == null) return;
        FileManager.StorageStats stats = fileManager.getStorageStats();
        tvDashStoragePill.setText(fileManager.formatSize(stats.availableBytes) + " free");
        progressDashStorage.setProgress(stats.getUsedPercent());

        int safCount = permissionManager.getPersistedSafFolderCount();
        String storageSummary = permissionManager.isAllFilesManagerGranted()
                ? "All Files Granted"
                : (safCount > 0 ? "SAF (" + safCount + ")" : "Permission Needed");
        tvDashPermissionsPill.setText("Storage Access: " + storageSummary);

        tvDashStatusLine.setText("Wi-Fi Direct • QR • Bluetooth • E2EE Ready");

        int count = historyManager.getHistory().size();
        tvDashHistoryCount.setText(count + " recorded transfer" + (count == 1 ? "" : "s"));
    }
}
