package com.rentease;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.rentease.db.Row;
import com.rentease.domain.Billing;
import com.rentease.support.ApiTest;
import com.rentease.support.Client;
import com.rentease.support.Client.FilePart;
import com.rentease.support.Response;
import com.rentease.util.Fmt;

/**
 * Port of backend/test/security.test.js: the 14 common "vibe-coded app" attacks, each tried
 * against RentEase. Every test here is an attack that must fail.
 */
class SecurityTest extends ApiTest {
    static final byte[] PNG = HexFormat.of().parseHex("89504e470d0a1a0a0000000d49484452000000010000000108060000001f15c489");
    static final String REF = "1234567890123";
    /** The repository root (backend-java's parent folder). */
    static final Path ROOT = Path.of("").toAbsolutePath().getParent();

    Row admin;
    Row owner;
    Row otherOwner;
    Row tenant;
    Row otherTenant;
    Row manager;
    Row prop;
    Row vacant;
    Row occupied;
    Row tenancy;

    @BeforeEach
    void world() {
        admin = makeUser("root", "admin");
        owner = makeUser("owner", "owner", "gcash_number", "09171234567", "gcash_name", "Ana Santos");
        otherOwner = makeUser("owner2", "owner");
        tenant = makeUser("tenant", "tenant");
        otherTenant = makeUser("tenant2", "tenant");
        manager = makeUser("mgr", "manager");
        prop = makeProperty(owner, "Lahug Apartments", "address", "Salinas Dr");
        vacant = makeUnit(prop, "101", 8500);
        occupied = makeUnit(prop, "102", 8000, "occupied");
        String approvedAt = Billing.monthStart(Fmt.addDays(Billing.monthStart(Fmt.today()), -1)) + "T02:00:00.000Z";
        tenancy = makeApplication(tenant, occupied, "status", "approved", "approved_at", approvedAt);
    }

    long gcashPayment() {
        return db.insert("""
            INSERT INTO payments (tenancy_id, amount, method, reference_number, paid_on, status, recorded_by_id, created_at)
            VALUES (?, 800000, 'gcash', ?, ?, 'pending', ?, ?)""", tenancy.id(), REF, Fmt.today(), tenant.id(), Fmt.nowIso());
    }

