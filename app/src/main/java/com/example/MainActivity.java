package com.example;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentTransaction;

import com.example.manager.PermissionManager;
import com.example.manager.ThemeManager;
import com.example.model.FileItem;
import com.example.ui.DashboardFragment;
import com.example.ui.HistoryFragment;
import com.example.ui.HomeFragment;
import com.example.ui.SettingsFragment;
import com.example.ui.TransferFragment;
import com.example.ui.WelcomeSetupActivity;
import com.google.android.material.bottomnavigation.BottomNavigationView;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends AppCompatActivity {

    private BottomNavigationView bottomNavigationView;
    private DashboardFragment dashboardFragment;
    private TransferFragment transferFragment;
    private HomeFragment filesFragment;
    private HistoryFragment historyFragment;
    private SettingsFragment settingsFragment;
    private Fragment activeFragment;

    private final List<FileItem> pendingTransferQueue = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        new ThemeManager(this).applySavedTheme(this);
        super.onCreate(savedInstanceState);

        PermissionManager pm = new PermissionManager(this);
        if (!pm.isOnboardingCompleted() || !pm.areAllMandatoryPermissionsGranted()) {
            startActivity(new Intent(this, WelcomeSetupActivity.class));
            finish();
            return;
        }

        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_main);

        View root = findViewById(R.id.main_root);
        View container = findViewById(R.id.fragment_container);
        bottomNavigationView = findViewById(R.id.bottom_navigation);

        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            container.setPadding(sysBars.left, sysBars.top, sysBars.right, 0);
            bottomNavigationView.setPadding(0, 0, 0, sysBars.bottom);
            return insets;
        });

        if (savedInstanceState == null) {
            dashboardFragment = new DashboardFragment();
            transferFragment = new TransferFragment();
            filesFragment = new HomeFragment();
            historyFragment = new HistoryFragment();
            settingsFragment = new SettingsFragment();
            getSupportFragmentManager().beginTransaction()
                    .add(R.id.fragment_container, settingsFragment, "settings").hide(settingsFragment)
                    .add(R.id.fragment_container, historyFragment, "history").hide(historyFragment)
                    .add(R.id.fragment_container, filesFragment, "files").hide(filesFragment)
                    .add(R.id.fragment_container, transferFragment, "transfer").hide(transferFragment)
                    .add(R.id.fragment_container, dashboardFragment, "home")
                    .commit();
            activeFragment = dashboardFragment;
        } else {
            Fragment d = getSupportFragmentManager().findFragmentByTag("home");
            Fragment t = getSupportFragmentManager().findFragmentByTag("transfer");
            Fragment f = getSupportFragmentManager().findFragmentByTag("files");
            Fragment h = getSupportFragmentManager().findFragmentByTag("history");
            Fragment s = getSupportFragmentManager().findFragmentByTag("settings");
            dashboardFragment = (d instanceof DashboardFragment) ? (DashboardFragment) d : new DashboardFragment();
            transferFragment = (t instanceof TransferFragment) ? (TransferFragment) t : new TransferFragment();
            filesFragment = (f instanceof HomeFragment) ? (HomeFragment) f : new HomeFragment();
            historyFragment = (h instanceof HistoryFragment) ? (HistoryFragment) h : new HistoryFragment();
            settingsFragment = (s instanceof SettingsFragment) ? (SettingsFragment) s : new SettingsFragment();

            if (settingsFragment.isAdded() && !settingsFragment.isHidden()) {
                activeFragment = settingsFragment;
            } else if (historyFragment.isAdded() && !historyFragment.isHidden()) {
                activeFragment = historyFragment;
            } else if (filesFragment.isAdded() && !filesFragment.isHidden()) {
                activeFragment = filesFragment;
            } else if (transferFragment.isAdded() && !transferFragment.isHidden()) {
                activeFragment = transferFragment;
            } else {
                activeFragment = dashboardFragment;
            }
        }

        bottomNavigationView.setOnItemSelectedListener(item -> {
            int id = item.getItemId();
            if (id == R.id.nav_home) {
                switchFragment(dashboardFragment, "home");
                dashboardFragment.refreshSummary();
                return true;
            } else if (id == R.id.nav_transfer) {
                switchFragment(transferFragment, "transfer");
                return true;
            } else if (id == R.id.nav_files) {
                switchFragment(filesFragment, "files");
                return true;
            } else if (id == R.id.nav_history) {
                switchFragment(historyFragment, "history");
                historyFragment.refreshHistory();
                return true;
            } else if (id == R.id.nav_settings) {
                switchFragment(settingsFragment, "settings");
                settingsFragment.refreshAllStatus();
                return true;
            }
            return false;
        });

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (activeFragment != dashboardFragment) {
                    bottomNavigationView.setSelectedItemId(R.id.nav_home);
                } else {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                }
            }
        });
    }

    private void switchFragment(Fragment target, String tag) {
        if (target == null || target == activeFragment) return;
        FragmentTransaction tx = getSupportFragmentManager().beginTransaction()
                .setCustomAnimations(android.R.anim.fade_in, android.R.anim.fade_out);
        if (activeFragment != null && activeFragment.isAdded()) {
            tx.hide(activeFragment);
        }
        if (!target.isAdded()) {
            tx.add(R.id.fragment_container, target, tag);
        } else {
            tx.show(target);
        }
        tx.commit();
        activeFragment = target;
    }

    public void openOfflineShare() {
        bottomNavigationView.setSelectedItemId(R.id.nav_transfer);
    }

    public void openFileManager() {
        bottomNavigationView.setSelectedItemId(R.id.nav_files);
    }

    public void openTransferHistory() {
        bottomNavigationView.setSelectedItemId(R.id.nav_history);
    }

    public void openSettings() {
        bottomNavigationView.setSelectedItemId(R.id.nav_settings);
    }

    public void openTransferWithFiles(List<FileItem> files) {
        pendingTransferQueue.clear();
        if (files != null) {
            for (FileItem item : files) {
                if (!item.isDirectory()) {
                    pendingTransferQueue.add(item);
                }
            }
        }
        bottomNavigationView.setSelectedItemId(R.id.nav_transfer);
        transferFragment.enqueueFilesFromHome(new ArrayList<>(pendingTransferQueue));
    }
}
