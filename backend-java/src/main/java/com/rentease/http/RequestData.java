package com.rentease.http;

import java.util.Map;

/**
 * What the request sent: the body's fields (from JSON, a URL-encoded form, or multipart
 * form-data) and any uploaded files by field name. Add a RequestData parameter to a
 * controller method to get it.
 */
public record RequestData(Map<String, Object> data, Map<String, UploadedFile> files) {
    public Form form() {
        return new Form(data, files);
    }

    public Object get(String field) {
        return data.get(field);
    }

    /** The field as text ("" when missing), like Node's String(req.body.x ?? ''). */
    public String text(String field) {
        Object v = data.get(field);
        return v == null ? "" : Form.asText(v);
    }

    public boolean has(String field) {
        return data.containsKey(field);
    }
}
