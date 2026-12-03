package com.rentease.support;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import com.rentease.auth.Sessions;
import com.rentease.db.Row;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A browser-like client for tests: keeps cookies and sends the CSRF token like the React app
 * does. URLs are relative to /api, e.g. client.get("/auth/session/").
 */
public class Client {
    private static final HttpClient HTTP = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public final String base;
    public final Map<String, String> cookies = new LinkedHashMap<>();
    private final Sessions sessions;

    public Client(String base, Sessions sessions) {
        this.base = base;
        this.sessions = sessions;
    }

    /** Another client with the same cookies, so several threads can send requests at once. */
    public Client copy() {
        Client c = new Client(base, sessions);
        c.cookies.putAll(cookies);
        return c;
    }

    /** A file for postForm. */
    public record FilePart(String filename, byte[] bytes, String contentType) {
        public FilePart(String filename, byte[] bytes) {
            this(filename, bytes, "application/octet-stream");
        }
    }

    /** Options for request(): a JSON body, a multipart form, query parameters, extra headers. */
    public static final class Options {
        Object json;
        Map<String, Object> form;
        Map<String, String> query;
        Map<String, String> headers = new LinkedHashMap<>();
        boolean csrf = true;
        String rawBody;
        String contentType;

        public Options json(Object value) { json = value; return this; }
        public Options form(Map<String, Object> value) { form = value; return this; }
        public Options query(Map<String, String> value) { query = value; return this; }
        public Options header(String name, String value) { headers.put(name, value); return this; }
        public Options csrf(boolean value) { csrf = value; return this; }
        public Options body(String contentType, String body) { this.contentType = contentType; rawBody = body; return this; }
    }

    public static Options options() {
        return new Options();
    }

    void remember(HttpResponse<?> response) {
        for (String header : response.headers().allValues("Set-Cookie")) {
            String[] parts = header.split(";");
            String pair = parts[0];
            int i = pair.indexOf('=');
            String name = pair.substring(0, i).strip();
            String value = URLDecoder.decode(pair.substring(i + 1), StandardCharsets.UTF_8);
            boolean expired = false;
            for (int k = 1; k < parts.length; k++) {
                String a = parts[k].strip().toLowerCase();
                if (a.startsWith("max-age=0") || a.contains("expires=thu, 01 jan 1970")) expired = true;
            }
            if (expired || value.isEmpty()) cookies.remove(name);
            else cookies.put(name, value);
        }
    }

    public Response request(String method, String url, Options o) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        if (!method.equals("GET") && o.csrf) {
            if (!cookies.containsKey(Sessions.CSRF_COOKIE)) get("/auth/session/");
            headers.put("X-CSRFToken", cookies.get(Sessions.CSRF_COOKIE));
        }
        HttpRequest.BodyPublisher body = HttpRequest.BodyPublishers.noBody();
        if (o.rawBody != null) {
            headers.put("Content-Type", o.contentType);
            body = HttpRequest.BodyPublishers.ofString(o.rawBody);
        } else if (o.json != null) {
            headers.put("Content-Type", "application/json");
            body = HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(o.json));
        } else if (o.form != null) {
            String boundary = "----rentease" + UUID.randomUUID();
            headers.put("Content-Type", "multipart/form-data; boundary=" + boundary);
            body = HttpRequest.BodyPublishers.ofByteArray(multipart(o.form, boundary));
        }
        String cookie = cookies.entrySet().stream()
            .map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
            .collect(Collectors.joining("; "));
        if (!cookie.isEmpty()) headers.put("Cookie", cookie);
        headers.putAll(o.headers);
        String qs = o.query == null || o.query.isEmpty() ? "" : "?" + o.query.entrySet().stream()
            .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
            .collect(Collectors.joining("&"));
        return send(method, base + "/api" + url + qs, headers, body);
    }

    /** A request to any URL on the server (not just /api), with this client's cookies. */
    public Response raw(String method, String path, Map<String, String> headers) {
        Map<String, String> all = new LinkedHashMap<>(headers);
        return send(method, base + path, all, HttpRequest.BodyPublishers.noBody());
    }

    private Response send(String method, String url, Map<String, String> headers, HttpRequest.BodyPublisher body) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url)).method(method, body);
        headers.forEach((k, v) -> {
            if (!k.equalsIgnoreCase("Host")) builder.header(k, v);
        });
        try {
            HttpResponse<byte[]> response = HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
            remember(response);
            String text = new String(response.body(), StandardCharsets.UTF_8);
            JsonNode json = null;
            try {
                if (!text.isEmpty()) json = JSON.readTree(text);
            } catch (RuntimeException notJson) {
                json = null;
            }
            return new Response(response.statusCode(), json, text, response.headers(), response.body());
        } catch (IOException e) {
            throw new RuntimeException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        }
    }

    private static byte[] multipart(Map<String, Object> form, String boundary) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (Map.Entry<String, Object> field : form.entrySet()) {
            write(out, "--" + boundary + "\r\n");
            if (field.getValue() instanceof FilePart file) {
                write(out, "Content-Disposition: form-data; name=\"" + field.getKey() + "\"; filename=\"" + file.filename() + "\"\r\n");
                write(out, "Content-Type: " + file.contentType() + "\r\n\r\n");
                out.writeBytes(file.bytes());
                write(out, "\r\n");
            } else {
                write(out, "Content-Disposition: form-data; name=\"" + field.getKey() + "\"\r\n\r\n");
                write(out, String.valueOf(field.getValue()) + "\r\n");
            }
        }
        write(out, "--" + boundary + "--\r\n");
        return out.toByteArray();
    }

    private static void write(ByteArrayOutputStream out, String text) {
        out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
    }

    public Response get(String url) {
        return request("GET", url, options());
    }

    public Response get(String url, Map<String, String> query) {
        return request("GET", url, options().query(query));
    }

    public Response post(String url) {
        return request("POST", url, options().json(Map.of()));
    }

    public Response post(String url, Object json) {
        return request("POST", url, options().json(json));
    }

    public Response put(String url, Object json) {
        return request("PUT", url, options().json(json));
    }

    public Response delete(String url) {
        return request("DELETE", url, options());
    }

    /** multipart/form-data, as the React app sends for file uploads. */
    public Response postForm(String url, Map<String, Object> form) {
        return request("POST", url, options().form(form));
    }

    /** Sign in as `user` without a password (like Django's force_login). */
    public void login(Row user) {
        cookies.put(Sessions.SESSION_COOKIE, sessions.createSessionToken(user.id()));
    }

    public void logout() {
        cookies.remove(Sessions.SESSION_COOKIE);
    }
}
