package com.rentease;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.rentease.auth.Passwords;
import com.rentease.db.Row;
import com.rentease.support.ApiTest;
import com.rentease.support.Client;
import com.rentease.support.Response;

/** Port of backend/test/accounts.test.js. */
class AccountsTest extends ApiTest {

    long userCount() {
        return count("SELECT COUNT(*) AS n FROM users");
    }

    Row findByUsername(String username) {
        return db.get("SELECT * FROM users WHERE username = ?", username);
    }

    @Nested
    @DisplayName("registration")
    class Registration {
        @BeforeEach
        void code() {
            makeReferral("tenant", "JOIN-TENANT");
        }

        Map<String, Object> data(Object... overrides) {
            Map<String, Object> d = map("first_name", "Juan", "last_name", "Dela Cruz", "username", "juan",
                "email", "juan@example.com", "phone", "09170000000", "referral_code", "JOIN-TENANT",
                "password1", PASSWORD, "password2", PASSWORD);
            d.putAll(map(overrides));
            return d;
        }

        @Test
        @DisplayName("creates the account and hashes the password")
        void creates() {
            Response response = client.post("/auth/register/", data());
            assertThat(response.status()).isEqualTo(201);
            assertThat(response.str("message")).isEqualTo("Account created as Tenant. You can now sign in.");
            Row user = findByUsername("juan");
            assertThat(user.str("password")).startsWith("pbkdf2_sha256$");
            assertThat(Passwords.check(PASSWORD, user.str("password"))).isTrue();
            assertThat(client.get("/auth/session/").isNull("user")).isTrue(); // signs in separately
        }

        @Test
        @DisplayName("requires every field")
        void requiresEveryField() {
            Response response = client.post("/auth/register/", Map.of());
            assertThat(response.status()).isEqualTo(400);
            assertThat(response.list("errors.username")).contains("This field is required.");
            assertThat(userCount()).isZero();
        }

        @Test
        @DisplayName("checks the email address")
        void checksEmail() {
            Response response = client.post("/auth/register/", data("email", "not-an-email"));
            assertThat(response.list("errors.email")).contains("Enter a valid email address.");
        }

        @Test
        @DisplayName("rejects a duplicate email or username")
        void rejectsDuplicates() {
            makeUser("juan", "tenant");
            Response response = client.post("/auth/register/", data("email", "JUAN@example.com"));
            assertThat(response.list("errors.email")).contains("An account with this email already exists.");
            assertThat(response.has("errors.username")).isTrue();
            assertThat(userCount()).isEqualTo(1);
        }

        @Test
        @DisplayName("rejects passwords that do not match")
        void rejectsMismatch() {
            Response response = client.post("/auth/register/", data("password2", "different-Pass9"));
            assertThat(response.has("errors.password2")).isTrue();
            assertThat(findByUsername("juan")).isNull();
        }

        @Test
        @DisplayName("rejects weak passwords")
        void rejectsWeak() {
            Response response = client.post("/auth/register/", data("password1", "12345", "password2", "12345"));
            assertThat(response.list("errors.password2")).containsExactly(
                "This password is too short. It must contain at least 8 characters.",
                "This password is too common.",
                "This password is entirely numeric.");
            Response similar = client.post("/auth/register/", data("password1", "DelaCruz9!", "password2", "DelaCruz9!"));
            assertThat(similar.list("errors.password2")).containsExactly("The password is too similar to the last name.");
        }

        @Test
        @DisplayName("needs a valid referral code, which decides the role")
        void needsReferralCode() {
            Response missing = client.post("/auth/register/", data("referral_code", ""));
            assertThat(missing.list("errors.referral_code")).containsExactly("This field is required.");
            Response wrong = client.post("/auth/register/", data("referral_code", "NOPE-1234"));
            assertThat(wrong.list("errors.referral_code").get(0)).contains("isn’t valid");
            assertThat(findByUsername("juan")).isNull();
            // Asking for a different role is ignored: the code's role wins.
            assertThat(client.post("/auth/register/", data("role", "admin", "referral_code", " join-tenant ")).status()).isEqualTo(201);
            assertThat(findByUsername("juan").str("role")).isEqualTo("tenant");
        }
    }

    @Nested
    @DisplayName("sign in and out")
    class SignInAndOut {
        Row user;

        @BeforeEach
        void tina() {
            user = makeUser("tina", "tenant");
        }

        record Who(int status, String who) {}

        Who signInAs(String identifier) {
            Response response = client.post("/auth/login/", Map.of("username", identifier, "password", PASSWORD));
            String who = client.get("/auth/session/").str("user.username");
            client.post("/auth/logout/");
            return new Who(response.status(), who);
        }

        @Test
        @DisplayName("works with the username or the email")
        void usernameOrEmail() {
            for (String identifier : List.of("tina", "tina@example.com", "TINA")) {
                Response response = client.post("/auth/login/", Map.of("username", identifier, "password", PASSWORD));
                assertThat(response.status()).isEqualTo(200);
                assertThat(response.str("user.role")).isEqualTo("tenant");
                assertThat(client.get("/auth/session/").str("user.username")).isEqualTo("tina");
                client.post("/auth/logout/");
            }
        }

