package com.example.model;

import android.net.Uri;

public class FileItem {
    public enum Category {
        ALL, INTERNAL, DOWNLOADS, DOCUMENTS, IMAGES, VIDEOS, AUDIO, APK, XML, FOLDERS, RECENT
    }

    private final String id;
    private final String name;
    private final String pathOrUri;
    private final Uri uri;
    private final long sizeBytes;
    private final long lastModified;
    private final String extension;
    private final String mimeType;
    private final boolean directory;
    private final String sourceLabel;
    private final String relativePath;
    private final String parentPath;
    private final String parentId;

    public FileItem(
            String id,
            String name,
            String pathOrUri,
            Uri uri,
            long sizeBytes,
            long lastModified,
            String extension,
            String mimeType,
            boolean directory,
            String sourceLabel
    ) {
        this(id, name, pathOrUri, uri, sizeBytes, lastModified, extension, mimeType, directory, sourceLabel,
                buildFallbackRelativePath(sourceLabel, name), sourceLabel == null ? "Storage" : sourceLabel, "");
    }

    public FileItem(
            String id,
            String name,
            String pathOrUri,
            Uri uri,
            long sizeBytes,
            long lastModified,
            String extension,
            String mimeType,
            boolean directory,
            String sourceLabel,
            String relativePath,
            String parentPath,
            String parentId
    ) {
        this.id = id;
        this.name = name;
        this.pathOrUri = pathOrUri;
        this.uri = uri;
        this.sizeBytes = sizeBytes;
        this.lastModified = lastModified;
        this.extension = extension == null ? "" : extension.toLowerCase();
        this.mimeType = mimeType == null ? "application/octet-stream" : mimeType;
        this.directory = directory;
        this.sourceLabel = sourceLabel == null ? "Storage" : sourceLabel;
        this.relativePath = relativePath == null || relativePath.isEmpty()
                ? buildFallbackRelativePath(this.sourceLabel, name)
                : relativePath;
        this.parentPath = parentPath == null ? this.sourceLabel : parentPath;
        this.parentId = parentId == null ? "" : parentId;
    }

    private static String buildFallbackRelativePath(String label, String name) {
        String base = (label == null || label.isEmpty()) ? "Storage" : label;
        String safeName = name == null ? "" : name;
        if (safeName.isEmpty()) return base;
        return base + "/" + safeName;
    }

    public String getId() { return id; }
    public String getName() { return name; }
    public String getPathOrUri() { return pathOrUri; }
    public Uri getUri() { return uri; }
    public long getSizeBytes() { return sizeBytes; }
    public long getLastModified() { return lastModified; }
    public String getExtension() { return extension; }
    public String getMimeType() { return mimeType; }
    public boolean isDirectory() { return directory; }
    public String getSourceLabel() { return sourceLabel; }
    public String getRelativePath() { return relativePath; }
    public String getParentPath() { return parentPath; }
    public String getParentId() { return parentId; }

    public boolean isImage() {
        return mimeType.startsWith("image/") || extension.equals("jpg") || extension.equals("jpeg")
                || extension.equals("png") || extension.equals("webp") || extension.equals("gif");
    }

    public boolean isVideo() {
        return mimeType.startsWith("video/") || extension.equals("mp4") || extension.equals("mkv")
                || extension.equals("mov") || extension.equals("avi") || extension.equals("webm");
    }

    public boolean isAudio() {
        return mimeType.startsWith("audio/") || extension.equals("mp3") || extension.equals("wav")
                || extension.equals("aac") || extension.equals("flac") || extension.equals("ogg") || extension.equals("m4a");
    }

    public boolean isApk() {
        return extension.equals("apk") || mimeType.equals("application/vnd.android.package-archive");
    }

    public boolean isXml() {
        return extension.equals("xml") || mimeType.contains("xml");
    }

    public boolean isDocument() {
        return extension.equals("pdf") || extension.equals("pdp") || extension.equals("doc")
                || extension.equals("docx") || extension.equals("txt") || extension.equals("csv")
                || extension.equals("xls") || extension.equals("xlsx") || extension.equals("ppt")
                || extension.equals("pptx") || extension.equals("json") || extension.equals("md");
    }
}
