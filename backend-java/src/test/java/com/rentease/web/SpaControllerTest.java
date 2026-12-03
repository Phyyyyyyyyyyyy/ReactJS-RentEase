package com.rentease.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class SpaControllerTest {
    static String hash(String script) throws Exception {
        return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(script.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    @DisplayName("hashes the inline script as the browser does, with CRLF line endings turned into LF")
    void crlfIndexHtml() throws Exception {
        String lf = "\n  window.theme = 1;\n";
        String csp = SpaController.contentSecurityPolicy("<html><head><script>" + lf.replace("\n", "\r\n") + "</script></head></html>");
        assertThat(csp).contains("script-src 'self' 'sha256-" + hash(lf) + "'");
        assertThat(SpaController.contentSecurityPolicy("<script>" + lf + "</script>")).contains("'sha256-" + hash(lf) + "'");
    }
}