        @Test
        @DisplayName("ignores case and surrounding spaces in the username")
        void ignoresCaseAndSpaces() {
            for (String identifier : List.of("Tina", "  tina  ", "TiNa\t", " TINA@EXAMPLE.COM ")) {
                assertThat(signInAs(identifier)).as(identifier).isEqualTo(new Who(200, "tina"));
            }
        }

        @Test
        @DisplayName("works for a username that contains @")
        void usernameWithAt() {
            makeUser("juan@home", "tenant", "email", "juan@example.com");
            assertThat(signInAs("juan@home")).isEqualTo(new Who(200, "juan@home"));
            assertThat(signInAs("juan@example.com")).isEqualTo(new Who(200, "juan@home"));
        }

        @Test
        @DisplayName("prefers the username when it equals another account's email")
        void prefersUsername() {
            makeUser("mark@example.com", "owner", "email", "mark.owner@example.com");
            makeUser("mark", "tenant"); // email mark@example.com
            assertThat(signInAs("mark@example.com")).isEqualTo(new Who(200, "mark@example.com"));
            assertThat(signInAs("mark")).isEqualTo(new Who(200, "mark"));
        }

        @Test
        @DisplayName("works with the username for accounts made by sign-up and by an admin")
        void signUpAndAdminAccounts() {
            makeReferral("owner", "JOIN-OWNER");
            Response response = client.post("/auth/register/", map(
                "first_name", "Olive", "last_name", "Reyes", "username", "OliveR", "email", "olive@example.com",
                "phone", "09170000000", "referral_code", "JOIN-OWNER", "password1", PASSWORD, "password2", PASSWORD));
            assertThat(response.status()).isEqualTo(201);
            assertThat(signInAs("OliveR")).isEqualTo(new Who(200, "OliveR"));
            assertThat(signInAs("oliver")).isEqualTo(new Who(200, "OliveR"));

            Row admin = makeUser("boss", "admin");
            client.login(admin);
            response = client.post("/admin/users/", map(
                "first_name", "Mae", "last_name", "Cruz", "username", "mae.cruz", "email", "mae@example.com",
                "phone", "09171112222", "role", "manager", "password1", PASSWORD, "password2", PASSWORD));
            assertThat(response.status()).as(response.text()).isEqualTo(201);
            client.post("/auth/logout/");
            assertThat(signInAs("mae.cruz")).isEqualTo(new Who(200, "mae.cruz"));
            assertThat(signInAs("mae@example.com")).isEqualTo(new Who(200, "mae.cruz"));
        }

        @Test
        @DisplayName("shows an error for wrong credentials")
        void wrongCredentials() {
            Response response = client.post("/auth/login/", Map.of("username", "tina", "password", "wrong"));
            assertThat(response.status()).isEqualTo(400);
            assertThat(response.str("message")).contains("Invalid username/email or password");
            assertThat(client.get("/auth/session/").isNull("user")).isTrue();
        }

        @Test
        @DisplayName("refuses inactive accounts")
        void inactive() {
            db.run("UPDATE users SET is_active = 0 WHERE id = ?", user.id());
            assertThat(client.post("/auth/login/", Map.of("username", "tina", "password", PASSWORD)).status()).isEqualTo(400);
        }

        @Test
        @DisplayName("ends the session on sign out")
        void signOut() {
            client.login(user);
            client.post("/auth/logout/");
            assertThat(client.cookies).doesNotContainKey("sessionid");
            assertThat(client.get("/auth/session/").isNull("user")).isTrue();
            assertThat(client.get("/profile/").status()).isEqualTo(401);
        }

        @Test
        @DisplayName("requires the CSRF token even to sign in")
        void csrfToSignIn() {
            Response response = client.request("POST", "/auth/login/",
                Client.options().json(Map.of("username", "tina", "password", PASSWORD)).csrf(false));
            assertThat(response.status()).isEqualTo(403);
            // With the cookie from /auth/session/ sent back as X-CSRFToken it works.
            response = client.post("/auth/login/", Map.of("username", "tina", "password", PASSWORD));
            assertThat(response.status()).isEqualTo(200);
        }

        @Test
        @DisplayName("rejects requests from other sites")
        void otherSites() {
            client.get("/auth/session/");
            Response response = client.request("POST", "/auth/login/",
                Client.options().json(Map.of("username", "tina", "password", PASSWORD)).header("Origin", "https://evil.example"));
            assertThat(response.status()).isEqualTo(403);
        }

        @Test
        @DisplayName("does not store the session token itself")
        void hashesSessionToken() {
            client.post("/auth/login/", Map.of("username", "tina", "password", PASSWORD));
            Row stored = db.get("SELECT id FROM sessions");
            assertThat(stored.str("id")).isNotEqualTo(client.cookies.get("sessionid"));
        }
    }

