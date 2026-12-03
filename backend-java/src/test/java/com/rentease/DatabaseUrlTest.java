package com.rentease;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.rentease.config.DatabaseConfig;
import com.rentease.config.DatabaseConfig.JdbcSettings;

/** Port of backend/test/ssl-settings.test.js and the URL checks in postgres.test.js. */
class DatabaseUrlTest {
    static final String POOLER = "postgresql://postgres.abc:secret123@aws-1-ap-south-1.pooler.supabase.com:5432/postgres";

    static Map<String, String> params(JdbcSettings s) {
        String query = URI.create(s.url().substring("jdbc:".length())).getRawQuery();
        Map<String, String> params = new LinkedHashMap<>();
        if (query != null) {
            Arrays.stream(query.split("&")).forEach(p -> {
                int eq = p.indexOf('=');
                params.put(p.substring(0, eq), java.net.URLDecoder.decode(p.substring(eq + 1), java.nio.charset.StandardCharsets.UTF_8));
            });
        }
        return params;
    }

    @Test
    @DisplayName("accepts Supabase session pooler and direct PostgreSQL URIs")
    void acceptsSupabaseUris() {
        String pooler = "postgresql://postgres.example:demo%40password@aws-0-region.pooler.supabase.com:5432/postgres";
        String direct = "postgresql://postgres:demo%40password@db.example.supabase.co/postgres";
        JdbcSettings p = DatabaseConfig.jdbcSettings(pooler, null);
        assertThat(p.url()).startsWith("jdbc:postgresql://aws-0-region.pooler.supabase.com:5432/postgres");
        assertThat(p.user()).isEqualTo("postgres.example");
        assertThat(p.password()).isEqualTo("demo@password");
        assertThat(DatabaseConfig.jdbcSettings(direct, null).url()).startsWith("jdbc:postgresql://db.example.supabase.co:5432/postgres");
        assertThatThrownBy(() -> DatabaseConfig.jdbcSettings(direct.replace("demo%40password", "[YOUR-PASSWORD]"), null))
            .hasMessageContaining("password placeholder");
        assertThatThrownBy(() -> DatabaseConfig.jdbcSettings(direct.replace("%40", "%zz"), null)).hasMessageContaining("URI is malformed");
    }

    @Test
    @DisplayName("encrypts Supabase connections without needing Supabase’s CA (avoids \"self-signed certificate\")")
    void encryptsWithoutCa() {
        assertThat(params(DatabaseConfig.jdbcSettings(POOLER, null))).containsEntry("sslmode", "require").doesNotContainKey("sslrootcert");
    }

    @Test
    @DisplayName("drops sslmode from the URI so it can’t switch strict checking back on")
    void dropsSslmode() {
        assertThat(params(DatabaseConfig.jdbcSettings(POOLER + "?sslmode=verify-full", null))).containsEntry("sslmode", "require");
    }

    @Test
    @DisplayName("verifies the certificate when DATABASE_CA_CERT is set")
    void verifiesWithCa() throws Exception {
        String pem = "-----BEGIN CERTIFICATE-----\nABC\n-----END CERTIFICATE-----";
        Map<String, String> p = params(DatabaseConfig.jdbcSettings(POOLER, pem));
        assertThat(p).containsEntry("sslmode", "verify-full");
        assertThat(Files.readString(Path.of(p.get("sslrootcert")))).isEqualTo(pem);
    }

    @Test
    @DisplayName("leaves verify-full with sslrootcert in the URI to the driver")
    void keepsVerifyFull() {
        Map<String, String> p = params(DatabaseConfig.jdbcSettings(POOLER + "?sslmode=verify-full&sslrootcert=/etc/secrets/supabase.crt", null));
        assertThat(p).containsEntry("sslmode", "verify-full").containsEntry("sslrootcert", "/etc/secrets/supabase.crt");
    }

    @Test
    @DisplayName("uses no TLS for a local database")
    void localWithoutTls() {
        assertThat(params(DatabaseConfig.jdbcSettings("postgresql://me:pw@localhost:5432/rentease", null))).containsEntry("sslmode", "disable");
    }

    @Test
    @DisplayName("turns off server-side prepared statements on Supabase's transaction pooler")
    void transactionPooler() {
        assertThat(params(DatabaseConfig.jdbcSettings(POOLER.replace(":5432", ":6543"), null))).containsEntry("prepareThreshold", "0");
    }
}
