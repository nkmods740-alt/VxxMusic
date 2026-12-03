package com.example.manager;

import android.content.Context;
import android.os.Build;

import com.example.model.FileItem;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Safely packages permitted folder subsets into streaming temporary ZIP archives on disk
 * without loading entire folders into RAM, preventing path traversal and symlink escapes.
 */
public class ZipArchiver {

    public static final long TELEGRAM_MAX_ZIP_BYTES = 50L * 1024L * 1024L;
    private static final int STREAM_BUFFER = 65536;

    public interface StreamProvider {
        InputStream open(FileItem item) throws Exception;
    }

    public static class ArchiveResult {
        public final File zipFile;
        public final int packagedCount;
        public final int skippedCount;

        public ArchiveResult(File zipFile, int packagedCount, int skippedCount) {
            this.zipFile = zipFile;
            this.packagedCount = packagedCount;
            this.skippedCount = skippedCount;
        }
    }

    public static ArchiveResult createSafeFolderArchive(
            Context context,
            FileManager fileManager,
            String folderDisplayName,
            String folderRootId,
            List<FileItem> items,
            int partIndex,
            int totalParts,
            AtomicBoolean cancelFlag
    ) throws Exception {
        File tempDir = new File(context.getCacheDir(), "vxx_temp_zips");
        if (!tempDir.exists() && !tempDir.mkdirs()) {
            throw new IOException("Cannot create temporary ZIP cache directory.");
        }
        String baseName = sanitizeArchiveBaseName(folderDisplayName);
        String suffix = totalParts > 1 ? ("_part" + partIndex + "of" + totalParts) : "";
        File outZip = new File(tempDir, baseName + suffix + "_" + System.currentTimeMillis() + ".zip");

        File canonicalAllowedRoot = null;
        if (folderRootId != null && folderRootId.startsWith("/")) {
            File rootFile = new File(folderRootId);
            if (rootFile.exists() && rootFile.isDirectory()) {
                if (isSymlink(rootFile)) {
                    throw new SecurityException("Refusing symbolic-link folder root.");
                }
                canonicalAllowedRoot = rootFile.getCanonicalFile();
            }
        }

        return writeArchiveToFile(
                outZip,
                folderDisplayName,
                canonicalAllowedRoot,
                items,
                fileManager::openInputStream,
                cancelFlag
        );
    }

