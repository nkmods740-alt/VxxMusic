package com.example.ui;

import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;

import com.example.MainActivity;
import com.example.R;
import com.example.manager.FileManager;
import com.example.manager.PermissionManager;
import com.example.manager.ThemeManager;

public class SplashActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeManager themeManager = new ThemeManager(this);
        themeManager.applySavedTheme(this);
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_splash);

        // Initialize app scoped storage directories in background
        new Thread(() -> new FileManager(this).ensureDefaultAppDirectories()).start();

        View glow = findViewById(R.id.splash_glow);
        View logoCard = findViewById(R.id.card_splash_logo);
        View title = findViewById(R.id.tv_splash_title);
        View tagline = findViewById(R.id.tv_splash_tagline);
        View progress = findViewById(R.id.splash_progress);
        View credit = findViewById(R.id.tv_developer_credit);

        AnimatorSet set = new AnimatorSet();
        ObjectAnimator logoScaleX = ObjectAnimator.ofFloat(logoCard, View.SCALE_X, 0.7f, 1.0f);
        ObjectAnimator logoScaleY = ObjectAnimator.ofFloat(logoCard, View.SCALE_Y, 0.7f, 1.0f);
        ObjectAnimator logoAlpha = ObjectAnimator.ofFloat(logoCard, View.ALPHA, 0f, 1f);
        ObjectAnimator glowAlpha = ObjectAnimator.ofFloat(glow, View.ALPHA, 0f, 1f);
        ObjectAnimator titleAlpha = ObjectAnimator.ofFloat(title, View.ALPHA, 0f, 1f);
        ObjectAnimator titleMove = ObjectAnimator.ofFloat(title, View.TRANSLATION_Y, 24f, 0f);
        ObjectAnimator tagAlpha = ObjectAnimator.ofFloat(tagline, View.ALPHA, 0f, 1f);
        ObjectAnimator progAlpha = ObjectAnimator.ofFloat(progress, View.ALPHA, 0f, 1f);
        ObjectAnimator credAlpha = ObjectAnimator.ofFloat(credit, View.ALPHA, 0f, 1f);

        logoScaleX.setInterpolator(new OvershootInterpolator(1.4f));
        logoScaleY.setInterpolator(new OvershootInterpolator(1.4f));
        set.setDuration(650);
        set.setInterpolator(new DecelerateInterpolator());
        set.playTogether(logoScaleX, logoScaleY, logoAlpha, glowAlpha, titleAlpha, titleMove, tagAlpha, progAlpha, credAlpha);
        set.start();

        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (!isFinishing()) {
                PermissionManager pm = new PermissionManager(SplashActivity.this);
                Class<?> destination = (pm.isOnboardingCompleted() && pm.areAllMandatoryPermissionsGranted())
                        ? MainActivity.class
                        : WelcomeSetupActivity.class;
                startActivity(new Intent(SplashActivity.this, destination));
                finish();
                overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
            }
        }, 1450);
    }
}
