package com.rentease;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.rentease.db.Row;
import com.rentease.domain.Referrals;
import com.rentease.support.ApiTest;
import com.rentease.support.Client;
import com.rentease.support.Response;

/** Port of backend/test/referrals.test.js. */
class ReferralsTest extends ApiTest {
    Row admin;

    @BeforeEach
    void setUp() {
        limits.configure("badCodesPerAddress", 3, 60_000);
        admin = makeUser("root", "admin");
        client.login(admin);
    }

    Response create(Object... body) {
        return client.post("/admin/referral-codes/", map(body));
    }

    Response signUp(Client c, int n, String code) {
        return c.post("/auth/register/", map("first_name", "New", "last_name", "Person", "username", "new" + n,
            "email", "new" + n + "@example.com", "phone", "0917", "referral_code", code, "password1", PASSWORD, "password2", PASSWORD));
    }

    @Test
    @DisplayName("admins generate random codes for a role")
    void randomCodes() {
        Response response = create("role", "owner", "label", "For landlords");
        assertThat(response.status()).isEqualTo(201);
        assertThat(response.str("code.code")).matches("^[A-HJ-KM-NP-Z2-9]{4}-[A-HJ-KM-NP-Z2-9]{4}$");
        assertThat(List.of(response.str("code.role"), response.str("code.role_display"), response.str("code.label")))
            .containsExactly("owner", "Property Owner", "For landlords");
        assertThat(response.bool("code.is_active")).isTrue();
        assertThat(response.num("code.uses")).isZero();
        Response list = client.get("/admin/referral-codes/");
        assertThat(list.size("codes")).isEqualTo(1);
        assertThat(list.at("roles").valueStream().map(r -> r.path("value").asString()).toList())
            .containsExactly("owner", "tenant", "manager");
    }

    @Test
    @DisplayName("admins can choose a custom code; duplicates and bad characters are refused")
    void customCodes() {
        assertThat(create("role", "tenant", "code", "lahug-2026").str("code.code")).isEqualTo("LAHUG-2026");
        assertThat(create("role", "tenant", "code", "Lahug-2026").list("errors.code"))
            .containsExactly("That code already exists. Choose another.");
        assertThat(create("role", "tenant", "code", "no spaces!").has("errors.code")).isTrue();
        assertThat(create("role", "tenant", "code", "ab").has("errors.code")).isTrue();
    }

    @Test
    @DisplayName("can't make admin codes")
    void noAdminCodes() {
        assertThat(create("role", "admin").has("errors.role")).isTrue();
        assertThat(create("role", "").has("errors.role")).isTrue();
    }

    @Test
    @DisplayName("a code works any number of times and gives its role; disabling stops it")
    void reusableCodes() {
        long codeId = create("role", "manager", "code", "MGR-INVITE").num("code.id");
        Client visitor = newClient();
        assertThat(signUp(visitor, 1, "mgr-invite").status()).isEqualTo(201);
        assertThat(signUp(visitor, 2, "MGR-INVITE").status()).isEqualTo(201);
        List<Row> rows = db.all("SELECT role, referral_code_id FROM users WHERE username LIKE 'new%'");
        assertThat(rows).allMatch(u -> u.str("role").equals("manager") && u.num("referral_code_id") == codeId);
        assertThat(client.get("/admin/referral-codes/").num("codes.0.uses")).isEqualTo(2);

        client.put("/admin/referral-codes/" + codeId + "/", Map.of("is_active", false));
        assertThat(signUp(visitor, 3, "MGR-INVITE").list("errors.referral_code").get(0)).contains("isn’t valid");
        client.put("/admin/referral-codes/" + codeId + "/", Map.of("is_active", true, "label", "Back on"));
        assertThat(signUp(visitor, 4, "MGR-INVITE").status()).isEqualTo(201);
    }

    @Test
    @DisplayName("only unused codes can be deleted")
    void deleteUnused() {
        long used = create("role", "tenant", "code", "USED-ONE").num("code.id");
        long unused = create("role", "tenant", "code", "NEVER-USED").num("code.id");
        signUp(newClient(), 1, "USED-ONE");
        assertThat(client.delete("/admin/referral-codes/" + used + "/").status()).isEqualTo(400);
        assertThat(client.delete("/admin/referral-codes/" + unused + "/").status()).isEqualTo(200);
        assertThat(client.get("/admin/referral-codes/").at("codes").valueStream().map(c -> c.path("code").asString()).toList())
            .containsExactly("USED-ONE");
    }

    @Test
    @DisplayName("guessing codes is cut off")
    void guessingCutOff() {
        create("role", "tenant", "code", "REAL-CODE");
        Client guesser = newClient();
        for (int i = 0; i < 3; i++) assertThat(signUp(guesser, i, "GUESS-" + i).status()).isEqualTo(400);
        assertThat(signUp(guesser, 9, "REAL-CODE").status()).isEqualTo(429);
    }

    @Test
    @DisplayName("only admins manage codes")
    void adminsOnly() {
        for (String role : List.of("owner", "tenant", "manager")) {
            client.login(makeUser("u_" + role, role));
            assertThat(client.get("/admin/referral-codes/").status()).isEqualTo(403);
            assertThat(create("role", "tenant").status()).isEqualTo(403);
        }
    }

    @Test
    @DisplayName("random codes are unpredictable and easy to read")
    void codesReadable() {
        Set<String> codes = new HashSet<>();
        for (int i = 0; i < 200; i++) codes.add(Referrals.generateCode());
        assertThat(codes).hasSize(200);
        for (String code : codes) assertThat(code).doesNotContainPattern("[01ILO]");
    }
}
