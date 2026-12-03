package com.example.ui;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.example.MainActivity;
import com.example.R;
import com.example.manager.FileManager;
import com.example.manager.PermissionManager;
import com.example.manager.ThemeManager;
import com.example.service.TelegramSyncWorker;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.progressindicator.LinearProgressIndicator;

public class WelcomeSetupActivity extends AppCompatActivity {

    public static final String EXTRA_FORCE_REVIEW = "vxx_force_permission_review";

    private static final String STATE_STEP = "welcome_current_step";
    private static final String STATE_DENIED = "welcome_denied_flags";

    private PermissionManager permissionManager;
    private FileManager fileManager;
    private boolean forceReviewMode = false;
    private boolean awaitingAllFilesReturn = false;

    private int currentStep = PermissionManager.STEP_ALL_FILES;
    private boolean[] stepDenied = new boolean[PermissionManager.TOTAL_STEPS];

    private TextView tvProgressLabel, tvProgressPercent;
    private LinearProgressIndicator progressOnboarding;
    private ImageView ivStepIcon;
    private TextView tvStepCategory, tvStepTitle, tvStepStatusBadge, tvStepDescription, tvStepDetail;
    private View layoutDeniedBanner;
    private TextView tvDeniedHint;
    private MaterialButton btnAllow, btnSafFallback, btnPickMediaOptional, btnOpenSettings;
    private MaterialButton btnPrevStep, btnNextStep, btnContinueHome;

    private final ImageView[] checklistIcons = new ImageView[PermissionManager.TOTAL_STEPS];
    private final TextView[] checklistStatuses = new TextView[PermissionManager.TOTAL_STEPS];

