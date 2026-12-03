package com.example.manager;

import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import com.example.model.FileItem;
import com.example.model.PeerDevice;
import com.example.model.TransferSessionInfo;
import com.example.service.TransferService;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Type;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public class OfflineTransferManager {

    public static class IncomingFileOffer {
        public String name;
        public long size;
        public String mimeType;
        public String sha256;
        public String relativePath;
        public boolean accepted = true;

        public IncomingFileOffer(String name, long size, String mimeType, String sha256) {
            this(name, size, mimeType, sha256, null);
        }

        public IncomingFileOffer(String name, long size, String mimeType, String sha256, String relativePath) {
            this.name = name;
            this.size = size;
            this.mimeType = mimeType;
            this.sha256 = sha256;
            this.relativePath = relativePath;
        }
    }

    public interface ConsentCallback {
        void onAcceptSelected(List<IncomingFileOffer> selected);
        void onRejectAll();
    }

    public interface TransferEvents {
        void onSessionStarted(TransferSessionInfo info, Bitmap qrBitmap);
        void onSessionStopped();
        void onPeerConnected(String peerName, String transportLabel);
        void onIncomingConsentRequested(String senderName, String transportLabel, List<IncomingFileOffer> files, ConsentCallback callback);
        void onProgress(String fileName, long transferredBytes, long totalBytes, double speedMBps, boolean paused);
        void onFileIntegrityVerified(String fileName, boolean valid);
        void onTransferCompleted(String summary);
        void onTransferError(String message);
        void onLocalPeersDiscovered(List<PeerDevice> peers);
    }

    public static final int DEFAULT_TRANSFER_PORT = 50555;
    private static final String SERVICE_TYPE = "_vxxshare._tcp.";
    private static final int CHUNK_SIZE = 65536;
    private static final int GCM_TAG_BITS = 128;

    private static final byte FRAME_EOF = 0x00;
    private static final byte FRAME_DATA = 0x01;
    private static final byte FRAME_KEEPALIVE = 0x02;
    private static final byte FRAME_CANCEL = 0x03;

    private final Context context;
    private final FileManager fileManager;
    private final TransferHistoryManager historyManager;
    private final TransferEvents events;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Gson gson = new Gson();
    private final SecureRandom secureRandom = new SecureRandom();

    private ServerSocket serverSocket;
    private NsdManager nsdManager;
    private NsdManager.RegistrationListener nsdRegListener;
    private NsdManager.DiscoveryListener nsdDiscListener;
    private final List<PeerDevice> localWifiPeers = new ArrayList<>();

    private volatile boolean sessionActive = false;
    private volatile boolean paused = false;
    private volatile boolean cancelled = false;
    private String currentCode = "";
    private List<FileItem> sendQueue = new ArrayList<>();
    private volatile TransferSessionInfo activeSessionInfo;

    public OfflineTransferManager(Context context, FileManager fileManager, TransferHistoryManager historyManager, TransferEvents events) {
        this.context = context.getApplicationContext();
        this.fileManager = fileManager;
        this.historyManager = historyManager;
        this.events = events;
        this.nsdManager = (NsdManager) this.context.getSystemService(Context.NSD_SERVICE);
    }

    public boolean isPaused() {
        return paused;
    }

    public void setPaused(boolean paused) {
        this.paused = paused;
    }

    public void cancelActiveTransfer() {
        this.cancelled = true;
        this.paused = false;
    }

    public void refreshGroupOwnerIp(String groupOwnerIp) {
        TransferSessionInfo current = this.activeSessionInfo;
        if (!sessionActive || current == null || groupOwnerIp == null || groupOwnerIp.trim().isEmpty()) {
            return;
        }
        String cleanIp = groupOwnerIp.trim();
        if (!cleanIp.equals(current.ip)) {
            current.ip = cleanIp;
            current.expiresAt = System.currentTimeMillis() + TransferSessionInfo.DEFAULT_TTL_MS;
            Bitmap qr = generateQrBitmap(gson.toJson(current), 512);
            mainHandler.post(() -> events.onSessionStarted(current, qr));
        }
    }

    public void startSenderSession(List<FileItem> files, String btHint) {
        stopSession();
        if (files == null || files.isEmpty()) {
            postError("Select at least one file before starting a transfer session.");
            return;
        }
        this.sendQueue = new ArrayList<>(files);
        this.cancelled = false;
        this.paused = false;
        this.sessionActive = true;

        new Thread(() -> {
            try {
                try {
                    serverSocket = new ServerSocket(DEFAULT_TRANSFER_PORT);
                } catch (IOException busy) {
                    serverSocket = new ServerSocket(0);
                }
                int port = serverSocket.getLocalPort();
                String ip = getBestLocalIpAddress();
                if (ip == null) {
                    ip = "192.168.49.1";
                }
                currentCode = generateConnectionCode();
                String deviceName = Build.MODEL != null ? Build.MODEL : "Android Device";

                TransferSessionInfo info = new TransferSessionInfo(deviceName, ip, port, currentCode, "ECDH_P256", btHint);
                this.activeSessionInfo = info;
                Bitmap qr = generateQrBitmap(gson.toJson(info), 512);
                registerNsdService(deviceName + "-" + currentCode, port);

                mainHandler.post(() -> events.onSessionStarted(info, qr));

                while (sessionActive && !serverSocket.isClosed()) {
                    Socket client = serverSocket.accept();
                    client.setSoTimeout(30000);
                    handleSenderSocket(
                            client.getInputStream(),
                            client.getOutputStream(),
                            client.getInetAddress().getHostAddress(),
                            "Local Wi-Fi / Wi-Fi Direct",
                            () -> {
                                try { client.close(); } catch (IOException ignored) {}
                            }
                    );
                }
            } catch (IOException e) {
                if (sessionActive) {
                    postError("Session closed: " + e.getMessage());
                }
            }
        }, "VxxSenderServer").start();
    }

    public void handleBluetoothSenderSocket(BluetoothSocket btSocket) {
        if (!sessionActive || sendQueue.isEmpty()) return;
        new Thread(() -> {
            try {
                handleSenderSocket(
                        btSocket.getInputStream(),
                        btSocket.getOutputStream(),
                        btSocket.getRemoteDevice() != null ? btSocket.getRemoteDevice().getName() : "Bluetooth Peer",
                        "Bluetooth",
                        () -> {
                            try { btSocket.close(); } catch (IOException ignored) {}
                        }
                );
            } catch (IOException e) {
                postError("Bluetooth sender stream failed: " + e.getMessage());
            }
        }, "VxxBtSender").start();
    }

    private void handleSenderSocket(InputStream rawIn, OutputStream rawOut, String remoteLabel, String transportLabel, Runnable closer) {
        try {
            DataInputStream in = new DataInputStream(rawIn);
            DataOutputStream out = new DataOutputStream(rawOut);

            // 1. Ephemeral ECDH P-256 + Connection Code HMAC authentication (QR & QR-less both use short code!)
            KeyPair senderKp = generateEcKeyPair();
            byte[] senderPub = senderKp.getPublic().getEncoded();
            byte[] nonce = new byte[16];
            secureRandom.nextBytes(nonce);

            out.writeInt(senderPub.length);
            out.write(senderPub);
            out.write(nonce);
            out.flush();

            int recPubLen = in.readInt();
            if (recPubLen <= 0 || recPubLen > 4096) {
                closer.run();
                return;
            }
            byte[] recPub = new byte[recPubLen];
            in.readFully(recPub);
            String peerName = in.readUTF();
            byte[] clientProof = new byte[32];
            in.readFully(clientProof);

            byte[] sessionKey = deriveSessionKey(senderKp, recPub, nonce, currentCode);
            byte[] expectedProof = computeHmac(sessionKey, "VXX_AUTH_CLIENT", nonce);
            if (!MessageDigest.isEqual(clientProof, expectedProof)) {
                out.writeUTF("REJECT_AUTH");
                out.flush();
                closer.run();
                return;
            }
            out.writeUTF("AUTH_OK");
            out.writeUTF(Build.MODEL != null ? Build.MODEL : "Vxx Sender");
            out.flush();

            mainHandler.post(() -> events.onPeerConnected(peerName + " (" + remoteLabel + ")", transportLabel));

            // 2. Build & send encrypted file manifest
            List<IncomingFileOffer> manifest = new ArrayList<>();
            for (FileItem item : sendQueue) {
                String hash = fileManager.computeSha256(item);
                manifest.add(new IncomingFileOffer(
                        item.getName(),
                        item.getSizeBytes(),
                        item.getMimeType(),
                        hash,
                        extractSubdirForTransfer(item)
                ));
            }
            writeEncryptedFrame(out, sessionKey, gson.toJson(manifest).getBytes(StandardCharsets.UTF_8));
            out.flush();

            // 3. Wait for receiver explicit consent decision
            byte[] decisionBytes = readEncryptedFrame(in, sessionKey);
            String decisionJson = new String(decisionBytes, StandardCharsets.UTF_8);
            Type listType = new TypeToken<List<Boolean>>() {}.getType();
            List<Boolean> acceptedFlags = gson.fromJson(decisionJson, listType);
            if (acceptedFlags == null) {
                closer.run();
                return;
            }

            int sentCount = 0;
            for (int i = 0; i < sendQueue.size(); i++) {
                if (cancelled) break;
                if (i >= acceptedFlags.size() || !Boolean.TRUE.equals(acceptedFlags.get(i))) {
                    continue;
                }
                FileItem item = sendQueue.get(i);
                long total = item.getSizeBytes();
                long startOffset = in.readLong(); // Cross-disconnect partial resume offset!
                if (startOffset < 0 || startOffset > total) {
                    throw new IOException("Invalid resume offset from peer: " + startOffset);
                }

                TransferService.startOrUpdate(context, "Sending " + item.getName(), "Encrypted " + transportLabel, 0);
                long sent = startOffset;
                long lastTickTime = System.currentTimeMillis();
                long lastTickBytes = sent;

                try (InputStream fileIn = fileManager.openInputStream(item)) {
                    if (fileIn == null) throw new IOException("Cannot open file " + item.getName());
                    skipFully(fileIn, sent);
                    byte[] buffer = new byte[CHUNK_SIZE];
                    int read;
                    while (!cancelled && (read = fileIn.read(buffer)) != -1) {
                        while (paused && !cancelled) {
                            long s = sent;
                            mainHandler.post(() -> events.onProgress(item.getName(), s, total, 0.0, true));
                            writeTypedEncryptedFrame(out, sessionKey, FRAME_KEEPALIVE, new byte[0]);
                            out.flush();
                            Thread.sleep(250);
                        }
                        if (cancelled) break;

                        byte[] slice = (read == buffer.length) ? buffer : java.util.Arrays.copyOf(buffer, read);
                        writeTypedEncryptedFrame(out, sessionKey, FRAME_DATA, slice);
                        sent += read;

                        long now = System.currentTimeMillis();
                        if (now - lastTickTime >= 250 || sent == total) {
                            double elapsedSec = Math.max(0.05, (now - lastTickTime) / 1000.0);
                            double mbps = ((sent - lastTickBytes) / (1024.0 * 1024.0)) / elapsedSec;
                            int pct = total > 0 ? (int) ((sent * 100L) / total) : 100;
                            long finalSent = sent;
                            mainHandler.post(() -> events.onProgress(item.getName(), finalSent, total, mbps, false));
                            TransferService.startOrUpdate(context, "Sending " + item.getName(),
                                    fileManager.formatSize(sent) + " / " + fileManager.formatSize(total), pct);
                            lastTickTime = now;
                            lastTickBytes = sent;
                        }
                    }

                    if (cancelled) {
                        writeTypedEncryptedFrame(out, sessionKey, FRAME_CANCEL, new byte[0]);
                        out.flush();
                        historyManager.addRecord(item.getName(), total, transportLabel, "Sent", peerName, "Cancelled", "Paused/cancelled at " + fileManager.formatSize(sent));
                        break;
                    } else {
                        writeTypedEncryptedFrame(out, sessionKey, FRAME_EOF, new byte[0]);
                        out.flush();
                    }
                }

                String ack = new String(readEncryptedFrame(in, sessionKey), StandardCharsets.UTF_8);
                boolean ok = "VERIFIED_OK".equals(ack) && !cancelled;
                historyManager.addRecord(
                        item.getName(),
                        total,
                        transportLabel,
                        "Sent",
                        peerName,
                        ok ? "Success" : (cancelled ? "Cancelled" : "Failed"),
                        ok ? "SHA-256 verified" : ack
                );
                if (ok) sentCount++;
            }

            if (cancelled) {
                TransferService.stop(context);
                postError("Transfer cancelled by user.");
            } else {
                String summary = "Sent " + sentCount + " encrypted file(s) to " + peerName;
                TransferService.notifyCompleted(context, "Vxx Share Transfer Complete", summary);
                mainHandler.post(() -> events.onTransferCompleted(summary));
            }
        } catch (Exception e) {
            TransferService.stop(context);
            postError("Sender error: " + e.getMessage());
        } finally {
            closer.run();
        }
    }

    public void connectAndReceiveTcp(TransferSessionInfo sessionInfo) {
        if (sessionInfo == null || !sessionInfo.isValid()) {
            postError(sessionInfo != null && sessionInfo.isExpired()
                    ? "Session QR/code has expired. Request a new transfer session."
                    : "Invalid transfer session details.");
            return;
        }
        this.cancelled = false;
        this.paused = false;
        new Thread(() -> {
            Socket socket = null;
            try {
                int targetPort = sessionInfo.port > 0 ? sessionInfo.port : DEFAULT_TRANSFER_PORT;
                IOException lastErr = null;
                for (int attempt = 0; attempt < 3; attempt++) {
                    Socket candidate = new Socket();
                    try {
                        candidate.connect(new InetSocketAddress(sessionInfo.ip, targetPort), 10000);
                        candidate.setSoTimeout(30000);
                        socket = candidate;
                        break;
                    } catch (IOException err) {
                        lastErr = err;
                        try { candidate.close(); } catch (IOException ignored) {}
                        if (attempt < 2) {
                            try { Thread.sleep(600); } catch (InterruptedException ignored) {}
                        }
                    }
                }
                if (socket == null) {
                    throw lastErr != null ? lastErr : new IOException("Unable to reach sender.");
                }
                final Socket connectedSocket = socket;
                handleReceiverStreams(
                        connectedSocket.getInputStream(),
                        connectedSocket.getOutputStream(),
                        sessionInfo.code,
                        "Local Wi-Fi / Wi-Fi Direct",
                        () -> {
                            try { connectedSocket.close(); } catch (IOException ignored) {}
                        }
                );
            } catch (Exception e) {
                postError("Connection failed: " + e.getMessage());
                if (socket != null) {
                    try { socket.close(); } catch (IOException ignored) {}
                }
            }
        }, "VxxReceiverTcp").start();
    }

    public void connectAndReceiveBluetooth(BluetoothSocket btSocket, String pairingCode) {
        this.cancelled = false;
        this.paused = false;
        new Thread(() -> {
            try {
                handleReceiverStreams(
                        btSocket.getInputStream(),
                        btSocket.getOutputStream(),
                        pairingCode,
                        "Bluetooth",
                        () -> {
                            try { btSocket.close(); } catch (IOException ignored) {}
                        }
                );
            } catch (Exception e) {
                postError("Bluetooth receive failed: " + e.getMessage());
            }
        }, "VxxReceiverBt").start();
    }

    private void handleReceiverStreams(InputStream rawIn, OutputStream rawOut, String code, String transportLabel, Runnable closer) {
        try {
            DataInputStream in = new DataInputStream(rawIn);
            DataOutputStream out = new DataOutputStream(rawOut);

            int senderPubLen = in.readInt();
            if (senderPubLen <= 0 || senderPubLen > 4096) {
                postError("Invalid peer handshake.");
                closer.run();
                return;
            }
            byte[] senderPub = new byte[senderPubLen];
            in.readFully(senderPub);
            byte[] nonce = new byte[16];
            in.readFully(nonce);

            KeyPair recKp = generateEcKeyPair();
            byte[] recPub = recKp.getPublic().getEncoded();
            String cleanCode = code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
            byte[] sessionKey = deriveSessionKey(recKp, senderPub, nonce, cleanCode);
            byte[] proof = computeHmac(sessionKey, "VXX_AUTH_CLIENT", nonce);

            String myName = Build.MODEL != null ? Build.MODEL : "Vxx Receiver";
            out.writeInt(recPub.length);
            out.write(recPub);
            out.writeUTF(myName);
            out.write(proof);
            out.flush();

            String authResp = in.readUTF();
            if (!"AUTH_OK".equals(authResp)) {
                postError("Invalid connection code. Session rejected.");
                closer.run();
                return;
            }
            String senderName = in.readUTF();
            mainHandler.post(() -> events.onPeerConnected(senderName, transportLabel));

            byte[] manifestBytes = readEncryptedFrame(in, sessionKey);
            Type listType = new TypeToken<List<IncomingFileOffer>>() {}.getType();
            List<IncomingFileOffer> offers = gson.fromJson(new String(manifestBytes, StandardCharsets.UTF_8), listType);
            if (offers == null || offers.isEmpty()) {
                postError("Sender offered no files.");
                closer.run();
                return;
            }

            // Mandatory zero-trust confirmation on UI thread (120s timeout prevents stalled threads)
            CountDownLatch latch = new CountDownLatch(1);
            AtomicBoolean rejectedAll = new AtomicBoolean(false);
            mainHandler.post(() -> events.onIncomingConsentRequested(senderName, transportLabel, offers, new ConsentCallback() {
                @Override
                public void onAcceptSelected(List<IncomingFileOffer> selected) {
                    latch.countDown();
                }

                @Override
                public void onRejectAll() {
                    rejectedAll.set(true);
                    latch.countDown();
                }
            }));
            boolean answered = latch.await(120, java.util.concurrent.TimeUnit.SECONDS);
            if (!answered) {
                rejectedAll.set(true);
            }

            List<Boolean> acceptedFlags = new ArrayList<>();
            for (IncomingFileOffer offer : offers) {
                acceptedFlags.add(!rejectedAll.get() && offer.accepted);
            }
            writeEncryptedFrame(out, sessionKey, gson.toJson(acceptedFlags).getBytes(StandardCharsets.UTF_8));
            out.flush();

            if (rejectedAll.get()) {
                postError(answered ? "Incoming transfer rejected." : "Incoming transfer timed out waiting for confirmation.");
                closer.run();
                return;
            }

            File partDir = new File(fileManager.getDefaultReceivedDir(), ".vxxpart");
            if (!partDir.exists()) partDir.mkdirs();

            int receivedCount = 0;
            for (int i = 0; i < offers.size(); i++) {
                if (cancelled) break;
                IncomingFileOffer offer = offers.get(i);
                if (!Boolean.TRUE.equals(acceptedFlags.get(i))) continue;

                File partFile = resolvePartFile(partDir, offer.name, offer.sha256);
                long existingLen = partFile.exists() ? partFile.length() : 0L;
                long resumeOffset = (existingLen > 0 && existingLen <= offer.size) ? existingLen : 0L;
                if (resumeOffset == 0L && partFile.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    partFile.delete();
                }

                out.writeLong(resumeOffset);
                out.flush();

                MessageDigest md = MessageDigest.getInstance("SHA-256");
                long received = 0L;
                if (resumeOffset > 0L) {
                    received = hashExistingFilePrefix(partFile, md);
                }

                long lastTickTime = System.currentTimeMillis();
                long lastTickBytes = received;
                TransferService.startOrUpdate(context, "Receiving " + offer.name,
                        resumeOffset > 0 ? ("Resuming at " + fileManager.formatSize(resumeOffset)) : ("Encrypted " + transportLabel),
                        offer.size > 0 ? (int) ((received * 100L) / offer.size) : 0);

                boolean remoteCancelled = false;
                try (OutputStream partOut = new FileOutputStream(partFile, resumeOffset > 0)) {
                    while (!cancelled) {
                        while (paused && !cancelled) {
                            long r = received;
                            mainHandler.post(() -> events.onProgress(offer.name, r, offer.size, 0.0, true));
                            Thread.sleep(200);
                        }
                        byte[] typedFrame = readEncryptedFrame(in, sessionKey);
                        if (typedFrame.length == 0) {
                            break;
                        }
                        byte type = typedFrame[0];
                        if (type == FRAME_EOF) {
                            break;
                        } else if (type == FRAME_KEEPALIVE) {
                            continue;
                        } else if (type == FRAME_CANCEL) {
                            remoteCancelled = true;
                            break;
                        } else if (type == FRAME_DATA) {
                            int payloadLen = typedFrame.length - 1;
                            partOut.write(typedFrame, 1, payloadLen);
                            md.update(typedFrame, 1, payloadLen);
                            received += payloadLen;

                            long now = System.currentTimeMillis();
                            if (now - lastTickTime >= 250 || received == offer.size) {
                                double elapsedSec = Math.max(0.05, (now - lastTickTime) / 1000.0);
                                double mbps = ((received - lastTickBytes) / (1024.0 * 1024.0)) / elapsedSec;
                                int pct = offer.size > 0 ? (int) ((received * 100L) / offer.size) : 100;
                                long finalRec = received;
                                mainHandler.post(() -> events.onProgress(offer.name, finalRec, offer.size, mbps, false));
                                TransferService.startOrUpdate(context, "Receiving " + offer.name,
                                        fileManager.formatSize(received) + " / " + fileManager.formatSize(offer.size), pct);
                                lastTickTime = now;
                                lastTickBytes = received;
                            }
                        }
                    }
                    partOut.flush();
                }

                if (cancelled || remoteCancelled) {
                    historyManager.addRecord(offer.name, offer.size, transportLabel, "Received", senderName,
                            "Cancelled", "Partial saved for resume (" + fileManager.formatSize(received) + ")");
                    break;
                }

                String actualHash = bytesToHex(md.digest());
                boolean valid = (offer.sha256 == null || offer.sha256.isEmpty() || offer.sha256.equalsIgnoreCase(actualHash));
                mainHandler.post(() -> events.onFileIntegrityVerified(offer.name, valid));

                String savedLocation = "Saved";
                if (valid) {
                    String[] savedOut = new String[1];
                    copyFileToDestination(partFile, offer.relativePath, offer.name, offer.mimeType, savedOut);
                    if (savedOut[0] != null) savedLocation = savedOut[0];
                    //noinspection ResultOfMethodCallIgnored
                    partFile.delete();
                } else {
                    // Corrupt partial data — clear so next attempt starts fresh
                    //noinspection ResultOfMethodCallIgnored
                    partFile.delete();
                }

                writeEncryptedFrame(out, sessionKey, (valid ? "VERIFIED_OK" : "CHECKSUM_MISMATCH").getBytes(StandardCharsets.UTF_8));
                out.flush();

                historyManager.addRecord(
                        offer.name,
                        offer.size,
                        transportLabel,
                        "Received",
                        senderName,
                        valid ? "Success" : "Failed",
                        savedLocation
                );
                if (valid) receivedCount++;
            }

            if (cancelled) {
                TransferService.stop(context);
                postError("Receive cancelled (partial progress saved for resume).");
            } else {
                String summary = "Received " + receivedCount + " file(s) from " + senderName + " (SHA-256 verified)";
                TransferService.notifyCompleted(context, "Files Received", summary);
                mainHandler.post(() -> events.onTransferCompleted(summary));
            }
        } catch (Exception e) {
            TransferService.stop(context);
            postError("Receive error: " + e.getMessage());
        } finally {
            closer.run();
        }
    }

    private File resolvePartFile(File partDir, String fileName, String sha256) {
        String safe = FileManager.sanitizeFileName(fileName);
        String suffix = (sha256 != null && sha256.length() >= 12) ? sha256.substring(0, 12) : "noprefix";
        return new File(partDir, safe + "." + suffix + ".part");
    }

    private long hashExistingFilePrefix(File partFile, MessageDigest md) throws Exception {
        long total = 0;
        byte[] buf = new byte[CHUNK_SIZE];
        try (InputStream in = new FileInputStream(partFile)) {
            int read;
            while ((read = in.read(buf)) != -1) {
                md.update(buf, 0, read);
                total += read;
            }
        }
        return total;
    }

    private void copyFileToDestination(File src, String relativeSubdir, String name, String mimeType, String[] outLocation) throws Exception {
        byte[] buf = new byte[CHUNK_SIZE];
        try (InputStream in = new FileInputStream(src);
             OutputStream out = fileManager.openReceivedOutputStream(relativeSubdir, name, mimeType, outLocation)) {
            int read;
            while ((read = in.read(buf)) != -1) {
                out.write(buf, 0, read);
            }
            out.flush();
        }
    }

    private static String extractSubdirForTransfer(FileItem item) {
        if (item == null) return "";
        String rel = item.getRelativePath();
        if (rel == null || !rel.contains("/")) return "";
        String normalized = rel.replace('\\', '/');
        int lastSlash = normalized.lastIndexOf('/');
        String dir = lastSlash > 0 ? normalized.substring(0, lastSlash) : "";
        if ("Transfer Queue".equalsIgnoreCase(dir)
                || "Picked".equalsIgnoreCase(dir)
                || "Storage".equalsIgnoreCase(dir)) {
            return "";
        }
        return dir;
    }

    public void runSenderSessionForTest(InputStream rawIn, OutputStream rawOut, List<FileItem> files, String pairingCode) {
        this.sendQueue = new ArrayList<>(files);
        this.currentCode = pairingCode;
        this.cancelled = false;
        this.paused = false;
        handleSenderSocket(rawIn, rawOut, "TestPeer", "LoopbackTCP", () -> {});
    }

    public void runReceiverSessionForTest(InputStream rawIn, OutputStream rawOut, String pairingCode) {
        this.cancelled = false;
        this.paused = false;
        handleReceiverStreams(rawIn, rawOut, pairingCode, "LoopbackTCP", () -> {});
    }

    public void discoverLocalWifiPeers() {
        if (nsdManager == null) return;
        stopNsdDiscovery();
        localWifiPeers.clear();
        nsdDiscListener = new NsdManager.DiscoveryListener() {
            @Override public void onStartDiscoveryFailed(String serviceType, int errorCode) {}
            @Override public void onStopDiscoveryFailed(String serviceType, int errorCode) {}
            @Override public void onDiscoveryStarted(String regType) {}
            @Override public void onDiscoveryStopped(String serviceType) {}

            @Override
            public void onServiceFound(NsdServiceInfo service) {
                if (!service.getServiceType().contains("_vxxshare")) return;
                nsdManager.resolveService(service, new NsdManager.ResolveListener() {
                    @Override public void onResolveFailed(NsdServiceInfo serviceInfo, int errorCode) {}

                    @Override
                    public void onServiceResolved(NsdServiceInfo resolved) {
                        InetAddress host = resolved.getHost();
                        if (host == null) return;
                        PeerDevice peer = new PeerDevice(
                                resolved.getServiceName(),
                                resolved.getServiceName(),
                                host.getHostAddress(),
                                resolved.getPort(),
                                PeerDevice.Transport.LOCAL_WIFI,
                                "Local Wi-Fi • Ready"
                        );
                        localWifiPeers.add(peer);
                        mainHandler.post(() -> events.onLocalPeersDiscovered(new ArrayList<>(localWifiPeers)));
                    }
                });
            }

            @Override public void onServiceLost(NsdServiceInfo service) {}
        };
        try {
            nsdManager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, nsdDiscListener);
        } catch (Exception ignored) {}
    }

    private void registerNsdService(String serviceName, int port) {
        if (nsdManager == null) return;
        unregisterNsdService();
        NsdServiceInfo info = new NsdServiceInfo();
        info.setServiceName(serviceName);
        info.setServiceType(SERVICE_TYPE);
        info.setPort(port);
        nsdRegListener = new NsdManager.RegistrationListener() {
            @Override public void onServiceRegistered(NsdServiceInfo nsdServiceInfo) {}
            @Override public void onRegistrationFailed(NsdServiceInfo serviceInfo, int errorCode) {}
            @Override public void onServiceUnregistered(NsdServiceInfo arg0) {}
            @Override public void onUnregistrationFailed(NsdServiceInfo serviceInfo, int errorCode) {}
        };
        try {
            nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, nsdRegListener);
        } catch (Exception ignored) {}
    }

    private void unregisterNsdService() {
        if (nsdManager != null && nsdRegListener != null) {
            try { nsdManager.unregisterService(nsdRegListener); } catch (Exception ignored) {}
            nsdRegListener = null;
        }
    }

    public void stopNsdDiscovery() {
        if (nsdManager != null && nsdDiscListener != null) {
            try { nsdManager.stopServiceDiscovery(nsdDiscListener); } catch (Exception ignored) {}
            nsdDiscListener = null;
        }
    }

    public void stopSession() {
        sessionActive = false;
        unregisterNsdService();
        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }
        } catch (IOException ignored) {}
        mainHandler.post(events::onSessionStopped);
    }

    // Cryptographic helpers (ECDH P-256 + AES-256-GCM)
    public static KeyPair generateEcKeyPair() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        return kpg.generateKeyPair();
    }

    public static byte[] deriveSessionKey(KeyPair localKp, byte[] peerPubEncoded, byte[] nonce, String code) throws Exception {
        PublicKey peerPub = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(peerPubEncoded));
        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(localKp.getPrivate());
        ka.doPhase(peerPub, true);
        byte[] sharedSecret = ka.generateSecret();

        // RFC 5869 HKDF-SHA256 Extract & Expand bound to nonce salt and normalized pairing code info
        Mac extractMac = Mac.getInstance("HmacSHA256");
        extractMac.init(new SecretKeySpec(nonce, "HmacSHA256"));
        byte[] prk = extractMac.doFinal(sharedSecret);

        String cleanCode = code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
        byte[] info = ("VXX_SHARE_E2EE_V1:" + cleanCode).getBytes(StandardCharsets.UTF_8);
        Mac expandMac = Mac.getInstance("HmacSHA256");
        expandMac.init(new SecretKeySpec(prk, "HmacSHA256"));
        expandMac.update(info);
        expandMac.update((byte) 0x01);
        return expandMac.doFinal();
    }

    public static byte[] computeHmac(byte[] key, String label, byte[] nonce) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        mac.update(label.getBytes(StandardCharsets.UTF_8));
        mac.update(nonce);
        return mac.doFinal();
    }

    private void writeTypedEncryptedFrame(DataOutputStream out, byte[] key, byte frameType, byte[] payload) throws Exception {
        byte[] combined = new byte[1 + payload.length];
        combined[0] = frameType;
        if (payload.length > 0) {
            System.arraycopy(payload, 0, combined, 1, payload.length);
        }
        writeEncryptedFrame(out, key, combined);
    }

    private void writeEncryptedFrame(DataOutputStream out, byte[] key, byte[] plaintext) throws Exception {
        byte[] iv = new byte[12];
        secureRandom.nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(GCM_TAG_BITS, iv));
        byte[] ciphertext = cipher.doFinal(plaintext);
        out.write(iv);
        out.writeInt(ciphertext.length);
        out.write(ciphertext);
    }

    private byte[] readEncryptedFrame(DataInputStream in, byte[] key) throws Exception {
        byte[] iv = new byte[12];
        in.readFully(iv);
        int len = in.readInt();
        if (len < 0 || len > 16 * 1024 * 1024) {
            throw new EOFException("Invalid encrypted frame size: " + len);
        }
        byte[] ciphertext = new byte[len];
        in.readFully(ciphertext);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(GCM_TAG_BITS, iv));
        return cipher.doFinal(ciphertext);
    }

    private static void skipFully(InputStream in, long bytesToSkip) throws IOException {
        long remaining = bytesToSkip;
        while (remaining > 0) {
            long skipped = in.skip(remaining);
            if (skipped <= 0) {
                if (in.read() == -1) break;
                remaining--;
            } else {
                remaining -= skipped;
            }
        }
    }

    private void postError(String message) {
        mainHandler.post(() -> events.onTransferError(message));
    }

    private String generateConnectionCode() {
        String chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        StringBuilder sb = new StringBuilder("VXX-");
        for (int i = 0; i < 6; i++) {
            sb.append(chars.charAt(secureRandom.nextInt(chars.length())));
        }
        return sb.toString();
    }

    private static Bitmap generateQrBitmap(String content, int sizePx) {
        try {
            BitMatrix matrix = new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx);
            Bitmap bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.RGB_565);
            for (int x = 0; x < sizePx; x++) {
                for (int y = 0; y < sizePx; y++) {
                    bmp.setPixel(x, y, matrix.get(x, y) ? Color.BLACK : Color.WHITE);
                }
            }
            return bmp;
        } catch (Exception e) {
            return null;
        }
    }

    public static int scoreNetworkInterface(String ifName, Inet4Address addr) {
        String name = ifName == null ? "" : ifName.toLowerCase(Locale.ROOT);
        if (name.contains("tun") || name.contains("tap") || name.contains("ppp")
                || name.contains("rmnet") || name.contains("ccmni") || name.contains("pdp")
                || name.contains("wg") || name.contains("dummy")) {
            return -1;
        }
        if (name.startsWith("p2p") || addr.getHostAddress().startsWith("192.168.49.")) {
            return 5;
        }
        if (!addr.isSiteLocalAddress()) {
            return -1;
        }
        if (name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("swlan")) {
            return 4;
        }
        if (name.startsWith("eth")) {
            return 3;
        }
        return 2;
    }

    public static String getBestLocalIpAddress() {
        String bestIp = null;
        int bestScore = -1;
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            for (NetworkInterface nif : Collections.list(interfaces)) {
                if (!nif.isUp() || nif.isLoopback()) continue;
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        int score = scoreNetworkInterface(nif.getName(), (Inet4Address) addr);
                        if (score > bestScore) {
                            bestScore = score;
                            bestIp = addr.getHostAddress();
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        return bestIp != null ? bestIp : "192.168.49.1";
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