    /** `n` requests sent at the same moment, each from its own copy of the signed-in client. */
    List<Response> atOnce(int n, Function<Integer, Function<Client, Response>> call) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
            List<Future<Response>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                Client copy = client.copy();
                Function<Client, Response> request = call.apply(i);
                futures.add(pool.submit(() -> request.apply(copy)));
            }
            List<Response> responses = new ArrayList<>();
            for (Future<Response> f : futures) responses.add(f.get());
            return responses;
        } finally {
            pool.shutdown();
        }
    }

    static long statusCount(List<Response> responses, int status) {
        return responses.stream().filter(r -> r.status() == status).count();
    }

    static List<String> git(String... args) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).directory(ROOT.toFile()).redirectErrorStream(false).start();
        String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        process.waitFor();
        return out.lines().filter(l -> !l.isBlank()).toList();
    }

    @Test
    @DisplayName("1. Type /admin: only admins can use the admin API")
    void adminOnly() {
        for (Row user : List.of(tenant, owner, manager)) {
            client.login(user);
            assertThat(client.get("/admin/users/").status()).isEqualTo(403);
            assertThat(client.get("/admin/users/" + admin.id() + "/").status()).isEqualTo(403);
            assertThat(client.post("/admin/users/", Map.of("username", "x", "role", "admin")).status()).isEqualTo(403);
            assertThat(client.put("/admin/users/" + user.id() + "/", Map.of("role", "admin", "is_active", true)).status()).isEqualTo(403);
            assertThat(reload("users", user).str("role")).isEqualTo(user.str("role"));
        }
        client.logout();
        assertThat(client.get("/admin/users/").status()).isEqualTo(401);
    }

    @Test
    @DisplayName("2. Change the ID in the URL: other people's records are a 404")
    void otherPeoplesRecords() {
        Row theirApp = makeApplication(otherTenant, vacant, "message", "PRIVATE");
        long theirPayment = gcashPayment();
        client.login(otherTenant);
        // Another tenant's tenancy and payment.
        assertThat(client.get("/payments/" + tenancy.id() + "/gcash/").status()).isEqualTo(404);
        assertThat(client.post("/payments/submissions/" + theirPayment + "/cancel/").status()).isEqualTo(404);

        client.login(tenant);
        assertThat(client.get("/applications/" + theirApp.id() + "/").status()).isEqualTo(404);
        assertThat(client.put("/applications/" + theirApp.id() + "/", Map.of("message", "hacked")).status()).isEqualTo(404);
        assertThat(client.post("/applications/" + theirApp.id() + "/withdraw/").status()).isEqualTo(404);

        // Another owner's property, unit, applications, tenancy, and payments.
        client.login(otherOwner);
        assertThat(client.get("/owner/properties/" + prop.id() + "/").status()).isEqualTo(404);
        assertThat(client.delete("/owner/properties/" + prop.id() + "/").status()).isEqualTo(404);
        assertThat(client.put("/owner/units/" + vacant.id() + "/", Map.of("name", "x")).status()).isEqualTo(404);
        assertThat(client.post("/owner/applications/" + theirApp.id() + "/approve/").status()).isEqualTo(404);
        assertThat(client.get("/owner/payments/tenancy/" + tenancy.id() + "/").status()).isEqualTo(404);
        assertThat(client.post("/owner/payments/" + theirPayment + "/confirm/").status()).isEqualTo(404);
        assertThat(client.get("/owner/applications/", Map.of("status", "all")).text()).doesNotContain("PRIVATE");

        assertThat(reload("applications", theirApp).str("status")).isEqualTo("pending");
        assertThat(reload("properties", prop)).isNotNull();
        assertThat(db.get("SELECT status FROM payments WHERE id = ?", theirPayment).str("status")).isEqualTo("pending");
    }

    @Test
    @DisplayName("3. API key in the browser: no secrets or password hashes are ever sent")
    void noSecretsSent() throws Exception {
        client.login(admin);
        Pattern secret = Pattern.compile("pbkdf2|\"password\"|session", Pattern.CASE_INSENSITIVE);
        for (String url : List.of("/auth/session/", "/profile/", "/admin/users/", "/dashboard/", "/admin/users/" + tenant.id() + "/")) {
            String text = client.get(url).text().replace("\"last_login\"", "");
            assertThat(secret.matcher(text).find()).as(url).isFalse();
        }
        // The React source has no keys, tokens, or database URLs in it.
        Pattern key = Pattern.compile("(api[_-]?key|service_role|sk_live|postgres(ql)?://|DATABASE_URL)", Pattern.CASE_INSENSITIVE);
        for (String file : git("ls-files", "frontend/src", "frontend/index.html")) {
            assertThat(key.matcher(Files.readString(ROOT.resolve(file))).find()).as(file).isFalse();
        }
    }

    @Test
    @DisplayName("4. Edit the price: rent comes from the server; a claimed amount counts only when the owner confirms")
    void editThePrice() {
        client.login(tenant);
        // A tenant can't change the rent.
        assertThat(client.put("/owner/units/" + occupied.id() + "/", Map.of("monthly_rent", 1, "name", "102")).status()).isEqualTo(403);
        // Claiming a huge GCash payment does nothing until the owner checks it.
        String before = client.get("/payments/").str("ledgers.0.balance");
        assertThat(client.postForm("/payments/" + tenancy.id() + "/gcash/",
            map("amount", "99999999", "reference_number", REF, "paid_on", Fmt.today())).status()).isEqualTo(201);
        Response after = client.get("/payments/");
        assertThat(after.str("ledgers.0.balance")).isEqualTo(before);
        assertThat(after.str("ledgers.0.credit")).isEqualTo("0.00");
        // Extra fields can't set the rent of a new charge or the payment status.
        assertThat(db.get("SELECT status FROM payments").str("status")).isEqualTo("pending");
        assertThat(db.all("SELECT amount FROM rent_charges")).allMatch(c -> c.num("amount") == 800000);
    }

    @Test
    @DisplayName("5. Order -1 items: negative and zero amounts are refused everywhere")
    void negativeAmounts() {
        client.login(owner);
        Function<Map<String, Object>, Response> unit = over -> {
            Map<String, Object> body = map("name", "N", "bedrooms", 1, "bathrooms", 1, "floor_area", 10, "monthly_rent", 5000, "status", "vacant");
            body.putAll(over);
            return client.post("/owner/properties/" + prop.id() + "/units/", body);
        };
        assertThat(unit.apply(Map.of("monthly_rent", -5000)).has("errors.monthly_rent")).isTrue();
        assertThat(unit.apply(Map.of("monthly_rent", 0)).has("errors.monthly_rent")).isTrue();
        assertThat(unit.apply(Map.of("bedrooms", -1)).has("errors.bedrooms")).isTrue();
        assertThat(unit.apply(Map.of("floor_area", "-1")).has("errors.floor_area")).isTrue();
        assertThat(unit.apply(Map.of("monthly_rent", "1e9")).has("errors.monthly_rent")).isTrue();
        for (String amount : List.of("-8000", "0", "-0.01", "0.5")) {
            Response r = client.post("/owner/payments/tenancy/" + tenancy.id() + "/", Map.of("amount", amount, "method", "cash", "paid_on", Fmt.today()));
            assertThat(r.has("errors.amount")).as(amount).isTrue();
        }

        client.login(tenant);
        assertThat(client.postForm("/payments/" + tenancy.id() + "/gcash/", map("amount", "-100", "reference_number", REF,
            "paid_on", Fmt.today())).has("errors.amount")).isTrue();
        assertThat(client.postForm("/payments/" + tenancy.id() + "/gcash/", map("amount", "0", "reference_number", "1111111111111",
            "paid_on", Fmt.today())).has("errors.amount")).isTrue();
        assertThat(client.get("/browse/", Map.of("max_rent", "-1")).bool("invalid_filter")).isTrue();

        assertThat(count("SELECT COUNT(*) AS n FROM payments")).isZero();
        assertThat(count("SELECT COUNT(*) AS n FROM units WHERE name = 'N'")).isZero();
        // The database itself refuses non-positive payments too.
        assertThatThrownBy(() -> db.run("INSERT INTO payments (tenancy_id, amount, method, paid_on, created_at) VALUES (?, -1, 'cash', ?, ?)",
            tenancy.id(), Fmt.today(), Fmt.today())).isInstanceOf(RuntimeException.class);
    }

    @Test
    @DisplayName("6. Fake a payment: tenants can't confirm or record payments themselves")
    void fakePayment() {
        long id = gcashPayment();
        client.login(tenant);
        assertThat(client.post("/owner/payments/" + id + "/confirm/").status()).isEqualTo(403);
        assertThat(client.post("/owner/payments/tenancy/" + tenancy.id() + "/", Map.of("amount", "8000", "method", "cash",
            "paid_on", Fmt.today())).status()).isEqualTo(403);
        // Sneaking a status into a GCash submission is ignored: it stays pending.
        client.postForm("/payments/" + tenancy.id() + "/gcash/", map("amount", "8000", "reference_number", "5555555555555",
            "paid_on", Fmt.today(), "status", "confirmed", "method", "cash"));
        assertThat(db.all("SELECT status, method FROM payments ORDER BY id").stream().map(p -> p.str("status") + "/" + p.str("method")).toList())
            .containsExactly("pending/gcash", "pending/gcash");
        // A reference number already used for another payment is refused.
        Response reused = client.postForm("/payments/" + tenancy.id() + "/gcash/", map("amount", "8000", "reference_number", REF,
            "paid_on", Fmt.today()));
        assertThat(reused.list("errors.reference_number").get(0)).contains("already been submitted");
    }

    @Test
    @DisplayName("7. Redeem it 100 times: requests sent all at once still only work once")
    void raceConditions() throws Exception {
        client.login(tenant);
        client.get("/auth/session/"); // the CSRF cookie, before the copies are made
        List<Response> submissions = atOnce(20, i -> c -> c.postForm("/payments/" + tenancy.id() + "/gcash/",
            map("amount", "8000", "reference_number", "7777777777777", "paid_on", Fmt.today())));
        assertThat(statusCount(submissions, 201)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) AS n FROM payments")).isEqualTo(1);

        List<Response> applies = atOnce(10, i -> c -> c.post("/browse/" + prop.id() + "/apply/", Map.of("unit", vacant.id())));
        assertThat(statusCount(applies, 201)).isEqualTo(1);

        client.login(owner);
        long payment = db.get("SELECT id FROM payments").id();
        List<Response> confirms = atOnce(10, i -> c -> c.post("/owner/payments/" + payment + "/confirm/"));
        assertThat(statusCount(confirms, 200)).isEqualTo(1);

        // Ten tenants applied for one unit; approving them all at once approves exactly one.
        List<Row> apps = new ArrayList<>();
        for (int i = 0; i < 10; i++) apps.add(makeApplication(makeUser("t" + i, "tenant"), vacant));
        List<Response> approvals = atOnce(10, i -> c -> c.post("/owner/applications/" + apps.get(i).id() + "/approve/"));
        assertThat(statusCount(approvals, 200)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) AS n FROM applications WHERE unit_id = ? AND status = 'approved'", vacant.id())).isEqualTo(1);
    }

    @Test
    @DisplayName("8. Admin at signup: you can't sign up without a code, or pick a role other than the code's")
    void adminAtSignup() {
        makeReferral("tenant", "JOIN-TENANT");
        db.insert("INSERT INTO referral_codes (code, role, is_active, created_at) VALUES ('OLD-CODE', 'owner', 0, ?)", Fmt.today());
        // No code, a made-up code, and a disabled code are all refused.
        for (String code : List.of("", "ADMIN", "OLD-CODE")) {
            Map<String, Object> body = signup("eve_x", code);
            body.put("role", "admin");
            assertThat(client.post("/auth/register/", body).status()).as(code).isEqualTo(400);
        }
        Map<String, Object> body = signup("eve", "JOIN-TENANT");
        body.putAll(map("role", "admin", "is_superuser", true, "is_active", 0));
        client.post("/auth/register/", body);
        Row eve = db.get("SELECT * FROM users WHERE username = 'eve'");
        assertThat(eve.str("role")).isEqualTo("tenant");
        assertThat(eve.num("is_active")).isEqualTo(1);
        // And not later, through the profile form.
        client.login(eve);
        client.postForm("/profile/", map("first_name", "Eve", "last_name", "H", "email", "eve@example.com", "role", "admin"));
        assertThat(reload("users", eve).str("role")).isEqualTo("tenant");
    }

    static Map<String, Object> signup(String username, String code) {
        return map("first_name", "Eve", "last_name", "Hacker", "email", "eve@example.com", "phone", "0917", "password1", PASSWORD,
            "password2", PASSWORD, "username", username, "referral_code", code);
    }

    @Test
    @DisplayName("10. Prompt-inject your AI: RentEase has no AI features to inject into")
    void noAi() throws Exception {
        Pattern ai = Pattern.compile("openai|anthropic|completions|generativeai", Pattern.CASE_INSENSITIVE);
        for (String file : git("ls-files", "--others", "--cached", "--exclude-standard", "backend-java/src/main", "frontend/src")) {
            assertThat(ai.matcher(Files.readString(ROOT.resolve(file))).find()).as(file).isFalse();
        }
    }

    @Test
    @DisplayName("11. Script in your username: refused in usernames, harmless anywhere else")
    void scriptInUsername() {
        Response response = client.post("/auth/register/", map("first_name", "<img src=x onerror=alert(1)>", "last_name", "X",
            "username", "<script>alert(1)</script>", "email", "x@example.com", "phone", "1", "role", "tenant",
            "password1", PASSWORD, "password2", PASSWORD));
        assertThat(response.list("errors.username").get(0)).contains("Enter a valid username");
        // Names may contain anything, but the API only ever returns JSON (shown as text by React).
        client.login(tenant);
        Response saved = client.postForm("/profile/", map("first_name", "<script>alert(1)</script>", "last_name", "X",
            "email", "tenant@example.com"));
        assertThat(saved.status()).isEqualTo(200);
        Response raw = client.raw("GET", "/api/profile/", Map.of("Cookie", "sessionid=" + client.cookies.get("sessionid")));
        assertThat(raw.header("content-type")).startsWith("application/json");
        assertThat(raw.header("x-content-type-options")).isEqualTo("nosniff");
    }

    @Test
    @DisplayName("12. Upload a non-photo: only real images are kept, and they are served as images")
    void nonPhotoUploads() {
        client.login(tenant);
        Function<FilePart, Response> upload = file -> client.postForm("/profile/",
            map("first_name", "T", "last_name", "X", "email", "tenant@example.com", "profile_photo", file));
        for (FilePart file : List.of(
                new FilePart("evil.html", "<script>alert(1)</script>".getBytes(StandardCharsets.UTF_8)),
                new FilePart("evil.svg", "<svg xmlns=\"http://www.w3.org/2000/svg\" onload=\"alert(1)\"/>".getBytes(StandardCharsets.UTF_8)),
                new FilePart("virus.exe", "MZ fake program".getBytes(StandardCharsets.UTF_8)),
                // Not the classic PHP web-shell line: antivirus on Windows resets localhost connections carrying it.
                new FilePart("shell.png", "<?php echo \"not an image\"; ?>".getBytes(StandardCharsets.UTF_8)))) {
            Response response = upload.apply(file);
            assertThat(response.status()).as(file.filename()).isEqualTo(400);
            assertThat(response.list("errors.profile_photo").get(0)).contains("Upload a valid image");
        }
        // A real image with a dangerous name is saved under a safe name with the right extension.
        byte[] sneaky = new byte[PNG.length + 25];
        System.arraycopy(PNG, 0, sneaky, 0, PNG.length);
        System.arraycopy("<script>alert(1)</script>".getBytes(StandardCharsets.UTF_8), 0, sneaky, PNG.length, 25);
        Response ok = upload.apply(new FilePart("../../evil.html", sneaky));
        assertThat(ok.status()).isEqualTo(200);
        assertThat(ok.str("user.photo")).matches("^/media/profile_photos/[\\w-]+\\.png$");
        Response served = client.raw("GET", ok.str("user.photo"), Map.of());
        assertThat(served.header("content-type")).isEqualTo("image/png");
        assertThat(served.header("x-content-type-options")).isEqualTo("nosniff");
        // Payment receipts too.
        Response receipt = client.postForm("/payments/" + tenancy.id() + "/gcash/", map("amount", "8000", "reference_number", REF,
            "paid_on", Fmt.today(), "proof", new FilePart("r.pdf", "%PDF-1.4".getBytes(StandardCharsets.UTF_8))));
        assertThat(receipt.list("errors.proof").get(0)).contains("Upload a valid image");
    }

    @Test
    @DisplayName("13. .env in Git: secrets files are ignored and were never committed")
    void envIgnored() throws Exception {
        for (String path : List.of("backend-java/.env", "backend-java/data/postgres/PG_VERSION", "backend-java/media/x.png",
                "backend/.env")) {
            assertThat(git("check-ignore", path)).as(path).containsExactly(path);
        }
        List<String> everCommitted = git("log", "--all", "--name-only", "--pretty=format:").stream()
            .filter(f -> f.matches("(^|.*/)\\.env(\\..+)?$") && !f.endsWith(".env.example")).toList();
        assertThat(everCommitted).isEmpty();
    }

    @Test
    @DisplayName("14. Query your database: SQL injection does nothing, and secrets are never served")
    void sqlInjection() {
        client.login(tenant);
        for (String q : List.of("' OR '1'='1", "x'); DROP TABLE users; --", "%", "_", "\\")) {
            Response response = client.get("/browse/", Map.of("q", q));
            assertThat(response.status()).as(q).isEqualTo(200);
            assertThat(response.size("properties")).as(q).isZero();
        }
        assertThat(newClient().post("/auth/login/", Map.of("username", "root' --", "password", "x")).status()).isEqualTo(400);
        assertThat(count("SELECT COUNT(*) AS n FROM users")).isEqualTo(6);
        for (String url : List.of("/.env", "/media/../.env", "/media/..%2f..%2f.env", "/backend-java/.env", "/pom.xml",
                "/media/../data/postgres/PG_VERSION")) {
            String text = client.raw("GET", url, Map.of()).text();
            assertThat(text).as(url).doesNotContain("DATABASE_URL").doesNotContain("SECRET").doesNotContain("<project");
        }
    }

    // ------------------------------------------ 9. password guessing is cut off

    void strictLimits() {
        limits.configure("loginPerAccount", 3, 60_000);
        limits.configure("loginPerAddress", 6, 60_000);
        limits.configure("signupPerAddress", 2, 60_000);
    }

    @Test
    @DisplayName("9. Guess the login code: locks an account after repeated wrong passwords, even for the right one")
    void locksAccount() {
        strictLimits();
        for (int i = 0; i < 3; i++) {
            assertThat(client.post("/auth/login/", Map.of("username", "tenant", "password", "guess" + i)).status()).isEqualTo(400);
        }
        // Switching to the email address doesn't get around it.
        Response blocked = client.post("/auth/login/", Map.of("username", "tenant@example.com", "password", PASSWORD));
        assertThat(blocked.status()).isEqualTo(429);
        assertThat(blocked.str("message")).contains("Too many failed sign-in attempts");
        // Other accounts still work.
        assertThat(client.post("/auth/login/", Map.of("username", "owner", "password", PASSWORD)).status()).isEqualTo(200);
    }

    @Test
    @DisplayName("9. Guess the login code: blocks one address trying many accounts")
    void blocksAddress() {
        strictLimits();
        Client guesser = newClient();
        for (String name : List.of("a", "b", "c", "d", "e", "f")) guesser.post("/auth/login/", Map.of("username", name, "password", "x"));
        assertThat(guesser.post("/auth/login/", Map.of("username", "owner", "password", PASSWORD)).status()).isEqualTo(429);
    }

    @Test
    @DisplayName("9. Guess the login code: limits mass sign-ups")
    void limitsSignups() {
        strictLimits();
        makeReferral("tenant", "JOIN-TENANT");
        Function<Integer, Response> signup = n -> client.post("/auth/register/", map("first_name", "A", "last_name", "B",
            "username", "bot" + n, "email", "bot" + n + "@example.com", "phone", "1", "referral_code", "JOIN-TENANT",
            "password1", PASSWORD, "password2", PASSWORD));
        assertThat(signup.apply(1).status()).isEqualTo(201);
        assertThat(signup.apply(2).status()).isEqualTo(201);
        assertThat(signup.apply(3).status()).isEqualTo(429);
    }

    @Test
    @DisplayName("9. the session cookie is HttpOnly and the session token is unguessable")
    void sessionCookie() {
        String csrf = newClient().get("/auth/session/").headers().allValues("set-cookie").get(0);
        client.post("/auth/login/", Map.of("username", "tenant", "password", PASSWORD));
        assertThat(client.cookies.get("sessionid").length()).isGreaterThanOrEqualTo(43); // 256 random bits
        Response login = newClient().post("/auth/login/", Map.of("username", "owner", "password", PASSWORD));
        String sessionCookie = login.headers().allValues("set-cookie").stream().filter(c -> c.matches("^sessionid=[^;]+.*"))
            .findFirst().orElseThrow();
        assertThat(sessionCookie).containsIgnoringCase("HttpOnly").containsIgnoringCase("SameSite=Lax");
        assertThat(csrf).doesNotContainIgnoringCase("HttpOnly"); // the CSRF cookie must be readable by the React app
    }

    @Test
    @DisplayName("cookies are written exactly as the Node backend (Express) wrote them")
    void cookieFormat() {
        String date = "\\w{3}, \\d{2} \\w{3} \\d{4} \\d{2}:\\d{2}:\\d{2} GMT";
        String csrf = newClient().get("/auth/session/").headers().allValues("set-cookie").get(0);
        assertThat(csrf).matches("^csrftoken=[\\w-]{32}; Max-Age=31536000; Path=/; Expires=" + date + "; SameSite=Lax$");

        List<String> login = client.post("/auth/login/", Map.of("username", "tenant", "password", PASSWORD)).headers().allValues("set-cookie");
        assertThat(login).hasSize(3);
        assertThat(login.get(0)).isEqualTo("sessionid=; Path=/; Expires=Thu, 01 Jan 1970 00:00:00 GMT");
        assertThat(login.get(1)).matches("^sessionid=[\\w-]{43}; Max-Age=1209600; Path=/; Expires=" + date + "; HttpOnly; SameSite=Lax$");
        assertThat(login.get(2)).matches("^csrftoken=[\\w-]{32}; Max-Age=31536000; Path=/; Expires=" + date + "; SameSite=Lax$");

        assertThat(client.post("/auth/logout/").headers().allValues("set-cookie"))
            .containsExactly("sessionid=; Path=/; Expires=Thu, 01 Jan 1970 00:00:00 GMT");
    }
}
