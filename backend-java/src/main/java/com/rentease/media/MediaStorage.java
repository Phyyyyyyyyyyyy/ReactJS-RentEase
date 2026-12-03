package com.rentease.media;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.regex.Pattern;

import com.rentease.http.UploadedFile;

/**
 * Where uploaded images (profile photos, GCash QR codes, payment screenshots) are kept.
 *
 *   DiskStorage       files in a folder (backend-java/media). Fine locally, but on Render the
 *                     disk is wiped on every restart and deploy, so images disappear there.
 *   SupabaseStorage   a private Supabase Storage bucket, which keeps them. Used when
 *                     SUPABASE_URL and SUPABASE_SERVICE_KEY are set.
 *
 * Both store a file as "<folder>/<name>.<type>" and serve it at /media/<folder>/<name>.<type>,
 * so the paths saved in the database work with either one (and with the Node backend's files).
 */
public interface MediaStorage {
    /** Only names this app creates: a lowercase folder, then letters, digits, _ and -, then an image type. */
    Pattern SAFE_PATH = Pattern.compile("^[a-z_]+/[\\w-]+\\.(jpg|png|gif|webp|bmp)$");

    String kind();

    /** Store an image (already checked with ImageType) and return its relative path. */
    String save(String folder, UploadedFile file) throws IOException;

    /** Delete a stored file. Missing files are fine. */
    void remove(String relative);

    /** A stored file, or null if there is none. */
    Stored load(String relative);

    /** A file's bytes, its content type, and the Cache-Control header to send with it. */
    record Stored(byte[] bytes, String contentType, String cacheControl) {}

    /** A new unique path for an uploaded image, with the extension of its real type. */
    static String newPath(String folder, UploadedFile file) {
        String type = ImageType.of(file);
        String original = file.originalName() == null || file.originalName().isEmpty() ? "image" : file.originalName();
        String name = original.substring(original.lastIndexOf('/') + 1);
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        String base = name.replaceAll("[^A-Za-z0-9_-]+", "_");
        if (base.length() > 60) base = base.substring(0, 60);
        if (base.isEmpty()) base = "image";
        byte[] random = new byte[4];
        Random.INSTANCE.nextBytes(random);
        return folder + "/" + base + "_" + HexFormat.of().formatHex(random) + "." + type;
    }

    final class Random {
        static final SecureRandom INSTANCE = new SecureRandom();

        private Random() {}
    }
}
