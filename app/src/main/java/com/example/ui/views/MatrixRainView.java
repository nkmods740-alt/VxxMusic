package com.example.ui.views;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.content.res.ResourcesCompat;

import com.example.R;

import java.util.Random;

/**
 * Lightweight, battery-friendly animated hacker numbers / Matrix rain background.
 * Runs at ~22 fps with pre-allocated column arrays and automatically pauses when
 * detached or not visible.
 */
public class MatrixRainView extends View {

    private static final String[] DIGITS = {
            "0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "A", "F", "X", "#"
    };
    private static final long FRAME_DELAY_MS = 45L;

    private final Paint digitPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint headPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Random random = new Random();

    private int columnCount = 0;
    private float columnWidth = 42f;
    private float textSizePx = 30f;
    private float[] dropY = new float[0];
    private float[] speeds = new float[0];
    private int[] trailLengths = new int[0];
    private int[] digitSeed = new int[0];

    private boolean isRunning = false;
    private int frameCounter = 0;
    private int baseDigitColor;
    private int headDigitColor;

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isRunning) return;
            stepSimulation();
            invalidate();
            postDelayed(this, FRAME_DELAY_MS);
        }
    };

    public MatrixRainView(Context context) {
        super(context);
        init(context);
    }

    public MatrixRainView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public MatrixRainView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        float density = context.getResources().getDisplayMetrics().density;
        textSizePx = 13f * density;
        columnWidth = 22f * density;

        baseDigitColor = ContextCompat.getColor(context, R.color.vxx_matrix_digit);
        headDigitColor = ContextCompat.getColor(context, R.color.vxx_matrix_head);

        Typeface mono = ResourcesCompat.getFont(context, R.font.jetbrains_mono);
        if (mono == null) mono = Typeface.MONOSPACE;

        digitPaint.setTypeface(mono);
        digitPaint.setTextSize(textSizePx);
        digitPaint.setColor(baseDigitColor);

        headPaint.setTypeface(Typeface.create(mono, Typeface.BOLD));
        headPaint.setTextSize(textSizePx);
        headPaint.setColor(headDigitColor);
    }

    public void setIntensity(float alphaFactor) {
        setAlpha(Math.max(0.15f, Math.min(1f, alphaFactor)));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) return;

        // Keep column count sparse for low-RAM and battery friendliness
        int computed = Math.max(8, Math.min(28, (int) (w / columnWidth)));
        columnCount = computed;
        dropY = new float[columnCount];
        speeds = new float[columnCount];
        trailLengths = new int[columnCount];
        digitSeed = new int[columnCount];

        for (int i = 0; i < columnCount; i++) {
            dropY[i] = -random.nextInt(Math.max(1, h));
            speeds[i] = (textSizePx * 0.28f) + random.nextFloat() * (textSizePx * 0.32f);
            trailLengths[i] = 4 + random.nextInt(7);
            digitSeed[i] = random.nextInt(DIGITS.length);
        }
    }

    private void stepSimulation() {
        int h = getHeight();
        if (h <= 0) return;
        frameCounter++;
        for (int i = 0; i < columnCount; i++) {
            dropY[i] += speeds[i];
            if (frameCounter % 4 == (i % 4) && random.nextInt(10) < 3) {
                digitSeed[i] = (digitSeed[i] + 1 + random.nextInt(5)) % DIGITS.length;
            }
            if (dropY[i] - trailLengths[i] * textSizePx * 1.15f > h) {
                dropY[i] = -random.nextInt(h / 2 + 100);
                speeds[i] = (textSizePx * 0.26f) + random.nextFloat() * (textSizePx * 0.34f);
                trailLengths[i] = 4 + random.nextInt(7);
            }
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (columnCount <= 0) return;

        float colSpacing = (float) getWidth() / columnCount;
        float stepY = textSizePx * 1.18f;
        int viewH = getHeight();
        int baseAlpha = (baseDigitColor >>> 24) & 0xFF;

        for (int i = 0; i < columnCount; i++) {
            float x = i * colSpacing + colSpacing * 0.25f;
            float headY = dropY[i];
            int trail = trailLengths[i];

            for (int t = 0; t < trail; t++) {
                float y = headY - t * stepY;
                if (y < -textSizePx || y > viewH + textSizePx) continue;
                String ch = DIGITS[(digitSeed[i] + t * 3 + (frameCounter / 7)) % DIGITS.length];
                if (t == 0) {
                    canvas.drawText(ch, x, y, headPaint);
                } else {
                    float fade = 1f - ((float) t / trail);
                    int a = Math.max(12, (int) (baseAlpha * fade));
                    digitPaint.setAlpha(a);
                    canvas.drawText(ch, x, y, digitPaint);
                }
            }
        }
        digitPaint.setAlpha(baseAlpha);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        startAnimationLoop();
    }

    @Override
    protected void onDetachedFromWindow() {
        stopAnimationLoop();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility == VISIBLE) {
            startAnimationLoop();
        } else {
            stopAnimationLoop();
        }
    }

    public void startAnimationLoop() {
        if (isRunning) return;
        isRunning = true;
        removeCallbacks(tickRunnable);
        post(tickRunnable);
    }

    public void stopAnimationLoop() {
        isRunning = false;
        removeCallbacks(tickRunnable);
    }
}