    private ActivityResultLauncher<Uri> safFolderLauncher;
    private ActivityResultLauncher<String[]> legacyStoragePermLauncher;
    private ActivityResultLauncher<PickVisualMediaRequest> mediaPickerLauncher;
    private ActivityResultLauncher<String> cameraPermLauncher;
    private ActivityResultLauncher<String[]> bluetoothPermLauncher;
    private ActivityResultLauncher<String[]> nearbyWifiPermLauncher;
    private ActivityResultLauncher<String> notificationPermLauncher;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        new ThemeManager(this).applySavedTheme(this);
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_welcome_setup);

        permissionManager = new PermissionManager(this);
        fileManager = new FileManager(this);
        forceReviewMode = getIntent().getBooleanExtra(EXTRA_FORCE_REVIEW, false);

        if (savedInstanceState != null) {
            currentStep = savedInstanceState.getInt(STATE_STEP, PermissionManager.STEP_ALL_FILES);
            boolean[] savedDenied = savedInstanceState.getBooleanArray(STATE_DENIED);
            if (savedDenied != null && savedDenied.length == PermissionManager.TOTAL_STEPS) {
                stepDenied = savedDenied;
            }
        } else {
            currentStep = findFirstUngrantedStep();
        }

        bindViews();
        applyInsets();
        registerLaunchers();
        setupListeners();
        refreshUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (awaitingAllFilesReturn) {
            awaitingAllFilesReturn = false;
            stepDenied[PermissionManager.STEP_ALL_FILES] = !permissionManager.hasAllFilesAccess();
        }
        refreshUi();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_STEP, currentStep);
        outState.putBooleanArray(STATE_DENIED, stepDenied);
    }

    private int findFirstUngrantedStep() {
        for (int i = 0; i < PermissionManager.TOTAL_STEPS; i++) {
            if (!permissionManager.isStepGranted(i)) {
                return i;
            }
        }
        return PermissionManager.STEP_NOTIFICATIONS;
    }

    private void bindViews() {
        tvProgressLabel = findViewById(R.id.tv_progress_label);
        tvProgressPercent = findViewById(R.id.tv_progress_percent);
        progressOnboarding = findViewById(R.id.progress_onboarding);
        ivStepIcon = findViewById(R.id.iv_step_icon);
        tvStepCategory = findViewById(R.id.tv_step_category);
        tvStepTitle = findViewById(R.id.tv_step_title);
        tvStepStatusBadge = findViewById(R.id.tv_step_status_badge);
        tvStepDescription = findViewById(R.id.tv_step_description);
        tvStepDetail = findViewById(R.id.tv_step_detail);
        layoutDeniedBanner = findViewById(R.id.layout_denied_banner);
        tvDeniedHint = findViewById(R.id.tv_denied_hint);
        btnAllow = findViewById(R.id.btn_allow_permission);
        btnSafFallback = findViewById(R.id.btn_saf_fallback);
        btnPickMediaOptional = findViewById(R.id.btn_pick_media_optional);
        btnOpenSettings = findViewById(R.id.btn_open_settings);
        btnPrevStep = findViewById(R.id.btn_prev_step);
        btnNextStep = findViewById(R.id.btn_next_step);
        btnContinueHome = findViewById(R.id.btn_continue_home);

        checklistIcons[0] = findViewById(R.id.iv_chk_all_files);
        checklistIcons[1] = findViewById(R.id.iv_chk_storage);
        checklistIcons[2] = findViewById(R.id.iv_chk_camera);
        checklistIcons[3] = findViewById(R.id.iv_chk_internet);
        checklistIcons[4] = findViewById(R.id.iv_chk_bluetooth);
        checklistIcons[5] = findViewById(R.id.iv_chk_nearby_wifi);
        checklistIcons[6] = findViewById(R.id.iv_chk_notifications);

        checklistStatuses[0] = findViewById(R.id.tv_chk_all_files);
        checklistStatuses[1] = findViewById(R.id.tv_chk_storage);
        checklistStatuses[2] = findViewById(R.id.tv_chk_camera);
        checklistStatuses[3] = findViewById(R.id.tv_chk_internet);
        checklistStatuses[4] = findViewById(R.id.tv_chk_bluetooth);
        checklistStatuses[5] = findViewById(R.id.tv_chk_nearby_wifi);
        checklistStatuses[6] = findViewById(R.id.tv_chk_notifications);
    }

    private void applyInsets() {
        View root = findViewById(R.id.welcome_root);
        View scroll = findViewById(R.id.welcome_scroll);
        View bottomBar = findViewById(R.id.layout_bottom_bar);

        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            scroll.setPadding(sysBars.left, sysBars.top, sysBars.right, 0);
            bottomBar.setPadding(
                    dp(18) + sysBars.left,
                    dp(12),
                    dp(18) + sysBars.right,
                    dp(12) + sysBars.bottom
            );
            return insets;
        });
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void registerLaunchers() {
        safFolderLauncher = registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(), uri -> {
            if (uri != null) {
                try {
                    int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
                    getContentResolver().takePersistableUriPermission(uri, flags);
                } catch (SecurityException e) {
                    try {
                        getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    } catch (Exception ignored) {}
                }
            }
            stepDenied[PermissionManager.STEP_ALL_FILES] = !permissionManager.hasAllFilesAccess();
            stepDenied[PermissionManager.STEP_STORAGE] = !permissionManager.hasStoragePermission();
            refreshUi();
        });

        legacyStoragePermLauncher = registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), res -> {
            stepDenied[PermissionManager.STEP_ALL_FILES] = !permissionManager.hasAllFilesAccess();
            stepDenied[PermissionManager.STEP_STORAGE] = !permissionManager.hasStoragePermission();
            refreshUi();
        });

        mediaPickerLauncher = registerForActivityResult(new ActivityResultContracts.PickMultipleVisualMedia(20), uris -> {
            if (uris != null && !uris.isEmpty()) {
                for (Uri uri : uris) {
                    fileManager.addImportedUri(uri);
                }
                Toast.makeText(this, "Added " + uris.size() + " media item(s) to File Manager.", Toast.LENGTH_SHORT).show();
            }
            refreshUi();
        });

        cameraPermLauncher = registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
            stepDenied[PermissionManager.STEP_CAMERA] = !permissionManager.hasCameraPermission();
            refreshUi();
        });

        bluetoothPermLauncher = registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), res -> {
            stepDenied[PermissionManager.STEP_BLUETOOTH] = !permissionManager.hasBluetoothPermissions();
            refreshUi();
        });

        nearbyWifiPermLauncher = registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), res -> {
            stepDenied[PermissionManager.STEP_NEARBY_WIFI] = !permissionManager.hasNearbyWifiPermissions();
            refreshUi();
        });

        notificationPermLauncher = registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
            stepDenied[PermissionManager.STEP_NOTIFICATIONS] = !permissionManager.isNotificationStepGranted();
            refreshUi();
        });
    }

    private void setupListeners() {
        btnAllow.setOnClickListener(v -> handleAllowForCurrentStep());

        btnSafFallback.setOnClickListener(v -> launchSafFallback());

        btnPickMediaOptional.setOnClickListener(v -> {
            try {
                mediaPickerLauncher.launch(new PickVisualMediaRequest.Builder()
                        .setMediaType(ActivityResultContracts.PickVisualMedia.ImageAndVideo.INSTANCE)
                        .build());
            } catch (Exception e) {
                Toast.makeText(this, "Photo Picker unavailable on this device.", Toast.LENGTH_SHORT).show();
            }
        });

        btnOpenSettings.setOnClickListener(v -> openRelevantSettings());

        btnPrevStep.setOnClickListener(v -> {
            if (currentStep > 0) {
                currentStep--;
                refreshUi();
            }
        });

        btnNextStep.setOnClickListener(v -> {
            if (!permissionManager.isStepGranted(currentStep)) {
                Toast.makeText(this, "Please allow this permission before continuing.", Toast.LENGTH_SHORT).show();
                return;
            }
            if (currentStep < PermissionManager.TOTAL_STEPS - 1) {
                currentStep++;
                refreshUi();
            }
        });

        btnContinueHome.setOnClickListener(v -> {
            if (!permissionManager.areAllMandatoryPermissionsGranted()) {
                Toast.makeText(this, "All required permissions must be granted first.", Toast.LENGTH_LONG).show();
                refreshUi();
                return;
            }
            permissionManager.setOnboardingCompleted(true);
            TelegramSyncWorker.schedule(this);
            if (!forceReviewMode) {
                startActivity(new Intent(this, MainActivity.class));
            }
            finish();
        });

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (currentStep > 0) {
                    currentStep--;
                    refreshUi();
                } else if (forceReviewMode && permissionManager.areAllMandatoryPermissionsGranted()) {
                    finish();
                } else {
                    finishAffinity();
                }
            }
        });
    }

    private void launchSafFallback() {
        try {
            safFolderLauncher.launch(null);
        } catch (ActivityNotFoundException e) {
            stepDenied[currentStep] = true;
            Toast.makeText(this, "System folder picker not available. Check Settings.", Toast.LENGTH_LONG).show();
            refreshUi();
        }
    }

    private void openAllFilesAccessOrFallback() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (permissionManager.isAllFilesManagerGranted()) {
                refreshUi();
                return;
            }
            if (PermissionManager.isAllFilesSettingsSupported(this)) {
                try {
                    awaitingAllFilesReturn = true;
                    startActivity(PermissionManager.createAllFilesAccessSettingsIntent(this));
                    return;
                } catch (Exception ignored) {
                    awaitingAllFilesReturn = false;
                }
            }
            Toast.makeText(this, "All Files Access settings unavailable; opening SAF folder fallback.", Toast.LENGTH_LONG).show();
            launchSafFallback();
        } else {
            String[] legacyPerms = permissionManager.getRequiredLegacyStoragePermissions();
            if (legacyPerms.length > 0) {
                legacyStoragePermLauncher.launch(legacyPerms);
            } else {
                launchSafFallback();
            }
        }
    }

    private void handleAllowForCurrentStep() {
        switch (currentStep) {
            case PermissionManager.STEP_ALL_FILES:
                openAllFilesAccessOrFallback();
                break;

            case PermissionManager.STEP_STORAGE:
                fileManager.ensureDefaultAppDirectories();
                if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2
                        && !permissionManager.hasLegacyExternalStoragePermissions()) {
                    String[] perms = permissionManager.getRequiredLegacyStoragePermissions();
                    if (perms.length > 0) {
                        legacyStoragePermLauncher.launch(perms);
                        return;
                    }
                }
                if (!permissionManager.hasStoragePermission()) {
                    openAllFilesAccessOrFallback();
                } else {
                    stepDenied[PermissionManager.STEP_STORAGE] = false;
                    refreshUi();
                }
                break;

            case PermissionManager.STEP_CAMERA:
                cameraPermLauncher.launch(Manifest.permission.CAMERA);
                break;

            case PermissionManager.STEP_INTERNET:
                stepDenied[PermissionManager.STEP_INTERNET] = !permissionManager.hasInternetManifestPermissions();
                refreshUi();
                break;

            case PermissionManager.STEP_BLUETOOTH:
                bluetoothPermLauncher.launch(permissionManager.getRequiredBluetoothPermissions());
                break;

            case PermissionManager.STEP_NEARBY_WIFI:
                nearbyWifiPermLauncher.launch(permissionManager.getRequiredNearbyWifiPermissions());
                break;

            case PermissionManager.STEP_NOTIFICATIONS:
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                        notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
                    } else if (!NotificationManagerCompat.from(this).areNotificationsEnabled()) {
                        stepDenied[PermissionManager.STEP_NOTIFICATIONS] = true;
                        openRelevantSettings();
                    } else {
                        stepDenied[PermissionManager.STEP_NOTIFICATIONS] = false;
                        refreshUi();
                    }
                } else {
                    if (NotificationManagerCompat.from(this).areNotificationsEnabled()) {
                        stepDenied[PermissionManager.STEP_NOTIFICATIONS] = false;
                    } else {
                        stepDenied[PermissionManager.STEP_NOTIFICATIONS] = true;
                        openRelevantSettings();
                    }
                    refreshUi();
                }
                break;
        }
    }

    private void openRelevantSettings() {
        try {
            if (currentStep == PermissionManager.STEP_NOTIFICATIONS) {
                startActivity(PermissionManager.createNotificationSettingsIntent(this));
            } else if (currentStep == PermissionManager.STEP_ALL_FILES && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                awaitingAllFilesReturn = true;
                startActivity(PermissionManager.createAllFilesAccessSettingsIntent(this));
            } else {
                startActivity(PermissionManager.createAppSettingsIntent(this));
            }
        } catch (Exception e) {
            startActivity(PermissionManager.createAppSettingsIntent(this));
        }
    }

    private boolean isPermanentlyDeniedOrSettingsNeeded(int step) {
        if (permissionManager.isStepGranted(step)) return false;
        if (step == PermissionManager.STEP_NOTIFICATIONS
                && !NotificationManagerCompat.from(this).areNotificationsEnabled()) {
            return true;
        }
        if (!stepDenied[step]) return false;

        switch (step) {
            case PermissionManager.STEP_CAMERA:
                return !ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.CAMERA);
            case PermissionManager.STEP_BLUETOOTH:
                for (String p : permissionManager.getRequiredBluetoothPermissions()) {
                    if (!ActivityCompat.shouldShowRequestPermissionRationale(this, p)) return true;
                }
                return false;
            case PermissionManager.STEP_NEARBY_WIFI:
                for (String p : permissionManager.getRequiredNearbyWifiPermissions()) {
                    if (!ActivityCompat.shouldShowRequestPermissionRationale(this, p)) return true;
                }
                return false;
            case PermissionManager.STEP_NOTIFICATIONS:
                return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                        && !ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.POST_NOTIFICATIONS);
            default:
                return true;
        }
    }

    private void refreshUi() {
        for (int i = 0; i < PermissionManager.TOTAL_STEPS; i++) {
            if (permissionManager.isStepGranted(i)) {
                stepDenied[i] = false;
            }
        }

        int grantedCount = permissionManager.getGrantedMandatoryCount();
        int percent = Math.round((grantedCount * 100f) / PermissionManager.TOTAL_STEPS);
        tvProgressLabel.setText(grantedCount + " / " + PermissionManager.TOTAL_STEPS + " Permissions Granted");
        tvProgressPercent.setText(percent + "%");
        progressOnboarding.setProgress(percent);

        boolean currentGranted = permissionManager.isStepGranted(currentStep);
        boolean denied = stepDenied[currentStep] && !currentGranted;

        bindStepContent(currentStep, currentGranted);

        if (currentGranted) {
            tvStepStatusBadge.setText(R.string.welcome_status_granted);
            tvStepStatusBadge.setBackgroundResource(R.drawable.bg_pill_mint);
            tvStepStatusBadge.setTextColor(ContextCompat.getColor(this, R.color.vxx_on_primary_container));
            layoutDeniedBanner.setVisibility(View.GONE);

            btnAllow.setText(R.string.welcome_btn_granted);
            btnAllow.setEnabled(false);
            btnAllow.setAlpha(0.6f);
            btnOpenSettings.setVisibility(View.GONE);
        } else if (denied) {
            tvStepStatusBadge.setText(R.string.welcome_status_denied);
            tvStepStatusBadge.setBackgroundResource(R.drawable.bg_pill_surface);
            tvStepStatusBadge.setTextColor(ContextCompat.getColor(this, R.color.vxx_error));
            layoutDeniedBanner.setVisibility(View.VISIBLE);
            tvDeniedHint.setText(R.string.welcome_denied_hint);

            btnAllow.setText(R.string.welcome_btn_retry);
            btnAllow.setEnabled(true);
            btnAllow.setAlpha(1.0f);
            btnOpenSettings.setVisibility(View.VISIBLE);
        } else {
            tvStepStatusBadge.setText(R.string.welcome_status_pending);
            tvStepStatusBadge.setBackgroundResource(R.drawable.bg_pill_surface);
            tvStepStatusBadge.setTextColor(ContextCompat.getColor(this, R.color.vxx_text_secondary));
            layoutDeniedBanner.setVisibility(View.GONE);

            btnAllow.setText(R.string.welcome_btn_allow);
            btnAllow.setEnabled(true);
            btnAllow.setAlpha(1.0f);
            btnOpenSettings.setVisibility(isPermanentlyDeniedOrSettingsNeeded(currentStep) ? View.VISIBLE : View.GONE);
        }

        boolean showSafFallback = (currentStep == PermissionManager.STEP_ALL_FILES || currentStep == PermissionManager.STEP_STORAGE)
                && !permissionManager.isAllFilesManagerGranted();
        btnSafFallback.setVisibility(showSafFallback ? View.VISIBLE : View.GONE);
        btnPickMediaOptional.setVisibility(currentStep == PermissionManager.STEP_STORAGE ? View.VISIBLE : View.GONE);

        for (int i = 0; i < PermissionManager.TOTAL_STEPS; i++) {
            boolean ok = permissionManager.isStepGranted(i);
            checklistIcons[i].setColorFilter(ContextCompat.getColor(this, ok ? R.color.vxx_success : R.color.vxx_text_secondary));
            if (ok) {
                checklistStatuses[i].setText(R.string.welcome_status_granted);
                checklistStatuses[i].setTextColor(ContextCompat.getColor(this, R.color.vxx_accent_text));
            } else if (stepDenied[i]) {
                checklistStatuses[i].setText(R.string.welcome_status_denied);
                checklistStatuses[i].setTextColor(ContextCompat.getColor(this, R.color.vxx_error));
            } else {
                checklistStatuses[i].setText(R.string.welcome_status_pending);
                checklistStatuses[i].setTextColor(ContextCompat.getColor(this, R.color.vxx_text_secondary));
            }
        }

        btnPrevStep.setVisibility(currentStep > 0 ? View.VISIBLE : View.GONE);

        boolean isLastStep = (currentStep == PermissionManager.TOTAL_STEPS - 1);
        if (isLastStep) {
            btnNextStep.setVisibility(View.GONE);
            btnContinueHome.setVisibility(View.VISIBLE);
            boolean allOk = permissionManager.areAllMandatoryPermissionsGranted();
            btnContinueHome.setEnabled(allOk);
            btnContinueHome.setAlpha(allOk ? 1.0f : 0.45f);
        } else {
            btnNextStep.setVisibility(View.VISIBLE);
            btnContinueHome.setVisibility(View.GONE);
            btnNextStep.setEnabled(currentGranted);
            btnNextStep.setAlpha(currentGranted ? 1.0f : 0.45f);
        }
    }

    private void bindStepContent(int step, boolean granted) {
        switch (step) {
            case PermissionManager.STEP_ALL_FILES:
                ivStepIcon.setImageResource(R.drawable.ic_folder);
                tvStepCategory.setText(R.string.perm_step_1_cat);
                tvStepTitle.setText(R.string.perm_step_1_title);
                tvStepDescription.setText(R.string.perm_step_1_desc);
                tvStepDetail.setText("All Files Status: " + permissionManager.getAllFilesStatusText());
                break;

            case PermissionManager.STEP_STORAGE:
                ivStepIcon.setImageResource(R.drawable.ic_storage);
                tvStepCategory.setText(R.string.perm_step_2_cat);
                tvStepTitle.setText(R.string.perm_step_2_title);
                tvStepDescription.setText(R.string.perm_step_2_desc);
                tvStepDetail.setText(permissionManager.getAndroidStorageVersionSummary()
                        + "\nStorage Status: " + permissionManager.getStorageStatusText());
                break;

            case PermissionManager.STEP_CAMERA:
                ivStepIcon.setImageResource(R.drawable.ic_camera);
                tvStepCategory.setText(R.string.perm_step_3_cat);
                tvStepTitle.setText(R.string.perm_step_3_title);
                tvStepDescription.setText(R.string.perm_step_3_desc);
                tvStepDetail.setText("Camera Permission: " + (granted ? "Granted for QR scanner" : "Required for scanning transfer QR codes"));
                break;

            case PermissionManager.STEP_INTERNET:
                ivStepIcon.setImageResource(R.drawable.ic_internet);
                tvStepCategory.setText(R.string.perm_step_4_cat);
                tvStepTitle.setText(R.string.perm_step_4_title);
                tvStepDescription.setText(R.string.perm_step_4_desc);
                String netState = permissionManager.isNetworkCurrentlyAvailable() ? "Online" : "Offline (ready when connected)";
                tvStepDetail.setText("Manifest Internet Access: " + (granted ? "Granted" : "Missing") + " • Network: " + netState);
                break;

            case PermissionManager.STEP_BLUETOOTH:
                ivStepIcon.setImageResource(R.drawable.ic_bluetooth);
                tvStepCategory.setText(R.string.perm_step_5_cat);
                tvStepTitle.setText(R.string.perm_step_5_title);
                tvStepDescription.setText(R.string.perm_step_5_desc);
                tvStepDetail.setText(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                        ? "Android 12+ Nearby Bluetooth (Scan, Connect, Advertise)"
                        : "Bluetooth & Fine Location discovery (Android 7–11)");
                break;

            case PermissionManager.STEP_NEARBY_WIFI:
                ivStepIcon.setImageResource(R.drawable.ic_wifi_direct);
                tvStepCategory.setText(R.string.perm_step_6_cat);
                tvStepTitle.setText(R.string.perm_step_6_title);
                tvStepDescription.setText(R.string.perm_step_6_desc);
                tvStepDetail.setText(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                        ? "Android 13+ Nearby Wi-Fi Devices (no location tracking)"
                        : "Wi-Fi Direct peer discovery (Android 7–12)");
                break;

            case PermissionManager.STEP_NOTIFICATIONS:
                ivStepIcon.setImageResource(R.drawable.ic_notifications);
                tvStepCategory.setText(R.string.perm_step_7_cat);
                tvStepTitle.setText(R.string.perm_step_7_title);
                tvStepDescription.setText(R.string.perm_step_7_desc);
                boolean sysNotif = NotificationManagerCompat.from(this).areNotificationsEnabled();
                tvStepDetail.setText("Transfer Notifications: " + (granted ? "Enabled" : (sysNotif ? "Permission Required" : "Blocked in System Settings")));
                break;
        }
    }
}
