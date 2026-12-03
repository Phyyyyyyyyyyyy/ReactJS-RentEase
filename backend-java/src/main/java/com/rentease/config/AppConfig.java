package com.rentease.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Settings, read from environment variables and the optional backend-java/.env file
 * (see .env.example). Never commit the real .env. Same variable names as the Node backend.
 *
 * .env files, in order: backend-java/.env (local development), then the repo root and
 * /etc/secrets, where Render puts a "Secret File" named .env. Variables already set in
 * the environment win, and an earlier file wins over a later one.
 */
public final class AppConfig {

    /** Asia/Manila is UTC+8 all year (no daylight saving time). */
    public static final int TIME_ZONE_OFFSET_HOURS = 8;

    private final Map<String, String> env;
    public final Path backendDir;
    public final List<Path> envFiles;

    public final boolean onRender;
    /** DEBUG=true adds the error's message to 500 responses (local development only). */
    public final boolean debug;
    public final String host;
    public final int port;
    /** PostgreSQL (Supabase) when set, otherwise an embedded PostgreSQL in data/. */
    public final String databaseUrl;
    public final Path embeddedDataDir;
    public final int embeddedPort;
    /** Sites allowed to send requests that change data (the Vite dev server). */
    public final List<String> trustedOrigins;
    public final boolean secureCookies;
    /** Number of proxies in front of the app (1 on Render), so rate limits see real addresses. */
    public final int trustProxy;
    public final boolean seedDemoData;
    public final String supabaseUrl;
    public final String supabaseServiceKey;
    public final String supabaseBucket;
    public final Path mediaDir;
    public final Path frontendDist;

    private AppConfig(Map<String, String> env, Path backendDir, List<Path> envFiles) {
        this.env = env;
        this.backendDir = backendDir;
        this.envFiles = envFiles;
        onRender = flag(get("RENDER"), false);
        debug = flag(get("DEBUG"), false);
        host = or(get("HOST"), onRender ? "0.0.0.0" : "127.0.0.1");
        port = intOr(get("PORT"), 8000);
        databaseUrl = or(get("DATABASE_URL"), "");
        embeddedDataDir = path(get("EMBEDDED_DB_DIR"), backendDir.resolve("data").resolve("postgres"));
        embeddedPort = intOr(get("EMBEDDED_DB_PORT"), 54329);
        trustedOrigins = list(get("CSRF_TRUSTED_ORIGINS"), "http://localhost:5173,http://127.0.0.1:5173");
        secureCookies = flag(get("COOKIE_SECURE"), onRender);
        trustProxy = intOr(get("TRUST_PROXY"), onRender ? 1 : 0);
        seedDemoData = flag(get("SEED_DEMO_DATA"), false);
        supabaseUrl = or(get("SUPABASE_URL"), "");
        // SUPABASE_SECRET_KEY is the name Supabase's dashboard now gives the sb_secret_ key.
        supabaseServiceKey = or(get("SUPABASE_SERVICE_KEY"), or(get("SUPABASE_SECRET_KEY"), ""));
        supabaseBucket = or(get("SUPABASE_BUCKET"), "rentease-media");
        mediaDir = path(get("MEDIA_DIR"), backendDir.resolve("media"));
        frontendDist = path(get("FRONTEND_DIST"), backendDir.resolve("..").resolve("frontend").resolve("dist").normalize());
    }

    /** Settings from the real environment plus the .env files. */
    public static AppConfig load() {
        return load(System.getenv(), backendDir());
    }

    /** Settings from `environment` (tests pass their own) plus the .env files in `backendDir`. */
    public static AppConfig load(Map<String, String> environment, Path backendDir) {
        Map<String, String> merged = new HashMap<>(environment);
        List<Path> files = new ArrayList<>();
        for (Path file : List.of(backendDir.resolve(".env"), backendDir.resolve("..").resolve(".env").normalize(),
                Path.of("/etc/secrets/.env"))) {
            if (!Files.isRegularFile(file)) continue;
            files.add(file);
            readEnvFile(file).forEach(merged::putIfAbsent);
        }
        return new AppConfig(merged, backendDir, files);
    }

    /** Settings from `environment` only, ignoring the real environment and .env files (tests). */
    public static AppConfig isolated(Map<String, String> environment, Path backendDir) {
        return new AppConfig(new HashMap<>(environment), backendDir, List.of());
    }

    /** backend-java/: the working directory, or its backend-java/ folder when started from the repo root. */
    public static Path backendDir() {
        String home = System.getenv("RENTEASE_HOME");
        if (home != null && !home.isBlank()) return Path.of(home).toAbsolutePath().normalize();
        Path cwd = Path.of("").toAbsolutePath();
        if (Files.isRegularFile(cwd.resolve("pom.xml")) || Files.isRegularFile(cwd.resolve("mvnw"))) return cwd;
        Path child = cwd.resolve("backend-java");
        return Files.isDirectory(child) ? child : cwd;
    }

    /** A raw setting (environment first, then .env files), or null. */
    public String get(String name) {
        return env.get(name);
    }

    /** KEY=value lines; # comments, `export ` prefixes and surrounding quotes are allowed. */
    static Map<String, String> readEnvFile(Path file) {
        Map<String, String> values = new HashMap<>();
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return values;
        }
        for (String line : lines) {
            String s = line.strip();
            if (s.isEmpty() || s.startsWith("#")) continue;
            if (s.startsWith("export ")) s = s.substring(7).strip();
            int eq = s.indexOf('=');
            if (eq <= 0) continue;
            String key = s.substring(0, eq).strip();
            String value = s.substring(eq + 1).strip();
            if (value.length() >= 2 && (value.startsWith("\"") && value.endsWith("\"") || value.startsWith("'") && value.endsWith("'"))) {
                boolean doubleQuoted = value.startsWith("\"");
                value = value.substring(1, value.length() - 1);
                if (doubleQuoted) value = value.replace("\\n", "\n");
            } else {
                int hash = value.indexOf(" #");
                if (hash >= 0) value = value.substring(0, hash).strip();
            }
            values.putIfAbsent(key, value);
        }
        return values;
    }

    private static boolean flag(String value, boolean fallback) {
        if (value == null || value.isEmpty()) return fallback;
        return Arrays.asList("1", "true", "yes").contains(value.toLowerCase(Locale.ROOT));
    }

    private static String or(String value, String fallback) {
        return value == null || value.isEmpty() ? fallback : value;
    }

    private static int intOr(String value, int fallback) {
        try {
            return value == null || value.isBlank() ? fallback : Integer.parseInt(value.strip());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static Path path(String value, Path fallback) {
        return value == null || value.isBlank() ? fallback.toAbsolutePath().normalize() : Path.of(value).toAbsolutePath().normalize();
    }

    private static List<String> list(String value, String fallback) {
        return Arrays.stream((value == null ? fallback : value).split(",")).map(String::strip).filter(s -> !s.isEmpty()).toList();
    }
}
