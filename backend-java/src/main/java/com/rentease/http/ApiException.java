package com.rentease.http;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An error the API answers with: its status and JSON body.
 *
 *   throw ApiException.fail("Only pending applications can be edited.");   // 400 {message}
 *   throw ApiException.formErrors(errors);                                  // 400 {message, errors: {field: [...]}}
 */
public class ApiException extends RuntimeException {
    private final int status;
    private final Map<String, Object> body;
    private final Map<String, String> headers = new LinkedHashMap<>();

    public ApiException(int status, Map<String, Object> body) {
        super(String.valueOf(body.getOrDefault("message", "HTTP " + status)));
        this.status = status;
        this.body = body;
    }

    public int status() {
        return status;
    }

    public Map<String, Object> body() {
        return body;
    }

    /** Extra response headers, e.g. Retry-After on a 429. */
    public Map<String, String> headers() {
        return headers;
    }

    public ApiException header(String name, String value) {
        headers.put(name, value);
        return this;
    }

    public static ApiException message(int status, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", message);
        return new ApiException(status, body);
    }

    /** 400 with a single message. */
    public static ApiException fail(String message) {
        return message(400, message);
    }

    public static ApiException fail(String message, int status) {
        return message(status, message);
    }

    public static ApiException notFound() {
        return message(404, "That page could not be found.");
    }

    /** 400 listing field errors as {field: [messages]}; form-level errors go under non_field_errors. */
    public static ApiException formErrors(Map<String, List<String>> errors) {
        return formErrors(errors, null);
    }

    public static ApiException formErrors(Map<String, List<String>> errors, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", message == null ? "Please fix the errors below." : message);
        body.put("errors", errors);
        return new ApiException(400, body);
    }

    public static ApiException formError(String field, String message) {
        return formErrors(Map.of(field, List.of(message)));
    }
}
