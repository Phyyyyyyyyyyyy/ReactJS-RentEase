package com.rentease.http;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads JSON and URL-encoded request bodies the way the Node backend's express.json() and
 * express.urlencoded() did: 1 MB at most, only objects or arrays at the top of a JSON body,
 * repeated form fields become lists. Multipart uploads are read later, per endpoint.
 */
final class Bodies {
    static final int LIMIT = 1024 * 1024;
    static final String ATTRIBUTE = "rentease.body";

    /** The body could not be read: answer with this status and message. */
    static final class BadBody extends Exception {
        final int status;

        BadBody(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    private Bodies() {}

    static String mimeType(HttpServletRequest req) {
        String type = req.getContentType();
        if (type == null) return "";
        int semicolon = type.indexOf(';');
        return (semicolon >= 0 ? type.substring(0, semicolon) : type).strip().toLowerCase();
    }

    /** The request body's fields (empty when there is no JSON or form body). */
    static Map<String, Object> read(HttpServletRequest req, JsonMapper mapper) throws BadBody, IOException {
        String type = mimeType(req);
        boolean json = type.equals("application/json");
        boolean form = type.equals("application/x-www-form-urlencoded");
        if (!json && !form) return new LinkedHashMap<>();
        if (req.getContentLengthLong() > LIMIT) throw new BadBody(413, "The request is too large.");
        byte[] bytes = readLimited(req.getInputStream());
        return json ? parseJson(bytes, mapper) : parseForm(new String(bytes, StandardCharsets.UTF_8));
    }

    private static byte[] readLimited(InputStream in) throws IOException, BadBody {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) != -1) {
            out.write(buffer, 0, n);
            if (out.size() > LIMIT) throw new BadBody(413, "The request is too large.");
        }
        return out.toByteArray();
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> parseJson(byte[] bytes, JsonMapper mapper) throws BadBody {
        String text = new String(bytes, StandardCharsets.UTF_8).strip();
        if (text.isEmpty()) return new LinkedHashMap<>();
        // Like express.json's strict mode: only an object or an array.
        if (text.charAt(0) != '{' && text.charAt(0) != '[') throw new BadBody(400, "The request body is not valid JSON.");
        try {
            JsonNode node = mapper.readTree(text);
            if (!node.isObject()) return new LinkedHashMap<>();
            return mapper.convertValue(node, LinkedHashMap.class);
        } catch (JacksonException e) {
            throw new BadBody(400, "The request body is not valid JSON.");
        }
    }

    /** a=1&b=2&b=3 -> {a: "1", b: ["2", "3"]}, like Node's querystring.parse. */
    static Map<String, Object> parseForm(String text) {
        Map<String, Object> fields = new LinkedHashMap<>();
        if (text == null || text.isEmpty()) return fields;
        for (String pair : text.split("&")) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            String key = decode(eq >= 0 ? pair.substring(0, eq) : pair);
            String value = eq >= 0 ? decode(pair.substring(eq + 1)) : "";
            add(fields, key, value);
        }
        return fields;
    }

    @SuppressWarnings("unchecked")
    static void add(Map<String, Object> fields, String key, Object value) {
        Object existing = fields.get(key);
        if (existing == null && !fields.containsKey(key)) {
            fields.put(key, value);
        } else if (existing instanceof List<?> list) {
            ((List<Object>) list).add(value);
        } else {
            List<Object> list = new ArrayList<>();
            list.add(existing);
            list.add(value);
            fields.put(key, list);
        }
    }

    private static String decode(String text) {
        try {
            return URLDecoder.decode(text, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return text.replace('+', ' '); // a broken %-escape: keep it as typed, like Node does
        }
    }
}
