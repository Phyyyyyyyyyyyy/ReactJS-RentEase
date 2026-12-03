package com.rentease.config;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;

/**
 * The database: PostgreSQL at DATABASE_URL (Supabase in production), or, when it is not set,
 * a real PostgreSQL that this app starts itself in backend-java/data/postgres (nothing to install).
 */
@Configuration
public class DatabaseConfig {
    private static final Logger log = LoggerFactory.getLogger(DatabaseConfig.class);

    /** Every setting name, for tests that set one with a `rentease.env.NAME` property. */
    static final java.util.List<String> SETTINGS = java.util.List.of(
        "RENDER", "DEBUG", "HOST", "PORT", "CSRF_TRUSTED_ORIGINS", "COOKIE_SECURE", "TRUST_PROXY", "SEED_DEMO_DATA",
        "SUPABASE_URL", "SUPABASE_SERVICE_KEY", "SUPABASE_SECRET_KEY", "SUPABASE_BUCKET", "MEDIA_DIR", "FRONTEND_DIST");

    /**
     * The settings. Tests (rentease.test-database=true) never read the real environment or .env
     * files, so they can't reach the live database or Supabase Storage: they keep images in a
     * temporary folder, and set anything else with `rentease.env.NAME` properties.
     */
    @Bean
    public AppConfig appConfig(@Value("${rentease.test-database:false}") boolean testDatabase,
            org.springframework.core.env.Environment spring) throws IOException {
        if (!testDatabase) return AppConfig.load();
        java.util.Map<String, String> env = new java.util.HashMap<>();
        env.put("MEDIA_DIR", Files.createTempDirectory("rentease-media-").toString());
        for (String name : SETTINGS) {
            String value = spring.getProperty("rentease.env." + name);
            if (value != null) env.put(name, value);
        }
        return AppConfig.isolated(env, AppConfig.backendDir());
    }

    /** Started only when DATABASE_URL is empty; stopped when the app stops. */
    @Bean(destroyMethod = "close")
    public LocalPostgres localPostgres(AppConfig config, @Value("${rentease.test-database:false}") boolean testDatabase) throws IOException {
        if (!config.databaseUrl.isBlank() && !testDatabase) return new LocalPostgres(null);
        EmbeddedPostgres.Builder builder = EmbeddedPostgres.builder()
            .setServerConfig("timezone", "UTC")
            .setServerConfig("max_connections", "50")
            // UTF-8 whatever the PC's language settings are (Windows would pick a code page without ₱).
            .setLocaleConfig("encoding", "UTF8")
            .setLocaleConfig("locale", "C");
        if (testDatabase) {
            builder.setCleanDataDirectory(true); // a fresh throwaway database on a free port
        } else {
            Files.createDirectories(config.embeddedDataDir);
            builder.setDataDirectory(config.embeddedDataDir).setCleanDataDirectory(false).setPort(config.embeddedPort);
        }
        return new LocalPostgres(builder.start());
    }

    @Bean(destroyMethod = "close")
    public HikariDataSource dataSource(AppConfig config, LocalPostgres local) {
        HikariConfig hikari = new HikariConfig();
        hikari.setPoolName("rentease");
        hikari.setMaximumPoolSize(10);
        hikari.setConnectionTimeout(10_000);
        if (local.postgres() != null) {
            hikari.setDataSource(local.postgres().getPostgresDatabase());
        } else {
            JdbcSettings settings = jdbcSettings(config.databaseUrl, config.get("DATABASE_CA_CERT"));
            hikari.setJdbcUrl(settings.url());
            hikari.setUsername(settings.user());
            hikari.setPassword(settings.password());
        }
        return new HikariDataSource(hikari);
    }

    /** Where the data lives, for the startup log (never includes the password). */
    public static String describe(AppConfig config, DataSource ignored) {
        return config.databaseUrl.isBlank() ? "local PostgreSQL in " + config.embeddedDataDir : "PostgreSQL (DATABASE_URL)";
    }