    public static ArchiveResult writeArchiveToFile(
            File outZip,
            String folderRelPrefix,
            File canonicalAllowedRoot,
            List<FileItem> items,
            StreamProvider streamProvider,
            AtomicBoolean cancelFlag
    ) throws Exception {
        int packaged = 0;
        int skipped = 0;
        Set<String> seenEntries = new HashSet<>();
        String normalizedPrefix = normalizeSlashes(folderRelPrefix);

        boolean completed = false;
        try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(outZip)))) {
            zos.setLevel(6);
            byte[] buffer = new byte[STREAM_BUFFER];

            for (FileItem item : items) {
                if (cancelFlag != null && cancelFlag.get()) {
                    throw new IOException("Archive packaging cancelled.");
                }
                if (item == null || item.isDirectory()) continue;
                if (hasHiddenSegment(item.getRelativePath()) || item.getName().startsWith(".")) {
                    skipped++;
                    continue;
                }

                // Enforce local filesystem boundary & block symlinks
                String pathOrUri = item.getPathOrUri();
                if (pathOrUri != null && pathOrUri.startsWith("/")) {
                    File local = new File(pathOrUri);
                    if (!local.exists() || !local.isFile() || isSymlink(local)) {
                        skipped++;
                        continue;
                    }
                    if (canonicalAllowedRoot != null) {
                        String canonFile = local.getCanonicalPath();
                        String canonRoot = canonicalAllowedRoot.getCanonicalPath();
                        if (!canonFile.startsWith(canonRoot + File.separator)) {
                            skipped++;
                            continue;
                        }
                    }
                }

                String entryPath = buildSafeEntryPath(normalizedPrefix, item.getRelativePath(), item.getName());
                if (entryPath == null) {
                    skipped++;
                    continue;
                }
                while (seenEntries.contains(entryPath)) {
                    entryPath = deduplicateEntryPath(entryPath);
                }
                seenEntries.add(entryPath);

                try (InputStream rawIn = streamProvider.open(item)) {
                    if (rawIn == null) {
                        skipped++;
                        continue;
                    }
                    BufferedInputStream in = new BufferedInputStream(rawIn, STREAM_BUFFER);
                    ZipEntry entry = new ZipEntry(entryPath);
                    if (item.getLastModified() > 0) {
                        entry.setTime(item.getLastModified());
                    }
                    zos.putNextEntry(entry);
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        if (cancelFlag != null && cancelFlag.get()) {
                            throw new IOException("Archive packaging cancelled.");
                        }
                        zos.write(buffer, 0, read);
                    }
                    zos.closeEntry();
                    packaged++;
                } catch (IOException e) {
                    if (cancelFlag != null && cancelFlag.get()) {
                        throw e;
                    }
                    skipped++;
                }
            }
            zos.finish();
            if (packaged == 0) {
                throw new IOException("No permitted readable files found to archive.");
            }
            if (outZip.length() > TELEGRAM_MAX_ZIP_BYTES) {
                throw new IOException("Packaged archive (" + (outZip.length() / (1024 * 1024))
                        + " MB) exceeds the 50 MB Telegram upload limit.");
            }
            completed = true;
            return new ArchiveResult(outZip, packaged, skipped);
        } finally {
            if (!completed) {
                deleteQuietly(outZip);
            }
        }
    }

    public static String buildSafeEntryPath(String folderRelPrefix, String itemRelPath, String fallbackName) {
        String rel = normalizeSlashes(itemRelPath);
        if (!folderRelPrefix.isEmpty()) {
            if (rel.startsWith(folderRelPrefix + "/")) {
                rel = rel.substring(folderRelPrefix.length() + 1);
            } else if (rel.equals(folderRelPrefix)) {
                rel = fallbackName != null ? fallbackName : "file";
            } else {
                // Reject items outside the target folder prefix if relativePath is present
                if (!rel.isEmpty() && rel.contains("/")) {
                    return null;
                }
                rel = fallbackName != null ? fallbackName : rel;
            }
        }
        return sanitizeZipEntryRelativePath(rel);
    }

    public static String sanitizeZipEntryRelativePath(String rawPath) {
        if (rawPath == null) return null;
        String cleaned = rawPath.replace('\\', '/').replace("\0", "");
        String[] segments = cleaned.split("/");
        StringBuilder out = new StringBuilder();
        for (String seg : segments) {
            if (seg.isEmpty() || seg.equals(".") || seg.equals("..")) {
                if (seg.equals("..")) return null;
                continue;
            }
            if (seg.startsWith(".")) return null;
            String safeSeg = FileManager.sanitizeFileName(seg);
            if (out.length() > 0) out.append('/');
            out.append(safeSeg);
        }
        return out.length() == 0 ? null : out.toString();
    }

    private static boolean hasHiddenSegment(String relPath) {
        if (relPath == null) return false;
        for (String seg : relPath.replace('\\', '/').split("/")) {
            if (seg.startsWith(".") && !seg.isEmpty()) return true;
        }
        return false;
    }

    private static String normalizeSlashes(String s) {
        if (s == null) return "";
        String t = s.replace('\\', '/');
        while (t.startsWith("/")) t = t.substring(1);
        while (t.endsWith("/")) t = t.substring(0, t.length() - 1);
        return t;
    }

    private static String sanitizeArchiveBaseName(String folderName) {
        if (folderName == null || folderName.trim().isEmpty()) return "vxx_folder";
        String tail = folderName.replace('\\', '/');
        int idx = tail.lastIndexOf('/');
        if (idx >= 0) tail = tail.substring(idx + 1);
        return FileManager.sanitizeFileName(tail.trim());
    }

    private static String deduplicateEntryPath(String path) {
        int slash = path.lastIndexOf('/');
        String dir = slash >= 0 ? path.substring(0, slash + 1) : "";
        String name = slash >= 0 ? path.substring(slash + 1) : path;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        return dir + base + "_dup" + ext;
    }

    private static boolean isSymlink(File file) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                if (Files.isSymbolicLink(file.toPath())) return true;
            } catch (Exception ignored) {}
        }
        try {
            File parent = file.getParentFile();
            File canonParent = parent != null ? parent.getCanonicalFile() : null;
            File expected = canonParent != null ? new File(canonParent, file.getName()) : file;
            return !expected.getCanonicalFile().equals(expected.getAbsoluteFile())
                    && !expected.getCanonicalPath().equals(file.getCanonicalPath());
        } catch (IOException e) {
            return true;
        }
    }

    public static int cleanupStaleTempZips(Context context, long maxAgeMs) {
        if (context == null) return 0;
        File tempDir = new File(context.getCacheDir(), "vxx_temp_zips");
        if (!tempDir.exists() || !tempDir.isDirectory()) return 0;
        File[] files = tempDir.listFiles();
        if (files == null) return 0;
        long cutoff = System.currentTimeMillis() - Math.max(0L, maxAgeMs);
        int deleted = 0;
        for (File f : files) {
            if (f != null && f.isFile() && f.lastModified() < cutoff) {
                if (f.delete()) deleted++;
            }
        }
        return deleted;
    }

    public static void deleteQuietly(File file) {
        if (file != null && file.exists()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }
}
