package com.rentease.http;

import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;

/**
 * The URL's query string (?status=pending&q=cebu), read only from the URL, never the body.
 * Repeated keys become lists, like Node's "simple" query parser.
 */
public final class Query {
    private Query() {}

    public static Map<String, Object> of(HttpServletRequest req) {
        return Bodies.parseForm(req.getQueryString());
    }

    /** The value as text, or "" when it's missing (like String(req.query.x || '')). */
    public static String text(HttpServletRequest req, String name) {
        Object value = of(req).get(name);
        return value == null ? "" : Form.asText(value);
    }

    /** The value as text, or null when it's missing. */
    public static String get(HttpServletRequest req, String name) {
        Object value = of(req).get(name);
        return value == null ? null : Form.asText(value);
    }
}
