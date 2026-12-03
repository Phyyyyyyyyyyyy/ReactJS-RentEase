package com.rentease;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.rentease.support.ApiTest;
import com.rentease.support.Response;

/** Port of the "built React page" part of backend/test/security.test.js, against a stand-in build. */
class BuiltPageTest extends ApiTest {
    static final Path DIST;

    static {
        try {
            DIST = Files.createTempDirectory("rentease-dist-");
            Files.writeString(DIST.resolve("index.html"),
                "<html><head><script>window.theme = 1;</script></head><body></body></html>");
            DIST.toFile().deleteOnExit();
            DIST.resolve("index.html").toFile().deleteOnExit();
        } catch (IOException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void frontend(DynamicPropertyRegistry registry) {
        registry.add("rentease.env.FRONTEND_DIST", DIST::toString);
    }

    @Test
    @DisplayName("only runs scripts from the site itself (Content-Security-Policy)")
    void contentSecurityPolicy() {
        Response response = client.raw("GET", "/dashboard/tenant", Map.of());
        assertThat(response.status()).isEqualTo(200);
        assertThat(response.text()).contains("window.theme = 1;");
        String csp = response.header("content-security-policy");
        assertThat(csp).containsPattern("script-src 'self' 'sha256-[A-Za-z0-9+/=]+'");
        assertThat(csp).doesNotContainPattern("script-src[^;]*unsafe-inline");
        assertThat(csp).contains("frame-ancestors 'none'");
    }

    @Test
    @DisplayName("unknown API paths are JSON 404s, not the page")
    void apiNotThePage() {
        Response response = client.raw("GET", "/api/nothing-here/", Map.of());
        assertThat(response.status()).isEqualTo(404);
        assertThat(response.header("content-type")).startsWith("application/json");
    }
}
