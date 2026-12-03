package com.example.network;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import com.example.BuildConfig;
import com.example.manager.FileManager;
import com.example.manager.ThemeManager;
import com.example.model.FileItem;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okio.BufferedSink;
import retrofit2.Retrofit;
import retrofit2.converter.gson.GsonConverterFactory;

public class ApiClient {
    private static final String KEY_BACKEND_URL = "backend_https_url";
    private static final String KEY_AUTH_TOKEN = "backend_jwt_token_enc";
    private static final String KEY_AUTH_TOKEN_LEGACY = "backend_jwt_token";
    private static final String KEY_DEVICE_ID = "vxx_device_id";
    private static final String KEY_TELEGRAM_USER = "paired_telegram_username";
    private static final String KEYSTORE_ALIAS = "vxx_jwt_storage_key";

    // Ephemeral map used solely in JVM Robolectric tests when AndroidKeyStore hardware provider is absent
    private static final Map<String, String> ROBOLECTRIC_EPHEMERAL_TOKENS = new ConcurrentHashMap<>();

    private final Context context;
    private final SharedPreferences prefs;

    public ApiClient(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences(ThemeManager.PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static boolean isRobolectricTestRuntime() {
        return Build.FINGERPRINT != null && Build.FINGERPRINT.toLowerCase(Locale.ROOT).contains("robolectric");
    }

    public String getBackendUrl() {
        String saved = prefs.getString(KEY_BACKEND_URL, "");
        if (saved != null && saved.startsWith("https://")) {
            return saved;
        }
        String built = BuildConfig.VXX_BACKEND_URL;
        if (built != null && built.startsWith("https://")) {
            return built.endsWith("/") ? built : built + "/";
        }
        return "";
    }

    public boolean setBackendUrl(String url) {
        if (url == null) return false;
        String trimmed = url.trim();
        if (trimmed.isEmpty()) {
            prefs.edit().remove(KEY_BACKEND_URL).apply();
            return true;
        }
        if (!trimmed.startsWith("https://")) {
            return false; // Enforce HTTPS strictly for backend communication
        }
        if (!trimmed.endsWith("/")) {
            trimmed = trimmed + "/";
        }
        prefs.edit().putString(KEY_BACKEND_URL, trimmed).apply();
        return true;
    }

    public void savePairingSession(String token, String telegramUsername) {
        if (token == null || token.trim().isEmpty()) {
            throw new IllegalArgumentException("Token cannot be empty.");
        }
        String encrypted = encryptToken(token);
        if (encrypted == null || encrypted.isEmpty()) {
            throw new IllegalStateException("AndroidKeyStore encryption failed; refusing plaintext JWT storage.");
        }
        prefs.edit()
                .putString(KEY_AUTH_TOKEN, encrypted)
                .remove(KEY_AUTH_TOKEN_LEGACY)
                .putString(KEY_TELEGRAM_USER, telegramUsername != null ? telegramUsername : "Telegram")
                .apply();
    }

    public void clearPairingSession() {
        String stored = prefs.getString(KEY_AUTH_TOKEN, "");
        if (stored != null && stored.startsWith("MEM:")) {
            ROBOLECTRIC_EPHEMERAL_TOKENS.remove(stored.substring(4));
        }
        prefs.edit()
                .remove(KEY_AUTH_TOKEN)
                .remove(KEY_AUTH_TOKEN_LEGACY)
                .remove(KEY_TELEGRAM_USER)
                .apply();
    }

    public String getAuthToken() {
        String enc = prefs.getString(KEY_AUTH_TOKEN, "");
        if (enc != null && !enc.isEmpty()) {
            return decryptToken(enc);
        }
        // Purge any insecure legacy plaintext value if found
        if (prefs.contains(KEY_AUTH_TOKEN_LEGACY)) {
            prefs.edit().remove(KEY_AUTH_TOKEN_LEGACY).apply();
        }
        return "";
    }

    public String getPairedTelegramUser() {
        return prefs.getString(KEY_TELEGRAM_USER, "");
    }

    public boolean isConfigured() {
        String url = getBackendUrl();
        return url != null && url.startsWith("https://");
    }

    public boolean isPaired() {
        return isConfigured() && !getAuthToken().isEmpty();
    }

    public String getOrCreateDeviceId() {
        String id = prefs.getString(KEY_DEVICE_ID, "");
        if (id.isEmpty()) {
            id = "vxx-" + UUID.randomUUID().toString();
            prefs.edit().putString(KEY_DEVICE_ID, id).apply();
        }
        return id;
    }

    public VxxApiService createService() {
        String baseUrl = getBackendUrl();
        if (!baseUrl.startsWith("https://")) {
            throw new IllegalStateException("Backend HTTPS URL is not configured.");
        }
        OkHttpClient client = new OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .writeTimeout(180, TimeUnit.SECONDS)
                .addInterceptor(new Interceptor() {
                    @Override
                    public Response intercept(Chain chain) throws IOException {
                        Request.Builder builder = chain.request().newBuilder()
                                .header("Accept", "application/json");
                        String token = getAuthToken();
                        if (!token.isEmpty()) {
                            builder.header("Authorization", "Bearer " + token);
                        }
                        return chain.proceed(builder.build());
                    }
                })
                .build();

        return new Retrofit.Builder()
                .baseUrl(baseUrl)
                .client(client)
                .addConverterFactory(GsonConverterFactory.create())
                .build()
                .create(VxxApiService.class);
    }

    private String encryptToken(String plain) {
        if (plain == null || plain.isEmpty()) return "";
        try {
            SecretKey key = getOrCreateKeyStoreKey();
            if (key != null) {
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, key);
                byte[] iv = cipher.getIV();
                byte[] enc = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
                return "GCM:" + Base64.encodeToString(iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(enc, Base64.NO_WRAP);
            }
        } catch (Exception ignored) {}

        if (isRobolectricTestRuntime()) {
            String handle = UUID.randomUUID().toString();
            ROBOLECTRIC_EPHEMERAL_TOKENS.put(handle, plain);
            return "MEM:" + handle;
        }
        return "";
    }

    private String decryptToken(String stored) {
        if (stored == null || stored.isEmpty()) return "";
        if (stored.startsWith("GCM:")) {
            try {
                String[] parts = stored.split(":", 3);
                if (parts.length != 3) return "";
                byte[] iv = Base64.decode(parts[1], Base64.NO_WRAP);
                byte[] enc = Base64.decode(parts[2], Base64.NO_WRAP);
                SecretKey key = getOrCreateKeyStoreKey();
                if (key == null) return "";
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
                return new String(cipher.doFinal(enc), StandardCharsets.UTF_8);
            } catch (Exception e) {
                return "";
            }
        }
        if (stored.startsWith("MEM:") && isRobolectricTestRuntime()) {
            String val = ROBOLECTRIC_EPHEMERAL_TOKENS.get(stored.substring(4));
            return val != null ? val : "";
        }
        // Reject & purge legacy plaintext tokens
        prefs.edit().remove(KEY_AUTH_TOKEN).remove(KEY_AUTH_TOKEN_LEGACY).apply();
        return "";
    }

    private SecretKey getOrCreateKeyStoreKey() {
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            if (ks.containsAlias(KEYSTORE_ALIAS)) {
                KeyStore.Entry entry = ks.getEntry(KEYSTORE_ALIAS, null);
                if (entry instanceof KeyStore.SecretKeyEntry) {
                    return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
                }
            }
            KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            kg.init(new KeyGenParameterSpec.Builder(
                    KEYSTORE_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT
            )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build());
            return kg.generateKey();
        } catch (Exception e) {
            return null;
        }
    }

    public interface ProgressListener {
        void onProgress(long bytesWritten, long totalBytes);
    }

    /**
     * Streaming RequestBody for Files and Content URIs (never loads up to 50 MB into RAM).
     */
    public static class StreamingProgressRequestBody extends RequestBody {
        private final File localFile;
        private final FileManager fileManager;
        private final FileItem fileItem;
        private final long totalLength;
        private final MediaType mediaType;
        private final ProgressListener listener;

        public StreamingProgressRequestBody(File localFile, MediaType mediaType, ProgressListener listener) {
            this.localFile = localFile;
            this.fileManager = null;
            this.fileItem = null;
            this.totalLength = localFile.length();
            this.mediaType = mediaType;
            this.listener = listener;
        }

        public StreamingProgressRequestBody(FileManager fileManager, FileItem fileItem, MediaType mediaType, ProgressListener listener) {
            this.localFile = null;
            this.fileManager = fileManager;
            this.fileItem = fileItem;
            this.totalLength = Math.max(0L, fileItem.getSizeBytes());
            this.mediaType = mediaType;
            this.listener = listener;
        }

        @Override
        public MediaType contentType() {
            return mediaType;
        }

        @Override
        public long contentLength() {
            return totalLength > 0 ? totalLength : -1L;
        }

        @Override
        public void writeTo(BufferedSink sink) throws IOException {
            byte[] buf = new byte[32768];
            long uploaded = 0;
            try (InputStream in = openSource()) {
                if (in == null) {
                    throw new IOException("Cannot open input stream for upload.");
                }
                int read;
                while ((read = in.read(buf)) != -1) {
                    sink.write(buf, 0, read);
                    uploaded += read;
                    if (listener != null) {
                        listener.onProgress(uploaded, totalLength > 0 ? totalLength : uploaded);
                    }
                }
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException("Upload stream error: " + e.getMessage(), e);
            }
        }

        private InputStream openSource() throws Exception {
            if (localFile != null) {
                return new FileInputStream(localFile);
            }
            if (fileManager != null && fileItem != null) {
                return fileManager.openInputStream(fileItem);
            }
            return null;
        }
    }
}
