package com.example.ui.views;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.content.res.ResourcesCompat;
import androidx.core.graphics.drawable.DrawableCompat;

import com.example.R;

/**
 * Custom animated Neon Wave bottom navigation bar with 3 tabs: Home, Apps, Settings.
 * Renders a flowing neon wave crest, sliding glow selection pill, and hacker icons.
 */
public class NeonWaveNavView extends View {

    public interface OnTabSelectedListener {
        void onTabSelected(int index);
    }

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint waveStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint waveGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path wavePath = new Path();
    private final Path fillPath = new Path();
    private final RectF pillRect = new RectF();

    private String[] labels;
    private Drawable[] icons;
    private int selectedIndex = 0;
    private float indicatorPosition = 0f;
    private float wavePhase = 0f;
    private int bottomInsetPx = 0;

    private int accentColor;
    private int accentInkColor;
    private int inactiveColor;
    private int navBgColor;
    private int dangerColor;
    private float density;
    private boolean alertActive = false;
    private final Paint alertDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint alertHaloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private ValueAnimator waveAnimator;
    private ValueAnimator slideAnimator;
    private OnTabSelectedListener listener;

    public NeonWaveNavView(Context context) {
        super(context);
        init(context);
    }

    public NeonWaveNavView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public NeonWaveNavView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        density = context.getResources().getDisplayMetrics().density;
        accentColor = ContextCompat.getColor(context, R.color.vxx_accent);
        accentInkColor = ContextCompat.getColor(context, R.color.vxx_accent_ink);
        inactiveColor = ContextCompat.getColor(context, R.color.vxx_text_secondary);
        navBgColor = ContextCompat.getColor(context, R.color.vxx_nav_bg);
        dangerColor = ContextCompat.getColor(context, R.color.vxx_danger);

        alertDotPaint.setColor(dangerColor);
        alertHaloPaint.setColor(dangerColor);
        alertHaloPaint.setAlpha(75);

        labels = new String[] {
                context.getString(R.string.nav_home),
                context.getString(R.string.nav_apps),
                context.getString(R.string.nav_settings)
        };

        icons = new Drawable[] {
                loadIcon(context, R.drawable.ic_terminal),
                loadIcon(context, R.drawable.ic_lock_closed),
                loadIcon(context, R.drawable.ic_settings_hex)
        };

        bgPaint.setColor(navBgColor);

        waveStrokePaint.setStyle(Paint.Style.STROKE);
        waveStrokePaint.setStrokeWidth(2.2f * density);
        waveStrokePaint.setColor(accentColor);

        waveGlowPaint.setStyle(Paint.Style.STROKE);
        waveGlowPaint.setStrokeWidth(6f * density);
        waveGlowPaint.setColor(accentColor);
        waveGlowPaint.setAlpha(60);

        pillPaint.setColor(ContextCompat.getColor(context, R.color.vxx_accent_soft));
        pillStrokePaint.setStyle(Paint.Style.STROKE);
        pillStrokePaint.setStrokeWidth(1.2f * density);
        pillStrokePaint.setColor(accentInkColor);

        Typeface mono = ResourcesCompat.getFont(context, R.font.jetbrains_mono);
        labelPaint.setTypeface(Typeface.create(mono != null ? mono : Typeface.MONOSPACE, Typeface.BOLD));
        labelPaint.setTextSize(11.5f * context.getResources().getDisplayMetrics().scaledDensity);
        labelPaint.setTextAlign(Paint.Align.CENTER);

