package com.rentease;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.rentease.db.Row;
import com.rentease.support.ApiTest;
import com.rentease.support.Client.FilePart;
import com.rentease.support.Response;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * Port of backend/test/storage.test.js: images kept in Supabase Storage (used on Render, whose
 * own disk is wiped on restart). The server talks to a small in-memory fake of the Storage API.
 */
class StorageTest extends ApiTest {
    static final byte[] PNG = HexFormat.of().parseHex("89504e470d0a1a0a0000000d49484452000000010000000108060000001f15c489");

    record StoredObject(byte[] body, String type) {}

    /** Kept for the whole class: the app remembers that the bucket exists. */
    static final Map<String, Boolean> BUCKETS = new ConcurrentHashMap<>();
    static final List<String> CALLS = new CopyOnWriteArrayList<>();
    static final Map<String, StoredObject> OBJECTS = new ConcurrentHashMap<>();
    static final HttpServer FAKE;

    static {
        try {
            FAKE = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new ExceptionInInitializerError(e);
        }
        FAKE.createContext("/", StorageTest::handle);
        FAKE.start();
    }

    /** A made-up key in the format of Supabase's secret keys (not a JWT). */
    static final String KEY = "sb_secret_fakeTestKey_0123456789";

    @DynamicPropertySource
    static void supabase(DynamicPropertyRegistry registry) {
        registry.add("rentease.env.SUPABASE_URL", () -> "http://127.0.0.1:" + FAKE.getAddress().getPort());
        // The name Supabase's dashboard gives this key; SUPABASE_SERVICE_KEY works too.
        registry.add("rentease.env.SUPABASE_SECRET_KEY", () -> KEY);
        registry.add("rentease.env.SUPABASE_BUCKET", () -> "media");
    }

    /** Just enough of the Supabase Storage API: buckets, upload, download, delete. */
    static void handle(HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod();
        String route = ex.getRequestURI().getPath().replaceFirst("^/storage/v1", "");
        CALLS.add(method + " " + route);
        // Like Supabase: a secret key belongs in apikey, and is refused as a Bearer token.
        if (!KEY.equals(ex.getRequestHeaders().getFirst("apikey"))) {
            reply(ex, 401, "application/json", "{\"message\":\"Invalid API key\"}".getBytes());
            return;
        }
        if (ex.getRequestHeaders().containsKey("Authorization")) {
            reply(ex, 403, "application/json", "{\"statusCode\":\"403\",\"error\":\"Unauthorized\",\"message\":\"Invalid Compact JWS\"}".getBytes());
            return;
        }
        byte[] body;
        try (InputStream in = ex.getRequestBody()) {
            body = in.readAllBytes();
        }
        String text = new String(body, StandardCharsets.UTF_8);
        Matcher m;
        if (method.equals("GET") && (m = Pattern.compile("^/bucket/([^/]+)$").matcher(route)).matches()) {
            if (BUCKETS.containsKey(m.group(1))) {
                reply(ex, 200, "application/json", ("{\"name\":\"" + m.group(1) + "\",\"public\":" + BUCKETS.get(m.group(1)) + "}").getBytes());
            } else {
                reply(ex, 400, "application/json", "{\"statusCode\":\"404\",\"error\":\"not_found\",\"message\":\"Bucket not found\"}".getBytes());
            }
        } else if (method.equals("POST") && route.equals("/bucket")) {
            Matcher name = Pattern.compile("\"name\"\\s*:\\s*\"([^\"]+)\"").matcher(text);
            name.find();
            BUCKETS.put(name.group(1), text.matches("(?s).*\"public\"\\s*:\\s*true.*"));
            reply(ex, 200, "application/json", ("{\"name\":\"" + name.group(1) + "\"}").getBytes());
        } else if (method.equals("POST") && (m = Pattern.compile("^/object/(.+)$").matcher(route)).matches()) {
            OBJECTS.put(m.group(1), new StoredObject(body, ex.getRequestHeaders().getFirst("Content-Type")));
            reply(ex, 200, "application/json", ("{\"Key\":\"" + m.group(1) + "\"}").getBytes());
        } else if (method.equals("GET") && (m = Pattern.compile("^/object/(.+)$").matcher(route)).matches()) {
            StoredObject object = OBJECTS.get(m.group(1));
            if (object != null) reply(ex, 200, object.type(), object.body());
            else reply(ex, 400, "application/json", "{\"statusCode\":\"404\",\"error\":\"not_found\",\"message\":\"Object not found\"}".getBytes());
        } else if (method.equals("DELETE") && (m = Pattern.compile("^/object/([^/]+)$").matcher(route)).matches()) {
            Matcher prefix = Pattern.compile("\"([^\"]+)\"").matcher(text.replaceFirst("^\\{\\s*\"prefixes\"\\s*:", ""));
            while (prefix.find()) OBJECTS.remove(m.group(1) + "/" + prefix.group(1));
            reply(ex, 200, "application/json", "[]".getBytes());
        } else {
            reply(ex, 500, "application/json", ("{\"message\":\"unexpected " + method + " " + route + "\"}").getBytes());
        }
    }

