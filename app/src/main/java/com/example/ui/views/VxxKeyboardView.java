package com.example.ui.views;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.content.res.ResourcesCompat;

import com.example.R;

/**
 * Custom-built Termux-style Hacker Keyboard in Java supporting:
 * Numbers (0-9), Lowercase (a-z), Uppercase (A-Z via SHIFT),
 * Full requested Symbols (+×÷=/_[]!@#$%^&*()-'":;,?`~|{}€£¥₩¡¿),
 * plus SPACE, ENTER, BACKSPACE (with repeat), SHIFT, CLEAR, and #.
 * Automatically styled for Light and Night themes.
 */
public class VxxKeyboardView extends LinearLayout {

    public interface KeyListener {
        void onText(String text);
        void onBackspace();
        void onEnter();
        void onClear();
    }

    private static final String[] ROW_NUMBERS = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "0"};
    private static final String[] ROW_Q = {"q", "w", "e", "r", "t", "y", "u", "i", "o", "p"};
    private static final String[] ROW_A = {"a", "s", "d", "f", "g", "h", "j", "k", "l"};
    private static final String[] ROW_Z = {"z", "x", "c", "v", "b", "n", "m"};

    // Page 1 symbols: + × ÷ = / _ [ ] ! @ # $ % ^ & * ( ) - ' " : ; , ?
    private static final String[] SYM1_R1 = {"+", "×", "÷", "=", "/", "_", "[", "]", "!", "@"};
    private static final String[] SYM1_R2 = {"#", "$", "%", "^", "&", "*", "(", ")", "-", "'"};
    private static final String[] SYM1_R3 = {"\"", ":", ";", ",", "?", "`", "~", "|", "{", "}"};
    // Page 2 extra symbols: € £ ¥ ₩ ¡ ¿ plus quick command helpers
    private static final String[] SYM2_R1 = {"€", "£", "¥", "₩", "¡", "¿", "_", "-", "/", "="};
    private static final String[] SYM2_R2 = {"[", "]", "{", "}", "(", ")", "<", ">", "\\", "|"};
    private static final String[] SYM2_R3 = {"#", "@", "!", "?", ":", ";", "\"", "'", "`", "~"};

    private boolean isShifted = false;
    private int symbolPage = 0; // 0 = alpha, 1 = sym page 1, 2 = sym page 2
    private boolean hapticEnabled = true;

    private int keyBgColor;
    private int fnBgColor;
    private int accentColor;
    private int accentInkColor;
    private int textColor;
    private int borderColor;
    private Typeface monoNormal;
    private Typeface monoBold;
    private KeyListener listener;

    private final Runnable repeatDelete = new Runnable() {
        @Override
        public void run() {
            if (listener != null) {
                listener.onBackspace();
            }
            postDelayed(this, 65L);
        }
    };

    public VxxKeyboardView(Context context) {
        super(context);
        init(context);
    }

    public VxxKeyboardView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public VxxKeyboardView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        setOrientation(VERTICAL);
        int padH = dp(4);
        int padV = dp(6);
        setPadding(padH, padV, padH, padV);
        setBackgroundColor(ContextCompat.getColor(context, R.color.vxx_surface));

        keyBgColor = ContextCompat.getColor(context, R.color.vxx_key_bg);
        fnBgColor = ContextCompat.getColor(context, R.color.vxx_key_fn_bg);
        accentColor = ContextCompat.getColor(context, R.color.vxx_accent);
        accentInkColor = ContextCompat.getColor(context, R.color.vxx_accent_ink);
        textColor = ContextCompat.getColor(context, R.color.vxx_text_primary);
        borderColor = ContextCompat.getColor(context, R.color.vxx_border);
        Typeface baseMono = ResourcesCompat.getFont(context, R.font.jetbrains_mono);
        if (baseMono == null) baseMono = Typeface.MONOSPACE;
        monoNormal = Typeface.create(baseMono, Typeface.NORMAL);
        monoBold = Typeface.create(baseMono, Typeface.BOLD);

        rebuildKeyboard();
    }

    public void setKeyListener(KeyListener listener) {
        this.listener = listener;
    }

    public void setHapticEnabled(boolean enabled) {
        this.hapticEnabled = enabled;
    }

    private void rebuildKeyboard() {
        removeAllViews();

        // Always keep Numbers row accessible at the top (Termux style!)
        addView(buildCharRow(ROW_NUMBERS, false));

        if (symbolPage == 0) {
            addView(buildCharRow(ROW_Q, isShifted));
            addView(buildCharRow(ROW_A, isShifted));
            addView(buildAlphaBottomRow());
        } else if (symbolPage == 1) {
            addView(buildCharRow(SYM1_R1, false));
            addView(buildCharRow(SYM1_R2, false));
            addView(buildSymBottomRow(SYM1_R3));
        } else {
            addView(buildCharRow(SYM2_R1, false));
            addView(buildCharRow(SYM2_R2, false));
            addView(buildSymBottomRow(SYM2_R3));
        }

        // Control action row: SYM / # / SPACE / CLR / ENTER
        addView(buildControlRow());
    }

    private LinearLayout newRow() {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, dp(42));
        lp.topMargin = dp(4);
        row.setLayoutParams(lp);
        return row;
    }

    private LinearLayout buildCharRow(String[] chars, boolean upper) {
        LinearLayout row = newRow();
        for (String c : chars) {
            String label = upper ? c.toUpperCase() : c;
            TextView key = createKeyButton(label, 1.0f, false, false);
            key.setOnClickListener(v -> {
                vibrate(v);
                if (listener != null) listener.onText(label);
            });
            row.addView(key);
        }
        return row;
    }

    private LinearLayout buildAlphaBottomRow() {
        LinearLayout row = newRow();

        TextView shiftKey = createKeyButton(isShifted ? "⬆" : "⇧", 1.45f, true, isShifted);
        shiftKey.setContentDescription("Shift");
        shiftKey.setOnClickListener(v -> {
            vibrate(v);
            isShifted = !isShifted;
            rebuildKeyboard();
        });
        row.addView(shiftKey);

        for (String c : ROW_Z) {
            String label = isShifted ? c.toUpperCase() : c;
            TextView key = createKeyButton(label, 1.0f, false, false);
            key.setOnClickListener(v -> {
                vibrate(v);
                if (listener != null) listener.onText(label);
            });
            row.addView(key);
        }

        TextView bkspKey = createBackspaceKey(1.55f);
        row.addView(bkspKey);
        return row;
    }

    private LinearLayout buildSymBottomRow(String[] chars) {
        LinearLayout row = newRow();
        for (int i = 0; i < Math.min(8, chars.length); i++) {
            final String ch = chars[i];
            TextView key = createKeyButton(ch, 1.0f, false, false);
            key.setOnClickListener(v -> {
                vibrate(v);
                if (listener != null) listener.onText(ch);
            });
            row.addView(key);
        }
        for (int i = 8; i < chars.length; i++) {
            final String ch = chars[i];
            TextView key = createKeyButton(ch, 0.9f, false, false);
            key.setOnClickListener(v -> {
                vibrate(v);
                if (listener != null) listener.onText(ch);
            });
            row.addView(key);
        }
        row.addView(createBackspaceKey(1.3f));
        return row;
    }

    private LinearLayout buildControlRow() {
        LinearLayout row = newRow();

        String symLabel = symbolPage == 0 ? "?#*" : (symbolPage == 1 ? "€£¥" : "ABC");
        TextView symBtn = createKeyButton(symLabel, 1.4f, true, symbolPage != 0);
        symBtn.setContentDescription("Symbols toggle");
        symBtn.setOnClickListener(v -> {
            vibrate(v);
            symbolPage = (symbolPage + 1) % 3;
            rebuildKeyboard();
        });
        row.addView(symBtn);

        TextView hashBtn = createKeyButton("#", 0.9f, true, false);
        hashBtn.setContentDescription("Hash prefix");
        hashBtn.setOnClickListener(v -> {
            vibrate(v);
            if (listener != null) listener.onText("#");
        });
        row.addView(hashBtn);

        TextView spaceBtn = createKeyButton("SPACE", 3.1f, false, false);
        spaceBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        spaceBtn.setOnClickListener(v -> {
            vibrate(v);
            if (listener != null) listener.onText(" ");
        });
        row.addView(spaceBtn);

        TextView clearBtn = createKeyButton("CLR", 1.25f, true, false);
        clearBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        clearBtn.setOnClickListener(v -> {
            vibrate(v);
            if (listener != null) listener.onClear();
        });
        row.addView(clearBtn);

        TextView enterBtn = createKeyButton("ENTER", 1.65f, true, true);
        enterBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        enterBtn.setOnClickListener(v -> {
            vibrate(v);
            if (listener != null) listener.onEnter();
        });
        row.addView(enterBtn);

        return row;
    }

    private TextView createBackspaceKey(float weight) {
        TextView bksp = createKeyButton("⌫", weight, true, false);
        bksp.setContentDescription("Backspace");
        bksp.setOnTouchListener((v, event) -> {
            switch (event.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    v.setPressed(true);
                    vibrate(v);
                    if (listener != null) listener.onBackspace();
                    removeCallbacks(repeatDelete);
                    postDelayed(repeatDelete, 380L);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.setPressed(false);
                    removeCallbacks(repeatDelete);
                    return true;
            }
            return false;
        });
        return bksp;
    }

    private TextView createKeyButton(String label, float weight, boolean isFunction, boolean isActive) {
        TextView tv = new TextView(getContext());
        LayoutParams lp = new LayoutParams(0, LayoutParams.MATCH_PARENT, weight);
        int m = dp(2);
        lp.setMargins(m, 0, m, 0);
        tv.setLayoutParams(lp);
        tv.setGravity(Gravity.CENTER);
        tv.setText(label);
        tv.setSingleLine(true);
        tv.setTypeface(isFunction ? monoBold : monoNormal);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, label.length() > 1 ? 11.5f : 15f);

        int bg = isActive ? accentColor : (isFunction ? fnBgColor : keyBgColor);
        int fg = isActive ? Color.parseColor("#0A220A") : (isFunction ? accentInkColor : textColor);
        tv.setTextColor(fg);

        GradientDrawable shape = new GradientDrawable();
        shape.setShape(GradientDrawable.RECTANGLE);
        shape.setCornerRadius(dp(7));
        shape.setColor(bg);
        shape.setStroke(dp(1), isActive ? accentInkColor : borderColor);

        RippleDrawable ripple = new RippleDrawable(
                ColorStateList.valueOf(isActive ? Color.parseColor("#55FFFFFF") : accentColor),
                shape,
                null
        );
        tv.setBackground(ripple);
        tv.setClickable(true);
        tv.setFocusable(true);
        return tv;
    }

    private void vibrate(android.view.View v) {
        if (hapticEnabled) {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(repeatDelete);
        super.onDetachedFromWindow();
    }
}
