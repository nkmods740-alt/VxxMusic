package com.example.ui;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import com.example.R;
import com.example.manager.FileManager;
import com.example.manager.PermissionManager;
import com.example.manager.ThemeManager;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

public class SettingsFragment extends Fragment {

    private ThemeManager themeManager;
    private FileManager fileManager;
    private PermissionManager permissionManager;

    private TextView tvNotificationsStatus;
    private TextView tvStorageAccessStatus;
    private TextView tvDownloadLocation;

    private ActivityResultLauncher<Uri> grantFolderLauncher;
    private ActivityResultLauncher<Uri> downloadDirLauncher;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        themeManager = new ThemeManager(requireContext());
        fileManager = new FileManager(requireContext());
        permissionManager = new PermissionManager(requireContext());

        grantFolderLauncher = registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(), uri -> {
            if (uri != null) {
                try {
                    requireContext().getContentResolver().takePersistableUriPermission(
                            uri, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                } catch (SecurityException e) {
                    try {
                        requireContext().getContentResolver().takePersistableUriPermission(
                                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    } catch (Exception ignored) {}
                }
                refreshAllStatus();
                Toast.makeText(requireContext(), "Folder access granted.", Toast.LENGTH_SHORT).show();
            }
        });

        downloadDirLauncher = registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(), uri -> {
            if (uri != null) {
                try {
                    requireContext().getContentResolver().takePersistableUriPermission(
                            uri, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                } catch (Exception ignored) {}
                fileManager.setDownloadTreeUri(uri);
                refreshAllStatus();
                Toast.makeText(requireContext(), "Download location updated.", Toast.LENGTH_SHORT).show();
            }
        });
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_settings, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        tvNotificationsStatus = view.findViewById(R.id.tv_notifications_status);
        tvStorageAccessStatus = view.findViewById(R.id.tv_storage_access_status);
        tvDownloadLocation = view.findViewById(R.id.tv_download_location);

        // Theme Selection (Light, Dark, System)
        MaterialButtonToggleGroup toggleTheme = view.findViewById(R.id.toggle_theme);
        int currentMode = themeManager.getThemeMode();
        if (currentMode == ThemeManager.MODE_LIGHT) toggleTheme.check(R.id.btn_theme_light);
        else if (currentMode == ThemeManager.MODE_DARK) toggleTheme.check(R.id.btn_theme_dark);
        else toggleTheme.check(R.id.btn_theme_system);

        toggleTheme.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) return;
            int selectedMode = ThemeManager.MODE_SYSTEM;
            if (checkedId == R.id.btn_theme_light) selectedMode = ThemeManager.MODE_LIGHT;
            else if (checkedId == R.id.btn_theme_dark) selectedMode = ThemeManager.MODE_DARK;

            if (selectedMode != themeManager.getThemeMode()) {
                themeManager.setThemeMode(selectedMode);
                requireActivity().recreate();
            }
        });

        view.findViewById(R.id.btn_manage_notifications).setOnClickListener(v -> {
            try {
                startActivity(PermissionManager.createNotificationSettingsIntent(requireContext()));
            } catch (Exception e) {
                startActivity(PermissionManager.createAppSettingsIntent(requireContext()));
            }
        });

        view.findViewById(R.id.btn_grant_storage_folder).setOnClickListener(v -> {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R
                    && !permissionManager.isAllFilesManagerGranted()
                    && PermissionManager.isAllFilesSettingsSupported(requireContext())) {
                new MaterialAlertDialogBuilder(requireContext())
                        .setTitle("Shared Storage Access")
                        .setMessage("Grant All Files Access in Android Settings to browse shared storage (/storage/emulated/0/), or select a specific folder using SAF fallback.")
                        .setPositiveButton("Open All Files Settings", (d, w) ->
                                startActivity(PermissionManager.createAllFilesAccessSettingsIntent(requireContext())))
                        .setNeutralButton("Use SAF Folder", (d, w) -> grantFolderLauncher.launch(null))
                        .setNegativeButton("Cancel", null)
                        .show();
            } else {
                grantFolderLauncher.launch(null);
            }
        });
        view.findViewById(R.id.btn_change_download_location).setOnClickListener(v -> downloadDirLauncher.launch(null));

        view.findViewById(R.id.btn_privacy_policy).setOnClickListener(v ->
                new MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.privacy_policy)
                        .setMessage(R.string.privacy_policy_body)
                        .setPositiveButton("Close", null)
                        .show());

        refreshAllStatus();
    }

    @Override
    public void onResume() {
        super.onResume();
        refreshAllStatus();
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (!hidden && isAdded()) {
            refreshAllStatus();
        }
    }

    public void refreshAllStatus() {
        if (!isAdded() || tvDownloadLocation == null) return;

        boolean notifOk = permissionManager.hasNotificationPermission();
        tvNotificationsStatus.setText(notifOk
                ? "Enabled • Real-time transfer alerts active"
                : "Disabled • Tap Manage Notifications to enable");
        tvNotificationsStatus.setTextColor(ContextCompat.getColor(
                requireContext(), notifOk ? R.color.vxx_accent_text : R.color.vxx_warning));

        tvStorageAccessStatus.setText("All Files Access: " + permissionManager.getAllFilesStatusText()
                + "\nStorage: " + permissionManager.getStorageStatusText());
        tvStorageAccessStatus.setTextColor(ContextCompat.getColor(
                requireContext(), permissionManager.hasAllFilesAccess() ? R.color.vxx_text_secondary : R.color.vxx_warning));
        tvDownloadLocation.setText(fileManager.getDownloadLocationDisplay());
    }
}
