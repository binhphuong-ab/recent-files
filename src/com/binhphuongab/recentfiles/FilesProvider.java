package com.binhphuongab.recentfiles;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.List;
import java.util.Locale;

/**
 * A tiny read-only stand-in for AndroidX FileProvider (this app builds without Gradle/AndroidX).
 * Android forbids handing file:// paths to other apps, so a tap hands out
 * content://com.binhphuongab.recentfiles.files/f/storage/emulated/0/… together with a one-off
 * read grant. The provider is not exported: only URIs we explicitly granted can be opened.
 */
public class FilesProvider extends ContentProvider {
    static final String AUTHORITY = "com.binhphuongab.recentfiles.files";

    static Uri uriFor(File file) {
        Uri.Builder b = new Uri.Builder().scheme("content").authority(AUTHORITY).appendPath("f");
        for (String seg : file.getAbsolutePath().split("/")) {
            if (!seg.isEmpty()) b.appendPath(seg);
        }
        return b.build();
    }

    static String mimeFor(String name) {
        String ext = extOf(name);
        switch (ext) {                       // MimeTypeMap misses or varies on these
            case "md": case "markdown": return "text/markdown";
            case "epub": return "application/epub+zip";
            case "json": return "application/json";
            case "csv": return "text/csv";
        }
        String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        return m != null ? m : "application/octet-stream";
    }

    static String extOf(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static File fileFor(Uri uri) throws FileNotFoundException {
        List<String> segs = uri.getPathSegments();
        if (segs.size() < 2 || !"f".equals(segs.get(0))) throw new FileNotFoundException(uri.toString());
        StringBuilder p = new StringBuilder();
        for (int i = 1; i < segs.size(); i++) p.append('/').append(segs.get(i));
        try {
            File f = new File(p.toString()).getCanonicalFile();
            // Shared storage only — never our own private data directory.
            if (!f.getPath().startsWith("/storage/")) throw new FileNotFoundException(f.getPath());
            return f;
        } catch (IOException e) {
            throw new FileNotFoundException(e.getMessage());
        }
    }

    @Override public boolean onCreate() { return true; }

    @Override public String getType(Uri uri) {
        List<String> segs = uri.getPathSegments();
        return segs.isEmpty() ? null : mimeFor(segs.get(segs.size() - 1));
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        File f;
        try { f = fileFor(uri); } catch (FileNotFoundException e) { return null; }
        if (projection == null) projection = new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor c = new MatrixCursor(projection, 1);
        Object[] row = new Object[projection.length];
        for (int i = 0; i < projection.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(projection[i])) row[i] = f.getName();
            else if (OpenableColumns.SIZE.equals(projection[i])) row[i] = f.length();
        }
        c.addRow(row);
        return c;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new SecurityException("read-only");
        return ParcelFileDescriptor.open(fileFor(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
}
