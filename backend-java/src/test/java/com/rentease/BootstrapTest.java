package com.rentease;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.rentease.auth.Passwords;
import com.rentease.db.Row;
import com.rentease.domain.Bootstrap;
import com.rentease.domain.Seed;
import com.rentease.support.ApiTest;
import com.rentease.support.Response;

/** Port of backend/test/bootstrap.test.js, plus the demo data. */
class BootstrapTest extends ApiTest {
    static final String STRONG = "Sunrise-Lahug-2026!";

    @Autowired
    Bootstrap bootstrap;
    @Autowired
    Seed seed;

    Row find(String username) {
        return db.get("SELECT * FROM users WHERE username = ?", username);
    }

    @Test
    @DisplayName("admin account: does nothing when not configured")
    void notConfigured() {
        assertThat(bootstrap.ensureAdmin(null, null, null)).isNull();
        assertThat(count("SELECT COUNT(*) AS n FROM users")).isZero();
    }

    @Test
    @DisplayName("admin account: creates the admin account, then signs in with it")
    void creates() {
        assertThat(bootstrap.ensureAdmin("reuben", "Reuben@Example.com", STRONG)).contains("created");
        Row admin = find("reuben");
        assertThat(List.of(admin.str("role"), admin.str("email"))).containsExactly("admin", "reuben@example.com");
        assertThat(admin.num("is_active")).isEqualTo(1);
        Response response = client.post("/auth/login/", Map.of("username", "reuben", "password", STRONG));
        assertThat(response.status()).isEqualTo(200);
        assertThat(response.str("user.role")).isEqualTo("admin");
    }

    @Test
    @DisplayName("admin account: resets an existing account’s password, re-activates it, makes it Admin, and ends its old sessions")
    void resetsExisting() {
        Row old = makeUser("reuben", "tenant");
        db.run("UPDATE users SET is_active = 0 WHERE id = ?", old.id());
        sessions.createSessionToken(old.id());
        assertThat(bootstrap.ensureAdmin("Reuben", null, STRONG)).contains("is ready");
        Row fresh = find("reuben");
        assertThat(fresh.str("role")).isEqualTo("admin");
        assertThat(fresh.num("is_active")).isEqualTo(1);
        assertThat(Passwords.check(STRONG, fresh.str("password"))).isTrue();
        assertThat(count("SELECT COUNT(*) AS n FROM sessions WHERE user_id = ?", old.id())).isZero();
    }

    @Test
    @DisplayName("admin account: doesn't sign the admin out on a restart when nothing changed")
    void restartKeepsSessions() {
        bootstrap.ensureAdmin("reuben", "r@example.com", STRONG);
        Row admin = find("reuben");
        sessions.createSessionToken(admin.id());
        assertThat(bootstrap.ensureAdmin("reuben", "r@example.com", STRONG)).endsWith("is ready.");
        assertThat(count("SELECT COUNT(*) AS n FROM sessions WHERE user_id = ?", admin.id())).isEqualTo(1);
    }

    @Test
    @DisplayName("admin account: refuses weak passwords, bad usernames, and missing or taken emails")
    void refusesBadSettings() {
        assertThat(bootstrap.ensureAdmin("reuben", "r@example.com", "12345678")).contains("was not used");
        assertThat(bootstrap.ensureAdmin("bad name!", "r@example.com", STRONG)).contains("ADMIN_USERNAME");
        assertThat(bootstrap.ensureAdmin("reuben", null, STRONG)).contains("ADMIN_EMAIL is missing");
        makeUser("someone", "tenant");
        assertThat(bootstrap.ensureAdmin("reuben", "someone@example.com", STRONG)).contains("already belongs");
        assertThat(find("reuben")).isNull();
    }

    @Test
    @DisplayName("demo data: one account per role, three properties, a pending application; safe to run again")
    void demoData() {
        seed.seedUsers(Seed.DEMO_PASSWORD, line -> {});
        seed.seedProperties(Seed.DEMO_PASSWORD, line -> {});
        seed.seedProperties(Seed.DEMO_PASSWORD, line -> {}); // skips what exists
        assertThat(count("SELECT COUNT(*) AS n FROM users")).isEqualTo(4);
        assertThat(count("SELECT COUNT(*) AS n FROM properties")).isEqualTo(3);
        assertThat(count("SELECT COUNT(*) AS n FROM units")).isEqualTo(7);
        assertThat(count("SELECT COUNT(*) AS n FROM applications WHERE status = 'pending'")).isEqualTo(1);
        assertThat(db.get("""
            SELECT m.username FROM properties p JOIN users m ON m.id = p.manager_id WHERE p.name = 'Cebu City Residences'""")
            .str("username")).isEqualTo("manager");
        assertThat(client.post("/auth/login/", Map.of("username", "owner", "password", Seed.DEMO_PASSWORD)).status()).isEqualTo(200);
    }
}
