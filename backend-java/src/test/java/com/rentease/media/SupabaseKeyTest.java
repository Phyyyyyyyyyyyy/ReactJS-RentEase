package com.rentease.media;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.rentease.config.AppConfig;

/** Which Supabase server keys are sent as a Bearer token, and the names the key is read from. */
class SupabaseKeyTest {
    @Test
    @DisplayName("treats only the legacy JWT key as a Bearer token")
    void jwtDetection() {
        // A made-up JWT: {"alg":"HS256","typ":"JWT"}.{"role":"service_role"}.signature
        assertThat(SupabaseStorage.isJwt("eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJyb2xlIjoic2VydmljZV9yb2xlIn0.c2lnbmF0dXJl")).isTrue();
        assertThat(SupabaseStorage.isJwt("sb_secret_fakeTestKey_0123456789")).isFalse();
        assertThat(SupabaseStorage.isJwt("eyJhbGciOiJIUzI1NiJ9.only-two-parts")).isFalse();
        assertThat(SupabaseStorage.isJwt("secret")).isFalse();
    }

    @Test
    @DisplayName("reads the key from SUPABASE_SERVICE_KEY, or else SUPABASE_SECRET_KEY")
    void keyNames() {
        Path dir = Path.of(".");
        assertThat(AppConfig.isolated(Map.of("SUPABASE_SECRET_KEY", "sb_secret_a"), dir).supabaseServiceKey)
            .isEqualTo("sb_secret_a");
        assertThat(AppConfig.isolated(Map.of("SUPABASE_SERVICE_KEY", "first", "SUPABASE_SECRET_KEY", "second"), dir).supabaseServiceKey)
            .isEqualTo("first");
        assertThat(AppConfig.isolated(Map.of("SUPABASE_SERVICE_KEY", "", "SUPABASE_SECRET_KEY", "sb_secret_b"), dir).supabaseServiceKey)
            .isEqualTo("sb_secret_b");
        assertThat(AppConfig.isolated(Map.of(), dir).supabaseServiceKey).isEmpty();
    }
}
