package com.example.security;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Handles cryptographic PIN hashing, brute-force cooldown protection, and
 * constant-time recovery key verification. No plaintext PIN or recovery key
 * is ever stored, logged, or exposed.
 */
public final class SecurityManager {

    private static final String PREFS_NAME = "vxxlock_sec_vault";
    private static final String KEY_PIN_SALT = "pin_salt";
    private static final String KEY_PIN_HASH = "pin_hash";
    private static final String KEY_PIN_ITER = "pin_iter";
    private static final String KEY_PIN_LENGTH = "pin_length";
    private static final String KEY_FAILED_ATTEMPTS = "failed_attempts";
    private static final String KEY_LOCKOUT_UNTIL = "lockout_until_ms";
    private static final String KEY_DEV_FAILED = "dev_failed_attempts";
    private static final String KEY_DEV_LOCKOUT = "dev_lockout_until_ms";

    private static final int PIN_ITERATIONS = 12000;
    private static final int SALT_LENGTH = 16;
    private static final int KEY_LENGTH_BYTES = 32;
    private static final long BASE_LOCKOUT_MS = 30_000L;
    private static final long DEV_LOCKOUT_MS = 60_000L;
    private static final int DEV_MAX_ATTEMPTS = 5;

    // Precomputed PBKDF2-HMAC-SHA256 (12,000 iterations) salt and derived digest
    // for hidden developer recovery authentication. Plaintext key is not bundled.
    private static final String RECOVERY_SALT_B64 = "hozqO+hep7xGSICL7VWidg==";
    private static final String RECOVERY_HASH_B64 = "zHoEjdSJJquw/MnPb6tmwRcGvUnfLzAAODn6yosoCXg=";
    private static final int RECOVERY_ITERATIONS = 12000;

    private static final ExecutorService CRYPTO_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    public interface AuthCallback {
        void onResult(AuthResult result);
    }

    public interface SaveCallback {
        void onDone(boolean success);
    }

    private final SharedPreferences prefs;
    private final SecureRandom secureRandom = new SecureRandom();