    @Nested
    @DisplayName("role dashboards")
    class RoleDashboards {
        @Test
        @DisplayName("gives signed-out users a 401")
        void signedOut() {
            for (String url : List.of("/dashboard/", "/profile/", "/badges/", "/browse/", "/owner/properties/", "/admin/users/")) {
                assertThat(client.get(url).status()).as(url).isEqualTo(401);
            }
        }

        @Test
        @DisplayName("gives each role its own dashboard")
        void eachRole() {
            Map<String, String> expected = Map.of("admin", "total_users", "owner", "property_count", "tenant", "app_total",
                "manager", "property_count");
            expected.forEach((role, key) -> {
                client.login(makeUser("user_" + role, role));
                Response response = client.get("/dashboard/");
                assertThat(response.str("role")).isEqualTo(role);
                assertThat(response.has(key)).as(key).isTrue();
                client.logout();
            });
        }

        @Test
        @DisplayName("tells admins how many referral codes can still be used")
        void adminCodes() {
            makeReferral("tenant", "OPEN-1");
            Row closed = makeReferral("owner", "SHUT-1");
            db.run("UPDATE referral_codes SET is_active = 0 WHERE id = ?", closed.id());
            client.login(makeUser("boss", "admin"));
            assertThat(client.get("/dashboard/").num("active_codes")).isEqualTo(1);
        }

        @Test
        @DisplayName("gives the wrong role a 403")
        void wrongRole() {
            client.login(makeUser("tina", "tenant"));
            assertThat(client.get("/owner/properties/").status()).isEqualTo(403);
        }

        @Test
        @DisplayName("answers unknown API URLs with a JSON 404")
        void unknownUrl() {
            Response response = client.get("/no-such-endpoint/");
            assertThat(response.status()).isEqualTo(404);
            assertThat(response.str("message")).isNotEmpty();
        }
    }

    @Nested
    @DisplayName("profile")
    class Profile {
        Row user;
        Row other;

        @BeforeEach
        void users() {
            user = makeUser("alice", "tenant", "phone", "111");
            other = makeUser("bob", "owner", "phone", "222");
            client.login(user);
        }

        @Test
        @DisplayName("shows only your own profile")
        void ownProfile() {
            Response response = client.get("/profile/");
            assertThat(response.str("user.email")).isEqualTo("alice@example.com");
            assertThat(response.has("user.gcash_number")).isFalse(); // tenants have no GCash details
        }

        @Test
        @DisplayName("updates the profile")
        void updates() {
            Response response = client.postForm("/profile/", map(
                "first_name", "Alicia", "last_name", "Reyes", "email", "alicia@example.com", "phone", "0999"));
            assertThat(response.str("message")).isEqualTo("Profile updated successfully.");
            Row fresh = reload("users", user);
            assertThat(List.of(fresh.str("first_name"), fresh.str("email"), fresh.str("phone")))
                .containsExactly("Alicia", "alicia@example.com", "0999");
            assertThat(reload("users", other).str("email")).isEqualTo("bob@example.com");
        }

        @Test
        @DisplayName("can't take another user's email")
        void anotherUsersEmail() {
            Response response = client.postForm("/profile/", map("first_name", "A", "last_name", "B", "email", "bob@example.com", "phone", "1"));
            assertThat(response.status()).isEqualTo(400);
            assertThat(response.list("errors.email").get(0)).contains("already used by another account");
        }

        @Test
        @DisplayName("can't change the role")
        void cantChangeRole() {
            client.postForm("/profile/", map("first_name", "A", "last_name", "B", "email", "alice@example.com", "phone", "1", "role", "admin"));
            assertThat(reload("users", user).str("role")).isEqualTo("tenant");
        }

        @Test
        @DisplayName("uploads and clears a photo, and refuses files that are not images")
        void photos() {
            byte[] png = HexFormat.of().parseHex("89504e470d0a1a0a0000000d49484452000000010000000108060000001f15c489");
            Map<String, Object> base = map("first_name", "A", "last_name", "B", "email", "alice@example.com");
            Map<String, Object> form = map("profile_photo", new Client.FilePart("me.png", png, "image/png"));
            form.putAll(base);
            Response response = client.postForm("/profile/", form);
            assertThat(response.status()).as(response.text()).isEqualTo(200);
            assertThat(response.str("user.photo")).matches("^/media/profile_photos/me_[0-9a-f]+\\.png$");

            Response photo = client.raw("GET", response.str("user.photo"), Map.of());
            assertThat(photo.status()).isEqualTo(200);

            form = map("profile_photo", new Client.FilePart("x.html", "<script>alert(1)</script>".getBytes()));
            form.putAll(base);
            response = client.postForm("/profile/", form);
            assertThat(response.status()).isEqualTo(400);
            assertThat(response.list("errors.profile_photo").get(0)).contains("Upload a valid image");

            form = map("profile_photo-clear", "on");
            form.putAll(base);
            response = client.postForm("/profile/", form);
            assertThat(response.isNull("user.photo")).isTrue();
        }
    }
}
