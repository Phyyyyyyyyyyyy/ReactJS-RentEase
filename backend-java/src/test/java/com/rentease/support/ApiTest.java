package com.rentease.support;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

import com.rentease.auth.Sessions;
import com.rentease.config.AppConfig;
import com.rentease.db.Db;
import com.rentease.db.Row;
import com.rentease.db.Schema;
import com.rentease.domain.Users;
import com.rentease.http.RateLimits;
import com.rentease.util.Fmt;

/**
 * Base for API tests: the real server on a random port, backed by a throwaway embedded
 * PostgreSQL that is emptied before each test (like the Node tests' fresh database per test).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public abstract class ApiTest {
    public static final String PASSWORD = "Str0ng-Pass!42";

    @Value("${local.server.port}")
    protected int port;
    @Autowired
    protected Db db;
    @Autowired
    protected Schema schema;
    @Autowired
    protected Users users;
    @Autowired
    protected Sessions sessions;
    @Autowired
    protected RateLimits limits;
    @Autowired
    protected AppConfig config;

    protected Client client;

    @BeforeEach
    void freshDatabase() {
        schema.truncateAll();
        limits.reset();
        client = newClient();
    }

    protected Client newClient() {
        return new Client("http://127.0.0.1:" + port, sessions);
    }

    /** A map from key, value pairs (values may be null). */
    public static Map<String, Object> map(Object... pairs) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) m.put((String) pairs[i], pairs[i + 1]);
        return m;
    }

    /** A user with email <username>@example.com, first name from the username, last name "Test". */
    protected Row makeUser(String username, String role, Object... extra) {
        Map<String, Object> o = map(extra);
        String first = username.substring(0, 1).toUpperCase() + username.substring(1);
        return users.createUser(new Users.NewUser(username, (String) o.getOrDefault("email", username + "@example.com"),
            (String) o.getOrDefault("password", PASSWORD), (String) o.getOrDefault("first_name", first),
            (String) o.getOrDefault("last_name", "Test"), role, (String) o.getOrDefault("phone", ""),
            (String) o.getOrDefault("gcash_name", ""), (String) o.getOrDefault("gcash_number", ""),
            (Boolean) o.getOrDefault("is_active", true), (Long) o.get("referral_code_id")));
    }

    protected Row makeProperty(Row owner, String name, Object... extra) {
        Map<String, Object> o = map(extra);
        long id = db.insert("""
            INSERT INTO properties (owner_id, name, property_type, address, city, amenities, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)""", owner.id(), name, o.getOrDefault("property_type", "apartment"),
            o.getOrDefault("address", "Somewhere"), o.getOrDefault("city", "Cebu City"), o.getOrDefault("amenities", ""),
            Fmt.nowIso());
        return db.get("SELECT * FROM properties WHERE id = ?", id);
    }

    /** `rent` in pesos. */
    protected Row makeUnit(Row property, String name, long rent) {
        return makeUnit(property, name, rent, "vacant");
    }

    protected Row makeUnit(Row property, String name, long rent, String status) {
        long id = db.insert("INSERT INTO units (property_id, name, monthly_rent, status) VALUES (?, ?, ?, ?)",
            property.id(), name, rent * 100, status);
        return db.get("SELECT * FROM units WHERE id = ?", id);
    }

    protected Row makeApplication(Row tenant, Row unit, Object... extra) {
        Map<String, Object> o = map(extra);
        String now = Fmt.nowIso();
        long id = db.insert("""
            INSERT INTO applications (tenant_id, unit_id, message, preferred_move_in, status, created_at, updated_at, approved_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)""", tenant.id(), unit.id(), o.getOrDefault("message", ""),
            o.get("preferred_move_in"), o.getOrDefault("status", "pending"), now, now, o.get("approved_at"));
        return db.get("SELECT * FROM applications WHERE id = ?", id);
    }

    protected Row reload(String table, Row row) {
        return db.get("SELECT * FROM " + table + " WHERE id = ?", row.id());
    }

    /** An active referral code for `role` (created directly in the database). */
    protected Row makeReferral(String role, String code) {
        long id = db.insert("INSERT INTO referral_codes (code, role, label, is_active, created_at) VALUES (?, ?, ?, 1, ?)",
            code, role, "", Fmt.nowIso());
        return db.get("SELECT * FROM referral_codes WHERE id = ?", id);
    }

    protected Row makeReferral(String role) {
        return makeReferral(role, "TEST-" + role.toUpperCase());
    }

    protected long count(String sql, Object... params) {
        return db.get(sql, params).num("n");
    }

    /** `field` of each object in the array at `path`, as text. */
    public static List<String> pluck(Response r, String path, String field) {
        return r.at(path).valueStream().map(item -> item.path(field).asString()).toList();
    }

    /** The `id` of each object in the array at `path`. */
    public static List<Long> ids(Response r, String path) {
        return r.at(path).valueStream().map(item -> item.path("id").asLong()).toList();
    }
}
