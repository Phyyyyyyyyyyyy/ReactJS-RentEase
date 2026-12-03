package com.rentease;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.rentease.auth.Passwords;
import com.rentease.db.Row;
import com.rentease.support.ApiTest;
import com.rentease.support.Client;
import com.rentease.support.Response;

/** Port of backend/test/admin.test.js ("users & access"). */
class AdminTest extends ApiTest {
    Row admin;
    Row tenant;

    @BeforeEach
    void users() {
        admin = makeUser("root", "admin");
        tenant = makeUser("tina", "tenant");
        client.login(admin);
    }

    Map<String, Object> newAccount(Object... overrides) {
        Map<String, Object> d = map("first_name", "Ana", "last_name", "Reyes", "username", "ana", "email", "ana@example.com",
            "phone", "0917", "role", "manager", "password1", PASSWORD, "password2", PASSWORD);
        d.putAll(map(overrides));
        return d;
    }

    Map<String, Object> edit(Row user, Object... overrides) {
        Map<String, Object> d = map("first_name", user.str("first_name"), "last_name", user.str("last_name"),
            "email", user.str("email"), "phone", user.str("phone"), "role", user.str("role"), "is_active", user.bool("is_active"));
        d.putAll(map(overrides));
        return d;
    }

    List<String> usernames(Response r) {
        return r.at("users").valueStream().map(u -> u.path("username").asString()).toList();
    }

    @Test
    @DisplayName("is admin only")
    void adminOnly() {
        client.login(tenant);
        assertThat(client.get("/admin/users/").status()).isEqualTo(403);
        assertThat(client.post("/admin/users/", newAccount()).status()).isEqualTo(403);
    }

    @Test
    @DisplayName("lists, searches, and filters users")
    void listsSearchesFilters() {
        Response r = client.get("/admin/users/");
        assertThat(new HashSet<>(usernames(r))).containsExactlyInAnyOrder("root", "tina");
        long tenants = r.at("role_tabs").valueStream().filter(t -> t.path("value").asString().equals("tenant"))
            .findFirst().orElseThrow().path("count").asLong();
        assertThat(tenants).isEqualTo(1);
        assertThat(usernames(client.get("/admin/users/", Map.of("q", "TIN")))).containsExactly("tina");
        assertThat(usernames(client.get("/admin/users/", Map.of("role", "admin")))).containsExactly("root");
    }

    @Test
    @DisplayName("creates Property Manager and Admin accounts")
    void createsAccounts() {
        Response response = client.post("/admin/users/", newAccount());
        assertThat(response.status()).isEqualTo(201);
        Row user = db.get("SELECT * FROM users WHERE username = 'ana'");
        assertThat(user.str("role")).isEqualTo("manager");
        assertThat(Passwords.check(PASSWORD, user.str("password"))).isTrue();
        Response dupe = client.post("/admin/users/", newAccount("email", "other@example.com"));
        assertThat(dupe.list("errors.username")).containsExactly("This username is already taken.");
    }

    @Test
    @DisplayName("changes a role, resets a password, and signs the user out")
    void changesRoleAndPassword() {
        Client other = newClient();
        other.login(tenant);
        Response response = client.put("/admin/users/" + tenant.id() + "/", edit(tenant,
            "role", "owner", "password1", "N3w-Secret-99", "password2", "N3w-Secret-99"));
        assertThat(response.status()).as(response.text()).isEqualTo(200);
        Row fresh = reload("users", tenant);
        assertThat(fresh.str("role")).isEqualTo("owner");
        assertThat(Passwords.check("N3w-Secret-99", fresh.str("password"))).isTrue();
        assertThat(other.get("/profile/").status()).isEqualTo(401);
    }

    @Test
    @DisplayName("deactivates an account, which then cannot sign in")
    void deactivates() {
        client.put("/admin/users/" + tenant.id() + "/", edit(tenant, "is_active", false));
        assertThat(reload("users", tenant).num("is_active")).isZero();
        Client other = newClient();
        assertThat(other.post("/auth/login/", Map.of("username", "tina", "password", PASSWORD)).status()).isEqualTo(400);
    }

    @Test
    @DisplayName("doesn't let admins lock themselves out")
    void noSelfLockout() {
        Response response = client.put("/admin/users/" + admin.id() + "/", edit(admin, "role", "manager", "is_active", false));
        assertThat(response.status()).isEqualTo(400);
        assertThat(response.has("errors.role")).isTrue();
        assertThat(response.has("errors.is_active")).isTrue();
        assertThat(reload("users", admin).str("role")).isEqualTo("admin");
    }

    @Test
    @DisplayName("leaves the password alone when none is given")
    void keepsPassword() {
        client.put("/admin/users/" + tenant.id() + "/", edit(tenant, "phone", "0999"));
        assertThat(Passwords.check(PASSWORD, reload("users", tenant).str("password"))).isTrue();
    }
}
