package com.example.manager;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.os.StatFs;
import android.provider.OpenableColumns;
import android.text.format.Formatter;
import android.webkit.MimeTypeMap;

import androidx.core.content.FileProvider;
import androidx.documentfile.provider.DocumentFile;

import com.example.model.FileItem;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Type;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class FileManager {

    public enum SortOrder {
        NAME_ASC, NAME_DESC, SIZE_DESC, SIZE_ASC, DATE_DESC, DATE_ASC
    }

    public static class StorageStats {
        public final long totalBytes;
        public final long availableBytes;
        public final long usedBytes;

        public StorageStats(long totalBytes, long availableBytes) {
            this.totalBytes = totalBytes;
            this.availableBytes = availableBytes;
            this.usedBytes = Math.max(0L, totalBytes - availableBytes);
        }

        public int getUsedPercent() {
            if (totalBytes <= 0) return 0;
            return (int) Math.min(100L, Math.round((usedBytes * 100.0) / totalBytes));
        }
    }

    private static final String KEY_DOWNLOAD_TREE_URI = "download_tree_uri";
    private static final String KEY_IMPORTED_URIS = "imported_file_uris";
    private static final int MAX_SCAN_DEPTH = 4;
    private static final int MAX_INDEXED_ITEMS = 2000;

    private final Context context;
    private final SharedPreferences prefs;
    private final PermissionManager permissionManager;
    private final Gson gson = new Gson();
    private final List<String> lastInaccessibleSafGrants = new ArrayList<>();
    private File sharedStorageRootOverride;
    private boolean lastSharedStorageDenied = false;

    public FileManager(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences(ThemeManager.PREFS_NAME, Context.MODE_PRIVATE);
        this.permissionManager = new PermissionManager(this.context);
        ensureDefaultAppDirectories();
    }

    public void setSharedStorageRootForTest(File rootDir) {
        this.sharedStorageRootOverride = rootDir;
    }

    public File getSharedStorageRoot() {
        return sharedStorageRootOverride != null
                ? sharedStorageRootOverride
                : Environment.getExternalStorageDirectory();
    }

    public boolean hasSharedStorageAccess() {
        return permissionManager.hasDirectSharedStorageAccess();
    }

    public boolean wasLastSharedStorageDenied() {
        return lastSharedStorageDenied;
    }

    public List<String> getInaccessibleSafGrants() {
        return new ArrayList<>(lastInaccessibleSafGrants);
    }

    public void ensureDefaultAppDirectories() {
        File base = getAppRootDir();
        new File(base, "Received").mkdirs();
        new File(base, "Downloads").mkdirs();
        new File(base, "Documents").mkdirs();
        new File(base, "Sent").mkdirs();
    }

    public File getAppRootDir() {
        File ext = context.getExternalFilesDir(null);
        File root = new File(ext != null ? ext : context.getFilesDir(), "VxxShare");
        if (!root.exists()) {
            root.mkdirs();
        }
        return root;
    }

    public File getDefaultReceivedDir() {
        File dir = new File(getAppRootDir(), "Received");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public void setDownloadTreeUri(Uri treeUri) {
        if (treeUri == null) {
            prefs.edit().remove(KEY_DOWNLOAD_TREE_URI).apply();
        } else {
            prefs.edit().putString(KEY_DOWNLOAD_TREE_URI, treeUri.toString()).apply();
        }
    }

    public Uri getDownloadTreeUri() {
        String raw = prefs.getString(KEY_DOWNLOAD_TREE_URI, null);
        return raw == null ? null : Uri.parse(raw);
    }

    public String getDownloadLocationDisplay() {
        Uri treeUri = getDownloadTreeUri();
        if (treeUri != null) {
            DocumentFile doc = DocumentFile.fromTreeUri(context, treeUri);
            if (doc != null && doc.exists() && doc.getName() != null) {
                return "SAF Folder: " + doc.getName();
            }
        }
        return getDefaultReceivedDir().getAbsolutePath();
    }

    public StorageStats getStorageStats() {
        File shared = getSharedStorageRoot();
        File path = (shared != null && shared.exists()) ? shared : Environment.getDataDirectory();
        StatFs stat = new StatFs(path.getPath());
        long blockSize = stat.getBlockSizeLong();
        long totalBlocks = stat.getBlockCountLong();
        long availBlocks = stat.getAvailableBlocksLong();
        return new StorageStats(totalBlocks * blockSize, availBlocks * blockSize);
    }

    public String formatSize(long bytes) {
        return Formatter.formatShortFileSize(context, Math.max(0L, bytes));
    }

    public void addImportedUri(Uri uri) {
        if (uri == null) return;
        Set<String> set = new LinkedHashSet<>(getImportedUriStrings());
        set.add(uri.toString());
        prefs.edit().putString(KEY_IMPORTED_URIS, gson.toJson(new ArrayList<>(set))).apply();
    }

    private List<String> getImportedUriStrings() {
        String raw = prefs.getString(KEY_IMPORTED_URIS, "[]");
        Type type = new TypeToken<List<String>>() {}.getType();
        List<String> list = gson.fromJson(raw, type);
        return list == null ? new ArrayList<>() : list;
    }

    public static boolean isProtectedOrPrivateDirectory(File rootDir, File candidate) {
        if (candidate == null) return true;
        String name = candidate.getName();
        if (name == null || name.isEmpty() || name.startsWith(".")) {
            return true;
        }
        String normPath = candidate.getAbsolutePath().replace('\\', '/').toLowerCase(Locale.ROOT);
        if (normPath.equals("/proc") || normPath.startsWith("/proc/")
                || normPath.equals("/sys") || normPath.startsWith("/sys/")
                || normPath.equals("/system") || normPath.startsWith("/system/")
                || normPath.equals("/vendor") || normPath.startsWith("/vendor/")
                || normPath.equals("/dev") || normPath.startsWith("/dev/")
                || normPath.startsWith("/data/data/") || normPath.startsWith("/data/user/")) {
            return true;
        }
        if (rootDir != null) {
            String rootNorm = rootDir.getAbsolutePath().replace('\\', '/').toLowerCase(Locale.ROOT);
            if (!rootNorm.endsWith("/")) rootNorm = rootNorm + "/";
            if (normPath.startsWith(rootNorm)) {
                String rel = normPath.substring(rootNorm.length());
                if (rel.equals("android/data") || rel.startsWith("android/data/")
                        || rel.equals("android/obb") || rel.startsWith("android/obb/")
                        || rel.equals("android/sandbox") || rel.startsWith("android/sandbox/")
                        || rel.equals(".android_secure") || rel.startsWith(".android_secure/")) {
                    return true;
                }
            }
        }
        return normPath.contains("/android/data/") || normPath.endsWith("/android/data")
                || normPath.contains("/android/obb/") || normPath.endsWith("/android/obb")
                || normPath.contains("/android/sandbox/") || normPath.endsWith("/android/sandbox");
    }

    private static boolean isSameOrDescendant(File ancestor, File target) {
        if (ancestor == null || target == null) return false;
        try {
            String a = ancestor.getCanonicalPath();
            String t = target.getCanonicalPath();
            return t.equals(a) || t.startsWith(a + File.separator);
        } catch (Exception e) {
            String a = ancestor.getAbsolutePath();
            String t = target.getAbsolutePath();
            return t.equals(a) || t.startsWith(a + File.separator);
        }
    }

    public List<FileItem> loadFiles(FileItem.Category category, Uri activeFolderUri) {
        List<FileItem> collected = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        File sharedRoot = getSharedStorageRoot();
        File appRoot = getAppRootDir();
        lastInaccessibleSafGrants.clear();

        if (activeFolderUri != null) {
            if ("file".equals(activeFolderUri.getScheme()) && activeFolderUri.getPath() != null) {
                File dir = new File(activeFolderUri.getPath());
                boolean inAppRoot = isSameOrDescendant(appRoot, dir);
                if (!inAppRoot) {
                    if (!hasSharedStorageAccess()) {
                        lastSharedStorageDenied = true;
                        return collected;
                    }
                    if (isProtectedOrPrivateDirectory(sharedRoot, dir)) {
                        return collected;
                    }
                }
                lastSharedStorageDenied = false;
                String label = inAppRoot ? "VxxShare" : "Internal Storage";
                listLocalDirectory(dir, collected, seenIds, false, 0, label, dir.getName(), dir.getAbsolutePath(),
                        inAppRoot ? null : sharedRoot);
            } else {
                try {
                    DocumentFile docDir = DocumentFile.fromTreeUri(context, activeFolderUri);
                    if (docDir != null && docDir.exists() && docDir.isDirectory()) {
                        listDocumentDirectory(docDir, collected, seenIds, false, 0,
                                docDir.getName() != null ? docDir.getName() : "SAF Folder",
                                docDir.getName() != null ? docDir.getName() : "SAF Folder",
                                docDir.getUri().toString());
                    } else {
                        lastInaccessibleSafGrants.add(activeFolderUri.toString());
                    }
                } catch (Exception e) {
                    lastInaccessibleSafGrants.add(activeFolderUri.toString());
                }
            }
            return collected;
        }

        // 1. Scan shared internal storage (/storage/emulated/0/) when All Files / legacy storage permission is granted
        if (hasSharedStorageAccess()) {
            lastSharedStorageDenied = false;
            try {
                if (sharedRoot != null && sharedRoot.exists() && sharedRoot.isDirectory() && sharedRoot.canRead()) {
                    listLocalDirectory(
                            sharedRoot,
                            collected,
                            seenIds,
                            category != FileItem.Category.FOLDERS,
                            0,
                            "Internal Storage",
                            "Internal",
                            sharedRoot.getAbsolutePath(),
                            sharedRoot
                    );
                } else {
                    lastSharedStorageDenied = true;
                }
            } catch (SecurityException se) {
                lastSharedStorageDenied = true;
            }
        } else {
            lastSharedStorageDenied = true;
        }

        // 2. Always scan App Scoped VxxShare Directories (fallback + received files)
        listLocalDirectory(appRoot, collected, seenIds, category != FileItem.Category.FOLDERS, 0,
                "VxxShare", "VxxShare", appRoot.getAbsolutePath(), null);

        // 3. Scan all SAF persisted folder grants (SAF fallback or additional folders)
        List<UriPermission> grants = context.getContentResolver().getPersistedUriPermissions();
        for (UriPermission perm : grants) {
            if (perm.isReadPermission() && collected.size() < MAX_INDEXED_ITEMS) {
                try {
                    DocumentFile root = DocumentFile.fromTreeUri(context, perm.getUri());
                    if (root != null && root.exists() && root.isDirectory()) {
                        String label = root.getName() != null ? root.getName() : "SAF Folder";
                        String rootId = root.getUri().toString();
                        if (seenIds.add(rootId)) {
                            collected.add(new FileItem(
                                    rootId,
                                    label,
                                    label,
                                    root.getUri(),
                                    0L,
                                    root.lastModified(),
                                    "",
                                    "vnd.android.document/directory",
                                    true,
                                    label,
                                    label,
                                    "Granted Storage",
                                    ""
                            ));
                        }
                        listDocumentDirectory(root, collected, seenIds, category != FileItem.Category.FOLDERS, 0, label, label, rootId);
                    } else {
                        lastInaccessibleSafGrants.add(perm.getUri().toString());
                    }
                } catch (Exception e) {
                    lastInaccessibleSafGrants.add(perm.getUri().toString());
                }
            }
        }

        // 4. Include explicitly picked files (Photo Picker / OpenDocument)
        for (String uriStr : getImportedUriStrings()) {
            try {
                Uri uri = Uri.parse(uriStr);
                FileItem item = buildItemFromUri(uri, "Picked");
                if (item != null && seenIds.add(item.getId())) {
                    collected.add(item);
                }
            } catch (Exception ignored) {}
        }

        // 5. Filter by category
        List<FileItem> filtered = new ArrayList<>();
        long recentCutoff = System.currentTimeMillis() - (7L * 24L * 60L * 60L * 1000L);
        for (FileItem item : collected) {
            if (matchesCategory(item, category, recentCutoff)) {
                filtered.add(item);
            }
        }
        return filtered;
    }

    public int revokeAllPersistedGrants() {
        int released = 0;
        ContentResolver cr = context.getContentResolver();
        for (UriPermission perm : cr.getPersistedUriPermissions()) {
            try {
                int flags = (perm.isReadPermission() ? Intent.FLAG_GRANT_READ_URI_PERMISSION : 0)
                        | (perm.isWritePermission() ? Intent.FLAG_GRANT_WRITE_URI_PERMISSION : 0);
                if (flags == 0) flags = Intent.FLAG_GRANT_READ_URI_PERMISSION;
                cr.releasePersistableUriPermission(perm.getUri(), flags);
                released++;
            } catch (Exception ignored) {}
        }
        prefs.edit()
                .remove(KEY_DOWNLOAD_TREE_URI)
                .remove(KEY_IMPORTED_URIS)
                .apply();
        return released;
    }

    private boolean matchesCategory(FileItem item, FileItem.Category category, long recentCutoff) {
        switch (category) {
            case ALL:
                return true;
            case INTERNAL:
                return !item.getSourceLabel().equalsIgnoreCase("Picked");
            case DOWNLOADS:
                return !item.isDirectory() && (
                        item.getPathOrUri().toLowerCase(Locale.ROOT).contains("download")
                                || item.getSourceLabel().toLowerCase(Locale.ROOT).contains("download")
                                || item.getPathOrUri().toLowerCase(Locale.ROOT).contains("received")
                );
            case DOCUMENTS:
                return !item.isDirectory() && item.isDocument();
            case IMAGES:
                return !item.isDirectory() && item.isImage();
            case VIDEOS:
                return !item.isDirectory() && item.isVideo();
            case AUDIO:
                return !item.isDirectory() && item.isAudio();
            case APK:
                return !item.isDirectory() && item.isApk();
            case XML:
                return !item.isDirectory() && item.isXml();
            case FOLDERS:
                return item.isDirectory();
            case RECENT:
                return !item.isDirectory() && item.getLastModified() >= recentCutoff;
            default:
                return true;
        }
    }

    private Uri resolveLocalFileUri(File file) {
        if (file.isDirectory()) {
            return Uri.fromFile(file);
        }
        try {
            return FileProvider.getUriForFile(context, context.getPackageName() + ".fileprovider", file);
        } catch (IllegalArgumentException e) {
            return Uri.fromFile(file);
        }
    }

    private void listLocalDirectory(
            File dir,
            List<FileItem> out,
            Set<String> seenIds,
            boolean recursive,
            int depth,
            String label,
            String parentRelPath,
            String parentId,
            File sharedRootFilter
    ) {
        if (dir == null || !dir.exists() || !dir.isDirectory() || out.size() >= MAX_INDEXED_ITEMS) return;
        File[] children;
        try {
            children = dir.listFiles();
        } catch (SecurityException se) {
            lastSharedStorageDenied = true;
            return;
        }
        if (children == null) return;

        for (File child : children) {
            if (out.size() >= MAX_INDEXED_ITEMS) break;
            String name = child.getName();
            if (name == null || name.startsWith(".")) continue;
            if (sharedRootFilter != null && isProtectedOrPrivateDirectory(sharedRootFilter, child)) {
                continue;
            }
            String absPath = child.getAbsolutePath();
            String ext = getExtension(name);
            boolean isDir = child.isDirectory();
            String mime = getMimeType(ext, isDir);
            String relPath = parentRelPath + "/" + name;
            if (seenIds.add(absPath)) {
                out.add(new FileItem(
                        absPath,
                        name,
                        absPath,
                        resolveLocalFileUri(child),
                        isDir ? 0L : child.length(),
                        child.lastModified(),
                        ext,
                        mime,
                        isDir,
                        label,
                        relPath,
                        parentRelPath,
                        parentId
                ));
            }
            if (recursive && isDir && depth < MAX_SCAN_DEPTH) {
                listLocalDirectory(child, out, seenIds, true, depth + 1, label, relPath, absPath, sharedRootFilter);
            }
        }
    }

    private void listDocumentDirectory(DocumentFile dir, List<FileItem> out, Set<String> seenIds, boolean recursive, int depth, String label) {
        listDocumentDirectory(dir, out, seenIds, recursive, depth, label, label, dir != null ? dir.getUri().toString() : "");
    }

    private void listDocumentDirectory(
            DocumentFile dir,
            List<FileItem> out,
            Set<String> seenIds,
            boolean recursive,
            int depth,
            String label,
            String parentRelPath,
            String parentId
    ) {
        if (dir == null || !dir.isDirectory() || out.size() >= MAX_INDEXED_ITEMS) return;
        DocumentFile[] children;
        try {
            children = dir.listFiles();
        } catch (Exception e) {
            return;
        }
        for (DocumentFile child : children) {
            if (out.size() >= MAX_INDEXED_ITEMS) break;
            String name = child.getName();
            if (name == null || name.startsWith(".")) continue;
            boolean isDir = child.isDirectory();
            String ext = isDir ? "" : getExtension(name);
            String mime = child.getType() != null ? child.getType() : getMimeType(ext, isDir);
            String relPath = parentRelPath + "/" + name;
            String childId = child.getUri().toString();
            if (seenIds.add(childId)) {
                out.add(new FileItem(
                        childId,
                        name,
                        relPath,
                        child.getUri(),
                        isDir ? 0L : child.length(),
                        child.lastModified(),
                        ext,
                        mime,
                        isDir,
                        label,
                        relPath,
                        parentRelPath,
                        parentId
                ));
            }
            if (recursive && isDir && depth < MAX_SCAN_DEPTH) {
                listDocumentDirectory(child, out, seenIds, true, depth + 1, label, relPath, childId);
            }
        }
    }

    public FileItem buildItemFromUri(Uri uri, String sourceLabel) {
        if (uri == null) return null;
        if ("file".equals(uri.getScheme()) && uri.getPath() != null) {
            File f = new File(uri.getPath());
            if (!f.exists()) return null;
            Uri contentUri = resolveLocalFileUri(f);
            String ext = getExtension(f.getName());
            return new FileItem(
                    f.getAbsolutePath(),
                    f.getName(),
                    f.getAbsolutePath(),
                    contentUri,
                    f.length(),
                    f.lastModified(),
                    ext,
                    getMimeType(ext, f.isDirectory()),
                    f.isDirectory(),
                    sourceLabel
            );
        }

        ContentResolver cr = context.getContentResolver();
        String name = null;
        long size = 0L;
        try (Cursor cursor = cr.query(uri, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (nameIdx >= 0) name = cursor.getString(nameIdx);
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx);
            }
        } catch (Exception ignored) {}

        if (name == null) {
            DocumentFile doc = DocumentFile.fromSingleUri(context, uri);
            if (doc != null && doc.getName() != null) {
                name = doc.getName();
                if (size == 0L) size = doc.length();
            }
        }
        if (name == null) name = "file_" + Math.abs(uri.toString().hashCode());
        String ext = getExtension(name);
        String mime = cr.getType(uri);
        if (mime == null) mime = getMimeType(ext, false);
        return new FileItem(
                uri.toString(),
                name,
                uri.toString(),
                uri,
                size,
                System.currentTimeMillis(),
                ext,
                mime,
                false,
                sourceLabel
        );
    }

    public List<FileItem> enumerateFolderFiles(Uri treeUri) {
        List<FileItem> result = new ArrayList<>();
        DocumentFile root = DocumentFile.fromTreeUri(context, treeUri);
        if (root != null && root.isDirectory()) {
            List<FileItem> temp = new ArrayList<>();
            listDocumentDirectory(root, temp, new HashSet<>(), true, 0, root.getName());
            for (FileItem item : temp) {
                if (!item.isDirectory()) result.add(item);
            }
        }
        return result;
    }

    public List<FileItem> filterAndSort(List<FileItem> source, String query, SortOrder order) {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        List<FileItem> result = new ArrayList<>();
        for (FileItem item : source) {
            if (q.isEmpty()
                    || item.getName().toLowerCase(Locale.ROOT).contains(q)
                    || item.getExtension().toLowerCase(Locale.ROOT).contains(q)
                    || item.getPathOrUri().toLowerCase(Locale.ROOT).contains(q)) {
                result.add(item);
            }
        }
        Comparator<FileItem> comparator;
        switch (order) {
            case NAME_DESC:
                comparator = (a, b) -> b.getName().compareToIgnoreCase(a.getName());
                break;
            case SIZE_DESC:
                comparator = (a, b) -> Long.compare(b.getSizeBytes(), a.getSizeBytes());
                break;
            case SIZE_ASC:
                comparator = (a, b) -> Long.compare(a.getSizeBytes(), b.getSizeBytes());
                break;
            case DATE_DESC:
                comparator = (a, b) -> Long.compare(b.getLastModified(), a.getLastModified());
                break;
            case DATE_ASC:
                comparator = (a, b) -> Long.compare(a.getLastModified(), b.getLastModified());
                break;
            case NAME_ASC:
            default:
                comparator = (a, b) -> a.getName().compareToIgnoreCase(b.getName());
                break;
        }
        Collections.sort(result, (a, b) -> {
            if (a.isDirectory() != b.isDirectory()) {
                return a.isDirectory() ? -1 : 1;
            }
            return comparator.compare(a, b);
        });
        return result;
    }

    public boolean renameFile(FileItem item, String newName) {
        if (item == null || newName == null || newName.trim().isEmpty()) return false;
        String sanitized = sanitizeFileName(newName.trim());
        try {
            File local = tryResolveLocalFile(item);
            if (local != null && local.exists()) {
                File dest = new File(local.getParentFile(), sanitized);
                return !dest.exists() && local.renameTo(dest);
            }
            DocumentFile doc = item.isDirectory()
                    ? DocumentFile.fromTreeUri(context, item.getUri())
                    : DocumentFile.fromSingleUri(context, item.getUri());
            return doc != null && doc.renameTo(sanitized);
        } catch (Exception e) {
            return false;
        }
    }

    public boolean deleteFile(FileItem item) {
        if (item == null) return false;
        try {
            File local = tryResolveLocalFile(item);
            if (local != null && local.exists()) {
                return deleteRecursive(local);
            }
            DocumentFile doc = DocumentFile.fromSingleUri(context, item.getUri());
            return doc != null && doc.delete();
        } catch (Exception e) {
            return false;
        }
    }

    private boolean deleteRecursive(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursive(child);
                }
            }
        }
        return file.delete();
    }

    public boolean copyOrMoveToAppFolder(FileItem item, String subFolderName, boolean move) {
        if (item == null || item.isDirectory()) return false;
        File destDir = new File(getAppRootDir(), subFolderName);
        if (!destDir.exists()) destDir.mkdirs();
        File destFile = uniqueFile(destDir, sanitizeFileName(item.getName()));
        try (InputStream in = openInputStream(item);
             OutputStream out = new FileOutputStream(destFile)) {
            if (in == null) return false;
            byte[] buf = new byte[65536];
            int read;
            while ((read = in.read(buf)) != -1) {
                out.write(buf, 0, read);
            }
            out.flush();
            if (move) {
                deleteFile(item);
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public boolean copyOrMoveToSafTree(FileItem item, Uri treeUri, boolean move) {
        if (item == null || item.isDirectory() || treeUri == null) return false;
        DocumentFile dir = DocumentFile.fromTreeUri(context, treeUri);
        if (dir == null || !dir.isDirectory()) return false;
        String safeName = sanitizeFileName(item.getName());
        DocumentFile created = dir.createFile(item.getMimeType(), safeName);
        if (created == null) return false;
        try (InputStream in = openInputStream(item);
             OutputStream out = context.getContentResolver().openOutputStream(created.getUri())) {
            if (in == null || out == null) {
                created.delete();
                return false;
            }
            byte[] buf = new byte[65536];
            int read;
            while ((read = in.read(buf)) != -1) {
                out.write(buf, 0, read);
            }
            out.flush();
            if (move) {
                deleteFile(item);
            }
            return true;
        } catch (Exception e) {
            try { created.delete(); } catch (Exception ignored) {}
            return false;
        }
    }

    public OutputStream openReceivedOutputStream(String fileName, String mimeType, String[] outSavedLocation) throws Exception {
        return openReceivedOutputStream(null, fileName, mimeType, outSavedLocation);
    }

    public OutputStream openReceivedOutputStream(
            String relativeSubdir,
            String fileName,
            String mimeType,
            String[] outSavedLocation
    ) throws Exception {
        String safeName = sanitizeFileName(fileName);
        List<String> subSegments = parseSafeSubdirSegments(relativeSubdir);
        Uri safTree = getDownloadTreeUri();
        if (safTree != null) {
            DocumentFile dir = DocumentFile.fromTreeUri(context, safTree);
            if (dir != null && dir.exists() && dir.isDirectory()) {
                DocumentFile targetDir = dir;
                for (String seg : subSegments) {
                    DocumentFile next = targetDir.findFile(seg);
                    if (next == null || !next.isDirectory()) {
                        next = targetDir.createDirectory(seg);
                    }
                    if (next == null) {
                        targetDir = null;
                        break;
                    }
                    targetDir = next;
                }
                if (targetDir != null) {
                    DocumentFile existing = targetDir.findFile(safeName);
                    if (existing != null) {
                        safeName = System.currentTimeMillis() + "_" + safeName;
                    }
                    DocumentFile created = targetDir.createFile(mimeType != null ? mimeType : "application/octet-stream", safeName);
                    if (created != null) {
                        if (outSavedLocation != null && outSavedLocation.length > 0) {
                            outSavedLocation[0] = created.getUri().toString();
                        }
                        return context.getContentResolver().openOutputStream(created.getUri());
                    }
                }
            }
        }
        File targetDir = getDefaultReceivedDir();
        for (String seg : subSegments) {
            targetDir = new File(targetDir, seg);
            if (!targetDir.exists()) targetDir.mkdirs();
        }
        File target = uniqueFile(targetDir, safeName);
        if (outSavedLocation != null && outSavedLocation.length > 0) {
            outSavedLocation[0] = target.getAbsolutePath();
        }
        return new FileOutputStream(target);
    }

    public static List<String> parseSafeSubdirSegments(String rawRelative) {
        List<String> segments = new ArrayList<>();
        if (rawRelative == null || rawRelative.trim().isEmpty()) return segments;
        String normalized = rawRelative.replace('\\', '/').replace("\0", "");
        for (String seg : normalized.split("/")) {
            String trimmed = seg.trim();
            if (trimmed.isEmpty() || ".".equals(trimmed)) continue;
            if ("..".equals(trimmed) || trimmed.startsWith(".")) {
                segments.clear();
                return segments;
            }
            segments.add(sanitizeFileName(trimmed));
        }
        return segments;
    }

    public InputStream openInputStream(FileItem item) throws Exception {
        File local = tryResolveLocalFile(item);
        if (local != null && local.exists()) {
            return new FileInputStream(local);
        }
        return context.getContentResolver().openInputStream(item.getUri());
    }

    public String computeSha256(FileItem item) {
        try (InputStream in = openInputStream(item)) {
            if (in == null) return "";
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[65536];
            int read;
            while ((read = in.read(buf)) != -1) {
                md.update(buf, 0, read);
            }
            byte[] digest = md.digest();
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    public Intent buildOpenIntent(FileItem item) {
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(item.getUri(), item.getMimeType());
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        return intent;
    }

    public Intent buildShareIntent(List<FileItem> items) {
        if (items.size() == 1) {
            FileItem item = items.get(0);
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType(item.getMimeType());
            intent.putExtra(Intent.EXTRA_STREAM, item.getUri());
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            return Intent.createChooser(intent, "Share via");
        } else {
            ArrayList<Uri> uris = new ArrayList<>();
            for (FileItem item : items) {
                if (!item.isDirectory()) uris.add(item.getUri());
            }
            Intent intent = new Intent(Intent.ACTION_SEND_MULTIPLE);
            intent.setType("*/*");
            intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            return Intent.createChooser(intent, "Share " + uris.size() + " files");
        }
    }

    public File tryResolveLocalFile(FileItem item) {
        if (item == null || item.getPathOrUri() == null) return null;
        if (item.getPathOrUri().startsWith("/")) {
            return new File(item.getPathOrUri());
        }
        return null;
    }

    public static String sanitizeFileName(String name) {
        String cleaned = name.replaceAll("[\\\\/:*?\"<>|]", "_");
        if (cleaned.equals(".") || cleaned.equals("..") || cleaned.isEmpty()) {
            return "file_" + System.currentTimeMillis();
        }
        return cleaned;
    }

    private static File uniqueFile(File dir, String name) {
        File candidate = new File(dir, name);
        if (!candidate.exists()) return candidate;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        int index = 1;
        while (candidate.exists()) {
            candidate = new File(dir, base + " (" + index + ")" + ext);
            index++;
        }
        return candidate;
    }

    public static String getExtension(String name) {
        if (name == null) return "";
        int idx = name.lastIndexOf('.');
        if (idx >= 0 && idx < name.length() - 1) {
            return name.substring(idx + 1).toLowerCase(Locale.ROOT);
        }
        return "";
    }

    public static String getMimeType(String extension, boolean isDir) {
        if (isDir) return "vnd.android.document/directory";
        if (extension == null || extension.isEmpty()) return "application/octet-stream";
        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension.toLowerCase(Locale.ROOT));
        if (mime != null) return mime;
        if (extension.equalsIgnoreCase("apk")) return "application/vnd.android.package-archive";
        if (extension.equalsIgnoreCase("xml")) return "text/xml";
        if (extension.equalsIgnoreCase("mkv")) return "video/x-matroska";
        return "application/octet-stream";
    }
}