        setClickable(true);
    }

    private Drawable loadIcon(Context context, int resId) {
        Drawable d = ContextCompat.getDrawable(context, resId);
        return d != null ? DrawableCompat.wrap(d.mutate()) : null;
    }

    public void setOnTabSelectedListener(OnTabSelectedListener listener) {
        this.listener = listener;
    }

    public void setBottomInset(int px) {
        if (bottomInsetPx != px) {
            bottomInsetPx = Math.max(0, px);
            requestLayout();
            invalidate();
        }
    }

    public void setAlertActive(boolean active) {
        if (this.alertActive != active) {
            this.alertActive = active;
            invalidate();
        }
    }

    public int getSelectedIndex() {
        return selectedIndex;
    }

    public void setSelectedIndex(int index, boolean animate) {
        if (index < 0 || index >= 3) return;
        selectedIndex = index;
        if (slideAnimator != null) slideAnimator.cancel();
        if (animate) {
            slideAnimator = ValueAnimator.ofFloat(indicatorPosition, index);
            slideAnimator.setDuration(240);
            slideAnimator.setInterpolator(new DecelerateInterpolator());
            slideAnimator.addUpdateListener(anim -> {
                indicatorPosition = (float) anim.getAnimatedValue();
                invalidate();
            });
            slideAnimator.start();
        } else {
            indicatorPosition = index;
            invalidate();
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int desiredH = (int) (72f * density) + bottomInsetPx;
        int w = MeasureSpec.getSize(widthMeasureSpec);
        setMeasuredDimension(w, resolveSize(desiredH, heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float contentH = getHeight() - bottomInsetPx;
        if (w <= 0 || contentH <= 0) return;

        float waveBaseline = 8f * density;
        float tabWidth = w / 3f;
        float activeCenterX = (indicatorPosition + 0.5f) * tabWidth;

        // Draw nav bar body beneath the wave crest
        wavePath.reset();
        wavePath.moveTo(0f, waveBaseline);
        int segments = 48;
        for (int i = 0; i <= segments; i++) {
            float x = (w * i) / segments;
            float dist = Math.abs(x - activeCenterX) / (tabWidth * 0.65f);
            float bell = (float) Math.exp(-(dist * dist) * 2.2f);
            float ripple = (float) Math.sin((x / (18f * density)) - wavePhase) * (1.8f * density);
            float y = waveBaseline - bell * (5.5f * density) + ripple * (0.4f + 0.6f * bell);
            wavePath.lineTo(x, y);
        }

        // Fill background below wave (reuse pre-allocated Path to avoid GC churn)
        fillPath.set(wavePath);
        fillPath.lineTo(w, getHeight());
        fillPath.lineTo(0f, getHeight());
        fillPath.close();
        canvas.drawPath(fillPath, bgPaint);

        // Glowing neon wave stroke
        canvas.drawPath(wavePath, waveGlowPaint);
        canvas.drawPath(wavePath, waveStrokePaint);

        // Sliding pill behind active tab icon + label
        float pillW = Math.min(tabWidth * 0.78f, 98f * density);
        float pillTop = waveBaseline + 8f * density;
        float pillBottom = contentH - 8f * density;
        pillRect.set(activeCenterX - pillW / 2f, pillTop, activeCenterX + pillW / 2f, pillBottom);
        canvas.drawRoundRect(pillRect, 14f * density, 14f * density, pillPaint);
        canvas.drawRoundRect(pillRect, 14f * density, 14f * density, pillStrokePaint);

        // Draw icons and labels
        int iconSize = (int) (22f * density);
        float iconCenterY = pillTop + (pillBottom - pillTop) * 0.36f;
        float labelY = pillBottom - 8f * density;

        for (int i = 0; i < 3; i++) {
            float cx = (i + 0.5f) * tabWidth;
            boolean active = (i == selectedIndex);
            int color = active ? accentInkColor : inactiveColor;

            Drawable icon = icons[i];
            if (icon != null) {
                DrawableCompat.setTint(icon, color);
                int left = (int) (cx - iconSize / 2f);
                int top = (int) (iconCenterY - iconSize / 2f);
                icon.setBounds(left, top, left + iconSize, top + iconSize);
                icon.draw(canvas);
            }

            if (alertActive && i == 0) {
                float dotX = cx + iconSize * 0.56f;
                float dotY = iconCenterY - iconSize * 0.42f;
                float pulse = 0.7f + 0.3f * (float) Math.sin(wavePhase * 2f);
                alertHaloPaint.setAlpha((int) (90 * pulse));
                canvas.drawCircle(dotX, dotY, 7f * density, alertHaloPaint);
                canvas.drawCircle(dotX, dotY, 3.6f * density, alertDotPaint);
            }

            labelPaint.setColor(color);
            labelPaint.setAlpha(active ? 255 : 190);
            canvas.drawText(labels[i], cx, labelY, labelPaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event.getAction() == MotionEvent.ACTION_UP) {
            float w = getWidth();
            if (w > 0) {
                int idx = (int) (event.getX() / (w / 3f));
                idx = Math.max(0, Math.min(2, idx));
                performClick();
                if (idx != selectedIndex) {
                    setSelectedIndex(idx, true);
                }
                if (listener != null) {
                    listener.onTabSelected(idx);
                }
            }
            return true;
        }
        return event.getAction() == MotionEvent.ACTION_DOWN || super.onTouchEvent(event);
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        startWave();
    }

    @Override
    protected void onDetachedFromWindow() {
        stopWave();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility == VISIBLE) {
            startWave();
        } else {
            stopWave();
        }
    }

    private void startWave() {
        if (waveAnimator != null && waveAnimator.isRunning()) return;
        waveAnimator = ValueAnimator.ofFloat(0f, (float) (Math.PI * 2.0));
        waveAnimator.setDuration(2800L);
        waveAnimator.setRepeatCount(ValueAnimator.INFINITE);
        waveAnimator.addUpdateListener(anim -> {
            wavePhase = (float) anim.getAnimatedValue();
            invalidate();
        });
        waveAnimator.start();
    }

    private void stopWave() {
        if (waveAnimator != null) {
            waveAnimator.cancel();
            waveAnimator = null;
        }
        if (slideAnimator != null) {
            slideAnimator.cancel();
            slideAnimator = null;
        }
    }
}