    public record LocalPostgres(EmbeddedPostgres postgres) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            if (postgres != null) postgres.close();
        }
    }

    public record JdbcSettings(String url, String user, String password) {}

    /** Remove spaces, line breaks, and quotes that often sneak in when pasting a URL. */
    public static String cleanDatabaseUrl(String url) {
        String s = url == null ? "" : url.strip();
        if (s.length() >= 2 && (s.startsWith("'") && s.endsWith("'") || s.startsWith("\"") && s.endsWith("\""))) {
            s = s.substring(1, s.length() - 1).strip();
        }
        return s;
    }

    private static IllegalStateException problem(String reason) {
        return new IllegalStateException("DATABASE_URL is not a valid PostgreSQL connection string: " + reason + "\n"
            + "Copy the URI from Supabase (Connect > Session pooler) and URL-encode reserved characters in the database password.");
    }

    /**
     * Turn a postgresql:// URI into JDBC settings, with the same TLS rules as the Node backend:
     * local databases without TLS; DATABASE_CA_CERT (PEM) or sslmode=verify-full/verify-ca with
     * sslrootcert verify the server; otherwise the connection is encrypted but the certificate is
     * not checked (Supabase's pooler uses its own CA).
     */
    public static JdbcSettings jdbcSettings(String rawUrl, String caCert) {
        String url = cleanDatabaseUrl(rawUrl);
        if (!Pattern.compile("^postgres(?:ql)?://").matcher(url).find()) throw problem("it must start with postgresql://");
        if (Pattern.compile("\\[YOUR-(?:DATABASE-)?PASSWORD\\]", Pattern.CASE_INSENSITIVE).matcher(url).find()) {
            throw problem("replace the database password placeholder.");
        }
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException e) {
            throw problem("the URI is malformed.");
        }
        String userInfo = uri.getRawUserInfo();
        String path = uri.getRawPath();
        if (uri.getRawFragment() != null || uri.getHost() == null || userInfo == null || userInfo.isEmpty()
                || path == null || !path.matches("^/[^/]+$")) {
            throw problem("include the database user, host, and name without a URL fragment.");
        }
        int colon = userInfo.indexOf(':');
        String user = decode(colon < 0 ? userInfo : userInfo.substring(0, colon));
        String password = colon < 0 ? "" : decode(userInfo.substring(colon + 1));
        if (password.isEmpty()) throw problem("it has no database password.");

        Map<String, String> params = new LinkedHashMap<>();
        if (uri.getRawQuery() != null) {
            for (String pair : uri.getRawQuery().split("&")) {
                if (pair.isEmpty()) continue;
                int eq = pair.indexOf('=');
                params.put(decode(eq < 0 ? pair : pair.substring(0, eq)), eq < 0 ? "" : decode(pair.substring(eq + 1)));
            }
        }
        String host = uri.getHost();
        int port = uri.getPort() > 0 ? uri.getPort() : 5432;
        boolean local = List.of("localhost", "127.0.0.1", "[::1]", "::1").contains(host.toLowerCase(Locale.ROOT));
        String mode = params.get("sslmode");
        boolean verifyWithFile = params.containsKey("sslrootcert") && ("verify-full".equals(mode) || "verify-ca".equals(mode));
        if (!verifyWithFile) {
            for (String key : List.of("sslmode", "sslrootcert", "sslcert", "sslkey", "ssl", "uselibpqcompat")) params.remove(key);
            if (local) {
                params.put("sslmode", "disable");
            } else if (caCert != null && !caCert.isBlank()) {
                params.put("sslmode", "verify-full");
                params.put("sslrootcert", writeCaCert(caCert.replace("\\n", "\n")));
            } else {
                params.put("sslmode", "require"); // encrypted, certificate not checked against public CAs
            }
        }
        // Supabase's transaction pooler (port 6543) can't keep server-side prepared statements.
        if (port == 6543) params.putIfAbsent("prepareThreshold", "0");
        String query = params.entrySet().stream()
            .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
            .collect(Collectors.joining("&"));
        String hostPart = host.contains(":") && !host.startsWith("[") ? "[" + host + "]" : host;
        return new JdbcSettings("jdbc:postgresql://" + hostPart + ":" + port + path + (query.isEmpty() ? "" : "?" + query), user, password);
    }

    private static String decode(String s) {
        try {
            return URLDecoder.decode(s.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw problem("the URI is malformed.");
        }
    }

    private static String writeCaCert(String pem) {
        try {
            Path file = Files.createTempFile("rentease-db-ca", ".pem");
            Files.writeString(file, pem);
            file.toFile().deleteOnExit();
            return file.toString();
        } catch (IOException e) {
            log.warn("Could not write DATABASE_CA_CERT to a temporary file: {}", e.getMessage());
            throw new IllegalStateException("Could not use DATABASE_CA_CERT.", e);
        }
    }
}
