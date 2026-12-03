package com.rentease.media;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.rentease.http.Json;
import com.rentease.http.UploadedFile;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Images kept in a private Supabase Storage bucket (created on first use if it doesn't exist),
 * through Supabase's Storage REST API with a server key: a secret key (sb_secret_...) or the
 * legacy service_role key. The bucket stays private: images are fetched here and sent on by
 * MediaController.
 */
public class SupabaseStorage implements MediaStorage {
    private static final Logger log = LoggerFactory.getLogger(SupabaseStorage.class);

    private final String api;
    private final String key;
    private final String bucket;
    private final JsonMapper mapper;
    private final HttpClient http;
    private volatile boolean ready;

    public SupabaseStorage(String url, String key, String bucket, JsonMapper mapper) {
        this.api = url.replaceAll("/+$", "") + "/storage/v1";
        this.key = key;
        this.bucket = bucket;
        this.mapper = mapper;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    }

    @Override
    public String kind() {
        return "supabase";
    }

    private HttpRequest.Builder request(String path) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(api + path))
            .timeout(Duration.ofSeconds(30)).header("apikey", key);
        // Supabase rejects the newer sb_secret_ keys as a Bearer token: they go in apikey alone.
        // Only the legacy service_role key is a JWT, and that one is also sent as Bearer.
        return isJwt(key) ? builder.header("Authorization", "Bearer " + key) : builder;
    }

    /** A legacy Supabase key: a JWT, three base64url parts whose header starts with "eyJ". */
    static boolean isJwt(String key) {
        return key.startsWith("eyJ") && key.split("\\.", -1).length == 3;
    }

    private static String encodePath(String relative) {
        return Arrays.stream(relative.split("/"))
            .map(part -> URLEncoder.encode(part, StandardCharsets.UTF_8).replace("+", "%20"))
            .collect(Collectors.joining("/"));
    }

    private HttpResponse<byte[]> send(HttpRequest request) throws IOException {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while talking to Supabase Storage", e);
        }
    }

    private String errorMessage(HttpResponse<byte[]> response) {
        String text = new String(response.body(), StandardCharsets.UTF_8);
        try {
            JsonNode node = mapper.readTree(text);
            if (node.hasNonNull("message")) return node.get("message").asString();
            if (node.hasNonNull("error")) return node.get("error").asString();
        } catch (RuntimeException ignored) {
            // not JSON
        }
        return text.isBlank() ? "HTTP " + response.statusCode() : text;
    }

    /** Make sure the bucket exists and is private. Runs once; tried again after a failure. */
    private synchronized void ensureBucket() throws IOException {
        if (ready) return;
        HttpResponse<byte[]> existing = send(request("/bucket/" + encodePath(bucket)).GET().build());
        if (existing.statusCode() == 200) {
            JsonNode data = mapper.readTree(existing.body());
            if (data.path("public").asBoolean(false)) {
                log.warn("Supabase Storage bucket \"{}\" is public. Make it private in the Supabase dashboard.", bucket);
            }
            ready = true;
            return;
        }
        String body = mapper.writeValueAsString(Json.obj(
            "id", bucket, "name", bucket, "public", false, "file_size_limit", "10MB"));
        HttpResponse<byte[]> created = send(request("/bucket").header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body)).build());
        if (created.statusCode() >= 300) {
            String message = errorMessage(created);
            if (!message.toLowerCase().contains("already exists")) {
                throw new IOException("Could not create the Supabase Storage bucket: " + message);
            }
        }
        ready = true;
    }

    @Override
    public String save(String folder, UploadedFile file) throws IOException {
        ensureBucket();
        String relative = MediaStorage.newPath(folder, file);
        String type = relative.substring(relative.lastIndexOf('.') + 1);
        HttpResponse<byte[]> response = send(request("/object/" + encodePath(bucket) + "/" + encodePath(relative))
            .header("Content-Type", ImageType.CONTENT_TYPES.get(type))
            .header("x-upsert", "false").header("cache-control", "max-age=3600")
            .POST(HttpRequest.BodyPublishers.ofByteArray(file.bytes())).build());
        if (response.statusCode() >= 300) {
            throw new IOException("Could not upload the image to Supabase Storage: " + errorMessage(response));
        }
        return relative;
    }

    @Override
    public void remove(String relative) {
        if (relative == null || !SAFE_PATH.matcher(relative).matches()) return;
        try {
            String body = mapper.writeValueAsString(Json.obj("prefixes", java.util.List.of(relative)));
            HttpResponse<byte[]> response = send(request("/object/" + encodePath(bucket))
                .header("Content-Type", "application/json")
                .method("DELETE", HttpRequest.BodyPublishers.ofString(body)).build());
            if (response.statusCode() >= 300) {
                log.error("Could not delete {} from Supabase Storage: {}", relative, errorMessage(response));
            }
        } catch (IOException e) {
            log.error("Could not delete {} from Supabase Storage: {}", relative, e.getMessage());
        }
    }

    @Override
    public Stored load(String relative) {
        if (relative == null || !SAFE_PATH.matcher(relative).matches()) return null;
        try {
            HttpResponse<byte[]> response = send(
                request("/object/" + encodePath(bucket) + "/" + encodePath(relative)).GET().build());
            if (response.statusCode() != 200) {
                if (response.statusCode() != 400 && response.statusCode() != 404) {
                    log.error("Could not load {} from Supabase Storage: {}", relative, errorMessage(response));
                }
                return null;
            }
            String type = relative.substring(relative.lastIndexOf('.') + 1);
            // Each upload gets a new random name, so a file never changes: browsers may keep it.
            return new Stored(response.body(), ImageType.CONTENT_TYPES.get(type), "private, max-age=604800, immutable");
        } catch (IOException e) {
            log.error("Could not load {} from Supabase Storage: {}", relative, e.getMessage());
            return null;
        }
    }
}