    static void reply(HttpExchange ex, int status, String type, byte[] body) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        ex.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) ex.getResponseBody().write(body);
        ex.close();
    }

    Row user;

    @BeforeEach
    void signIn() {
        OBJECTS.clear();
        user = makeUser("alice", "owner");
        client.login(user);
    }

    Response upload(Object... fields) {
        Map<String, Object> form = map("first_name", "A", "last_name", "B", "email", "alice@example.com");
        form.putAll(map(fields));
        return client.postForm("/profile/", form);
    }

    static String key(String url) {
        return "media/" + url.replace("/media/", "");
    }

    @Test
    @DisplayName("uploads to a private bucket and serves the image back")
    void uploadsAndServes() {
        Response response = upload("gcash_qr", new FilePart("qr.png", PNG), "gcash_number", "09171234567", "gcash_name", "Alice B");
        assertThat(response.status()).isEqualTo(200);
        String url = response.str("user.gcash_qr");
        assertThat(url).matches("^/media/gcash_qr/qr_[0-9a-f]+\\.png$");

        assertThat(BUCKETS).containsExactly(Map.entry("media", false));
        assertThat(OBJECTS).containsKey(key(url));
        assertThat(OBJECTS.get(key(url)).type()).isEqualTo("image/png");

        Response image = client.raw("GET", url, Map.of());
        assertThat(image.status()).isEqualTo(200);
        assertThat(image.header("content-type")).isEqualTo("image/png");
        assertThat(image.text().getBytes(StandardCharsets.ISO_8859_1).length).isPositive();
        assertThat(reload("users", user).str("gcash_qr")).isEqualTo(url.replace("/media/", ""));
    }

    @Test
    @DisplayName("creates the bucket only once")
    void bucketOnce() {
        upload("profile_photo", new FilePart("a.png", PNG));
        upload("profile_photo", new FilePart("b.png", PNG));
        assertThat(CALLS.stream().filter(c -> c.equals("POST /bucket")).count()).isEqualTo(1);
    }

    @Test
    @DisplayName("deletes the old image when it is replaced or cleared")
    void deletesOldImage() {
        String first = upload("profile_photo", new FilePart("one.png", PNG)).str("user.photo");
        String second = upload("profile_photo", new FilePart("two.png", PNG)).str("user.photo");
        assertThat(OBJECTS).doesNotContainKey(key(first)).containsKey(key(second));
        upload("profile_photo-clear", "on");
        assertThat(OBJECTS).isEmpty();
    }

    @Test
    @DisplayName("answers 404 for missing images and paths it never creates")
    void missingAndUnsafePaths() {
        for (String path : List.of("/media/gcash_qr/missing_00.png", "/media/gcash_qr/x.html", "/media/gcash_qr%2F..%2F..%2Fsecret.png")) {
            assertThat(client.raw("GET", path, Map.of()).status()).as(path).isEqualTo(404);
        }
        assertThat(CALLS).noneMatch(c -> c.contains(".env") || c.contains(".html") || c.contains(".."));
    }
}
