package com.rentease.media;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;

import com.rentease.http.UploadedFile;

/**
 * Uploaded images (profile photos, GCash QR codes, payment receipts).
 *
 * Only real images are accepted, checked from the file's contents rather than its name. The
 * saved file always gets the extension of its actual type, so an upload can never be served
 * back as HTML or a script.
 */
public final class ImageType {
    public static final String INVALID_IMAGE =
        "Upload a valid image. The file you uploaded was either not an image or a corrupted image.";

    public static final Map<String, String> CONTENT_TYPES = Map.of(
        "jpg", "image/jpeg", "png", "image/png", "gif", "image/gif", "webp", "image/webp", "bmp", "image/bmp");

    private static final byte[] PNG = {(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a};

    private ImageType() {}

    /** The image type of an uploaded file ("png", "jpg", ...), or null if it isn't an image. */
    public static String of(UploadedFile file) {
        return file == null ? null : of(file.bytes());
    }

    public static String of(byte[] b) {
        if (b == null || b.length < 12) return null;
        if ((b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xd8 && (b[2] & 0xff) == 0xff) return "jpg";
        if (Arrays.equals(Arrays.copyOf(b, 8), PNG)) return "png";
        if (latin1(b, 0, 4).equals("GIF8")) return "gif";
        if (latin1(b, 0, 4).equals("RIFF") && latin1(b, 8, 12).equals("WEBP")) return "webp";
        if (latin1(b, 0, 2).equals("BM")) return "bmp";
        return null;
    }

    private static String latin1(byte[] b, int from, int to) {
        return new String(b, from, to - from, StandardCharsets.ISO_8859_1);
    }

    /** The URL of a stored file, e.g. "profile_pics/me_1a2b3c4d.png" -> "/media/profile_pics/me_1a2b3c4d.png". */
    public static String fileUrl(String relative) {
        return relative == null || relative.isEmpty() ? null : "/media/" + relative;
    }
}