    public SecurityManager(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public boolean isPinSet() {
        return !TextUtils.isEmpty(prefs.getString(KEY_PIN_SALT, null))
                && !TextUtils.isEmpty(prefs.getString(KEY_PIN_HASH, null));
    }

    /**
     * Returns only the integer length of the saved PIN (4–8), or 0 if unset/unknown.
     * Used exclusively so the lock screen can auto-verify without an OK button.
     */
    public int getPinLength() {
        if (!isPinSet()) return 0;
        return prefs.getInt(KEY_PIN_LENGTH, 0);
    }

    public boolean setPin(String pin) {
        if (pin == null || pin.length() < 4 || pin.length() > 8) {
            return false;
        }
        for (int i = 0; i < pin.length(); i++) {
            if (!Character.isDigit(pin.charAt(i))) {
                return false;
            }
        }
        byte[] salt = new byte[SALT_LENGTH];
        secureRandom.nextBytes(salt);
        byte[] hash = pbkdf2HmacSha256(pin.getBytes(StandardCharsets.UTF_8), salt, PIN_ITERATIONS, KEY_LENGTH_BYTES);
        if (hash == null) {
            return false;
        }
        prefs.edit()
                .putString(KEY_PIN_SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
                .putString(KEY_PIN_HASH, Base64.encodeToString(hash, Base64.NO_WRAP))
                .putInt(KEY_PIN_ITER, PIN_ITERATIONS)
                .putInt(KEY_PIN_LENGTH, pin.length())
                .putInt(KEY_FAILED_ATTEMPTS, 0)
                .putLong(KEY_LOCKOUT_UNTIL, 0L)
                .apply();
        Arrays.fill(hash, (byte) 0);
        return true;
    }

    public void setPinAsync(final String pin, final SaveCallback callback) {
        CRYPTO_EXECUTOR.execute(() -> {
            final boolean ok = setPin(pin);
            MAIN_HANDLER.post(() -> {
                if (callback != null) callback.onDone(ok);
            });
        });
    }

    public void verifyPinAsync(final String candidatePin, final int maxAttempts, final AuthCallback callback) {
        CRYPTO_EXECUTOR.execute(() -> {
            final AuthResult res = verifyPin(candidatePin, maxAttempts);
            MAIN_HANDLER.post(() -> {
                if (callback != null) callback.onResult(res);
            });
        });
    }

    public void verifyRecoveryKeyAsync(final String inputKey, final AuthCallback callback) {
        CRYPTO_EXECUTOR.execute(() -> {
            final AuthResult res = verifyRecoveryKey(inputKey);
            MAIN_HANDLER.post(() -> {
                if (callback != null) callback.onResult(res);
            });
        });
    }

    public AuthResult verifyPin(String candidatePin, int maxAttempts) {
        long remaining = getLockoutRemainingSeconds();
        if (remaining > 0) {
            return AuthResult.lockedOut(remaining);
        }
        if (!isPinSet()) {
            return AuthResult.noPin();
        }
        if (candidatePin == null || candidatePin.isEmpty()) {
            return AuthResult.wrong(getFailedAttempts(), maxAttempts);
        }
        String saltB64 = prefs.getString(KEY_PIN_SALT, null);
        String expectedB64 = prefs.getString(KEY_PIN_HASH, null);
        int iterations = prefs.getInt(KEY_PIN_ITER, PIN_ITERATIONS);
        if (saltB64 == null || expectedB64 == null) {
            return AuthResult.noPin();
        }

        byte[] salt = Base64.decode(saltB64, Base64.NO_WRAP);
        byte[] expected = Base64.decode(expectedB64, Base64.NO_WRAP);
        byte[] actual = pbkdf2HmacSha256(candidatePin.getBytes(StandardCharsets.UTF_8), salt, iterations, expected.length);
        boolean matched = actual != null && MessageDigest.isEqual(actual, expected);
        if (actual != null) {
            Arrays.fill(actual, (byte) 0);
        }
        Arrays.fill(expected, (byte) 0);

        if (matched) {
            prefs.edit()
                    .putInt(KEY_FAILED_ATTEMPTS, 0)
                    .putLong(KEY_LOCKOUT_UNTIL, 0L)
                    .apply();
            return AuthResult.success();
        } else {
            int fails = prefs.getInt(KEY_FAILED_ATTEMPTS, 0) + 1;
            int effectiveMax = Math.max(3, maxAttempts);
            if (fails >= effectiveMax) {
                long lockoutMs = BASE_LOCKOUT_MS * Math.min(4, (fails / effectiveMax));
                long until = System.currentTimeMillis() + lockoutMs;
                prefs.edit()
                        .putInt(KEY_FAILED_ATTEMPTS, fails)
                        .putLong(KEY_LOCKOUT_UNTIL, until)
                        .apply();
                return AuthResult.lockedOut((lockoutMs + 999L) / 1000L);
            } else {
                prefs.edit().putInt(KEY_FAILED_ATTEMPTS, fails).apply();
                return AuthResult.wrong(fails, effectiveMax);
            }
        }
    }

    public AuthResult verifyRecoveryKey(String inputKey) {
        long remaining = getDevLockoutRemainingSeconds();
        if (remaining > 0) {
            return AuthResult.lockedOut(remaining);
        }
        if (inputKey == null || inputKey.trim().isEmpty()) {
            return recordDevFailure();
        }
        byte[] salt = Base64.decode(RECOVERY_SALT_B64, Base64.NO_WRAP);
        byte[] expected = Base64.decode(RECOVERY_HASH_B64, Base64.NO_WRAP);
        byte[] actual = pbkdf2HmacSha256(
                inputKey.trim().getBytes(StandardCharsets.UTF_8),
                salt,
                RECOVERY_ITERATIONS,
                expected.length
        );
        boolean matched = actual != null && MessageDigest.isEqual(actual, expected);
        if (actual != null) {
            Arrays.fill(actual, (byte) 0);
        }
        Arrays.fill(expected, (byte) 0);

        if (matched) {
            prefs.edit()
                    .putInt(KEY_DEV_FAILED, 0)
                    .putLong(KEY_DEV_LOCKOUT, 0L)
                    .apply();
            return AuthResult.success();
        }
        return recordDevFailure();
    }

    private AuthResult recordDevFailure() {
        int fails = prefs.getInt(KEY_DEV_FAILED, 0) + 1;
        if (fails >= DEV_MAX_ATTEMPTS) {
            long until = System.currentTimeMillis() + DEV_LOCKOUT_MS;
            prefs.edit()
                    .putInt(KEY_DEV_FAILED, fails)
                    .putLong(KEY_DEV_LOCKOUT, until)
                    .apply();
            return AuthResult.lockedOut((DEV_LOCKOUT_MS + 999L) / 1000L);
        }
        prefs.edit().putInt(KEY_DEV_FAILED, fails).apply();
        return AuthResult.wrong(fails, DEV_MAX_ATTEMPTS);
    }

    public void clearPin() {
        prefs.edit()
                .remove(KEY_PIN_SALT)
                .remove(KEY_PIN_HASH)
                .remove(KEY_PIN_ITER)
                .remove(KEY_PIN_LENGTH)
                .putInt(KEY_FAILED_ATTEMPTS, 0)
                .putLong(KEY_LOCKOUT_UNTIL, 0L)
                .apply();
    }

    public void resetSecurityCounters() {
        prefs.edit()
                .putInt(KEY_FAILED_ATTEMPTS, 0)
                .putLong(KEY_LOCKOUT_UNTIL, 0L)
                .putInt(KEY_DEV_FAILED, 0)
                .putLong(KEY_DEV_LOCKOUT, 0L)
                .apply();
    }

    public int getFailedAttempts() {
        return prefs.getInt(KEY_FAILED_ATTEMPTS, 0);
    }

    public long getLockoutRemainingSeconds() {
        long until = prefs.getLong(KEY_LOCKOUT_UNTIL, 0L);
        long diff = until - System.currentTimeMillis();
        return diff > 0 ? (diff + 999L) / 1000L : 0L;
    }

    public long getDevLockoutRemainingSeconds() {
        long until = prefs.getLong(KEY_DEV_LOCKOUT, 0L);
        long diff = until - System.currentTimeMillis();
        return diff > 0 ? (diff + 999L) / 1000L : 0L;
    }

    /**
     * Returns a non-reversible short digest fingerprint confirming recovery key slot is active.
     */
    public String getRecoveryKeyFingerprint() {
        try {
            byte[] raw = Base64.decode(RECOVERY_HASH_B64, Base64.NO_WRAP);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(raw);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 6; i++) {
                if (i > 0) sb.append(':');
                sb.append(String.format("%02X", digest[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            return "UNAVAILABLE";
        }
    }

    /**
     * Pure RFC 2898 PBKDF2-HMAC-SHA256 using javax.crypto.Mac so behavior is identical
     * on Android 7 (API 24) through Android 17 (API 37).
     */
    private static byte[] pbkdf2HmacSha256(byte[] password, byte[] salt, int iterations, int dkLen) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(password, "HmacSHA256"));
            int hLen = mac.getMacLength();
            int l = (dkLen + hLen - 1) / hLen;
            byte[] dk = new byte[l * hLen];
            byte[] blockIndex = new byte[4];
            byte[] saltAndIndex = new byte[salt.length + 4];
            System.arraycopy(salt, 0, saltAndIndex, 0, salt.length);

            for (int i = 1; i <= l; i++) {
                blockIndex[0] = (byte) (i >>> 24);
                blockIndex[1] = (byte) (i >>> 16);
                blockIndex[2] = (byte) (i >>> 8);
                blockIndex[3] = (byte) i;
                System.arraycopy(blockIndex, 0, saltAndIndex, salt.length, 4);

                byte[] u = mac.doFinal(saltAndIndex);
                byte[] t = u.clone();
                for (int c = 1; c < iterations; c++) {
                    u = mac.doFinal(u);
                    for (int j = 0; j < hLen; j++) {
                        t[j] ^= u[j];
                    }
                }
                System.arraycopy(t, 0, dk, (i - 1) * hLen, hLen);
            }
            return Arrays.copyOf(dk, dkLen);
        } catch (Exception e) {
            return null;
        }
    }

    public static final class AuthResult {
        public enum Status { SUCCESS, WRONG, LOCKED_OUT, NO_PIN }

        public final Status status;
        public final int attempts;
        public final int maxAttempts;
        public final long lockoutSeconds;

        private AuthResult(Status status, int attempts, int maxAttempts, long lockoutSeconds) {
            this.status = status;
            this.attempts = attempts;
            this.maxAttempts = maxAttempts;
            this.lockoutSeconds = lockoutSeconds;
        }

        public static AuthResult success() {
            return new AuthResult(Status.SUCCESS, 0, 0, 0);
        }

        public static AuthResult wrong(int attempts, int maxAttempts) {
            return new AuthResult(Status.WRONG, attempts, maxAttempts, 0);
        }

        public static AuthResult lockedOut(long seconds) {
            return new AuthResult(Status.LOCKED_OUT, 0, 0, seconds);
        }

        public static AuthResult noPin() {
            return new AuthResult(Status.NO_PIN, 0, 0, 0);
        }
    }
}
