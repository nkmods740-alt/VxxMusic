package com.example.ui.widget;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.LinearInterpolator;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.example.R;

/**
 * Zapya-inspired pulsing concentric radar wave view for offline device discovery.
 */
public class RadarPulseView extends View {

    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint orbitPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sweepPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private ValueAnimator animator;
    private float phase = 0f;
    private boolean scanningActive = false;

    public RadarPulseView(Context context) {
        super(context);
        init(context);
    }

    public RadarPulseView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public RadarPulseView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        int mint = ContextCompat.getColor(context, R.color.vxx_primary);
        int accent = ContextCompat.getColor(context, R.color.vxx_accent_text);

        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(dp(2f));
        ringPaint.setColor(mint);

        orbitPaint.setStyle(Paint.Style.STROKE);
        orbitPaint.setStrokeWidth(dp(1.2f));
        orbitPaint.setColor(accent);
        orbitPaint.setAlpha(75);
        orbitPaint.setPathEffect(new DashPathEffect(new float[]{dp(6f), dp(6f)}, 0f));

        sweepPaint.setStyle(Paint.Style.FILL);
        sweepPaint.setColor(mint);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    public void setScanningActive(boolean active) {
        if (this.scanningActive == active) return;
        this.scanningActive = active;
        restartAnimator();
    }

    private void restartAnimator() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(scanningActive ? 1600L : 2800L);
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(a -> {
            phase = (float) a.getAnimatedValue();
            invalidate();
        });
        animator.start();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        restartAnimator();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float maxRadius = Math.min(cx, cy) - dp(6f);
        if (maxRadius <= 0f) return;

        // Static dashed orbital guide rings
        canvas.drawCircle(cx, cy, maxRadius * 0.45f, orbitPaint);
        canvas.drawCircle(cx, cy, maxRadius * 0.78f, orbitPaint);

        // 3 expanding pulse waves
        int waveCount = 3;
        for (int i = 0; i < waveCount; i++) {
            float progress = (phase + (i / (float) waveCount)) % 1f;
            float radius = maxRadius * (0.22f + 0.78f * progress);
            float fade = 1f - progress;
            int maxAlpha = scanningActive ? 175 : 95;

            sweepPaint.setAlpha((int) (fade * (scanningActive ? 42 : 20)));
            canvas.drawCircle(cx, cy, radius, sweepPaint);

            ringPaint.setAlpha((int) (fade * maxAlpha));
            canvas.drawCircle(cx, cy, radius, ringPaint);
        }
    }
}
