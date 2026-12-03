package com.rentease.http;

/** A file sent with multipart/form-data, read into memory (uploads are 10 MB at most). */
public record UploadedFile(String field, String originalName, byte[] bytes) {
    public long size() {
        return bytes.length;
    }
}
