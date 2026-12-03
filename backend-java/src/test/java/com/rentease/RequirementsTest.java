package com.rentease;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

import com.rentease.config.AppConfig;
import com.rentease.db.Row;
import com.rentease.http.ApiErrors;
import com.rentease.support.ApiTest;
import com.rentease.support.Client;
import com.rentease.support.Response;
import com.rentease.util.Fmt;

/**
 * Port of backend/test/requirements.test.js: validation, access control, data integrity, and
 * error handling for the core feature (properties, units, applications, payments).
 */
class RequirementsTest extends ApiTest {
    Row owner;
    Row otherOwner;
    Row tenant;
    Row otherTenant;
    Row property;
    Row unit;

    @BeforeEach
    void setUp() {
        owner = makeUser("olivia", "owner");
        otherOwner = makeUser("oscar", "owner");
        tenant = makeUser("tina", "tenant");
        otherTenant = makeUser("tom", "tenant");
        property = makeProperty(owner, "Sunrise Apartments");
        unit = makeUnit(property, "Unit 1", 10000);
    }

    long rows(String table) {
        return count("SELECT COUNT(*) AS n FROM " + table);
    }

    static Map<String, Object> unitData(Object... overrides) {
        Map<String, Object> d = map("name", "Unit 2", "bedrooms", "1", "bathrooms", "1", "floor_area", "30", "monthly_rent", "12000",
            "status", "vacant");
        d.putAll(map(overrides));
        return d;
    }

    /** An approved tenancy with one confirmed payment, as the owner's records would have. */
    Row tenancyWithPayment() {
        Row app = makeApplication(tenant, unit, "status", "approved", "approved_at", Fmt.nowIso());
        db.run("UPDATE units SET status = 'occupied' WHERE id = ?", unit.id());
        db.insert("""
            INSERT INTO payments (tenancy_id, amount, method, paid_on, status, recorded_by_id, created_at)
            VALUES (?, 1000000, 'cash', ?, 'confirmed', ?, ?)""", app.id(), Fmt.today(), owner.id(), Fmt.nowIso());
        return app;
    }

    @Test
    @DisplayName("valid input: an owner adds a unit and gets a success message")
    void addsUnit() {
        client.login(owner);
        Response response = client.post("/owner/properties/" + property.id() + "/units/", unitData());
        assertThat(response.status()).isEqualTo(201);
        assertThat(response.str("message")).contains("Unit 2");
        assertThat(db.get("SELECT * FROM units WHERE name = 'Unit 2'").num("monthly_rent")).isEqualTo(1200000); // stored in centavos
    }

    @Test
    @DisplayName("invalid input: missing and negative values return field errors and save nothing")
    void fieldErrors() {
        client.login(owner);
        long before = rows("units");
        Response response = client.post("/owner/properties/" + property.id() + "/units/",
            unitData("name", "", "monthly_rent", "-500", "bedrooms", "abc"));
        assertThat(response.status()).isEqualTo(400);
        assertThat(response.str("message")).isEqualTo("Please fix the errors below.");
        assertThat(List.of("errors.name", "errors.monthly_rent", "errors.bedrooms")).allMatch(response::has);
        assertThat(rows("units")).isEqualTo(before);
    }

    @Test
    @DisplayName("invalid input: a duplicate unit name in the same property is refused")
    void duplicateUnitName() {
        client.login(owner);
        Response response = client.post("/owner/properties/" + property.id() + "/units/", unitData("name", "unit 1"));
        assertThat(response.status()).isEqualTo(400);
        assertThat(response.list("errors.name").get(0)).contains("already has a unit");
    }

    @Test
    @DisplayName("invalid input: a move-in date in the past is refused")
    void pastMoveIn() {
        client.login(tenant);
        Response response = client.post("/browse/" + property.id() + "/apply/",
            Map.of("unit", String.valueOf(unit.id()), "preferred_move_in", Fmt.addDays(Fmt.today(), -1)));
        assertThat(response.status()).isEqualTo(400);
        assertThat(response.list("errors.preferred_move_in").get(0)).contains("past");
        assertThat(rows("applications")).isZero();
    }

    @Test
    @DisplayName("no double booking: a second tenant cannot be approved for an occupied unit")
    void noDoubleBooking() {
        Row first = makeApplication(tenant, unit);
        Row second = makeApplication(otherTenant, unit);
        client.login(owner);
        assertThat(client.post("/owner/applications/" + first.id() + "/approve/").status()).isEqualTo(200);
        // Approving one tenant closes the other applications for that unit...
        assertThat(client.post("/owner/applications/" + second.id() + "/approve/").status()).isEqualTo(400);
        assertThat(reload("applications", second).str("status")).isNotEqualTo("approved");
        assertThat(count("SELECT COUNT(*) AS n FROM applications WHERE unit_id = ? AND status = 'approved'", unit.id())).isEqualTo(1);
    }

    @Test
    @DisplayName("no double booking: a pending application cannot be approved once the unit is occupied")
    void noApprovalWhenOccupied() {
        Row app = makeApplication(tenant, unit);
        db.run("UPDATE units SET status = 'occupied' WHERE id = ?", unit.id());
        client.login(owner);
        Response response = client.post("/owner/applications/" + app.id() + "/approve/");
        assertThat(response.status()).isEqualTo(400);
        assertThat(response.str("message")).contains("already occupied");
        assertThat(reload("applications", app).str("status")).isEqualTo("pending");
    }

    @Test
    @DisplayName("login required: every core feature answers 401 when signed out")
    void loginRequired() {
        for (String[] call : List.of(new String[] {"GET", "/owner/properties/"}, new String[] {"POST", "/owner/properties/"},
                new String[] {"GET", "/owner/properties/" + property.id() + "/"}, new String[] {"GET", "/browse/"},
                new String[] {"GET", "/applications/"}, new String[] {"GET", "/payments/"}, new String[] {"GET", "/owner/payments/"},
                new String[] {"GET", "/profile/"}, new String[] {"GET", "/dashboard/"})) {
            Client.Options options = Client.options();
            if (!call[0].equals("GET")) options.json(Map.of());
            assertThat(client.request(call[0], call[1], options).status()).as(call[0] + " " + call[1]).isEqualTo(401);
        }
    }

    @Test
    @DisplayName("roles: a tenant cannot use owner or admin endpoints")
    void rolesOnServer() {
        client.login(tenant);
        assertThat(client.post("/owner/properties/", Map.of("name", "Mine now")).status()).isEqualTo(403);
        assertThat(client.get("/admin/users/").status()).isEqualTo(403);
        assertThat(rows("properties")).isEqualTo(1);
    }

    @Test
    @DisplayName("blocked access: an owner cannot view, edit, or delete another owner's property by changing the ID")
    void otherOwnersProperty() {
        client.login(otherOwner);
        assertThat(client.get("/owner/properties/" + property.id() + "/").status()).isEqualTo(404);
        assertThat(client.put("/owner/properties/" + property.id() + "/", Map.of("name", "Hijacked")).status()).isEqualTo(404);
        assertThat(client.delete("/owner/properties/" + property.id() + "/").status()).isEqualTo(404);
        assertThat(client.delete("/owner/units/" + unit.id() + "/").status()).isEqualTo(404);
        assertThat(reload("properties", property).str("name")).isEqualTo("Sunrise Apartments");
        assertThat(reload("units", unit)).isNotNull();
    }

    @Test
    @DisplayName("blocked access: a tenant cannot open another tenant's application or statement")
    void otherTenantsRecords() {
        Row app = tenancyWithPayment();
        client.login(otherTenant);
        assertThat(client.get("/applications/" + app.id() + "/").status()).isEqualTo(404);
        assertThat(client.get("/payments/" + app.id() + "/statement/").status()).isEqualTo(404);
        client.login(tenant);
        assertThat(client.get("/payments/" + app.id() + "/statement/").status()).isEqualTo(200);
    }

    @Test
    @DisplayName("invalid URLs: 404 for bad, negative, huge, and unknown IDs and unknown API paths")
    void badIds() {
        client.login(owner);
        for (String url : List.of("/owner/properties/abc/", "/owner/properties/-1/", "/owner/properties/99999999999999999999/",
                "/owner/properties/999/", "/owner/units/0/", "/payments/1.5/statement/", "/owner/properties/1%2F..%2F1/", "/no-such-endpoint/")) {
            Response response = client.get(url);
            assertThat(response.status()).as(url).isEqualTo(404);
            assertThat(response.at("message").isString()).as(url).isTrue();
        }
    }

    @Test
    @DisplayName("CSRF: a POST without the CSRF token is refused")
    void csrfRequired() {
        client.login(owner);
        Response response = client.request("POST", "/owner/properties/" + property.id() + "/units/",
            Client.options().json(unitData()).csrf(false));
        assertThat(response.status()).isEqualTo(403);
        assertThat(rows("units")).isEqualTo(1);
    }

    @Test
    @DisplayName("safe methods: delete endpoints do not accept GET")
    void deleteNeedsDelete() {
        client.login(owner);
        long expense = db.insert("INSERT INTO expenses (property_id, category, amount, spent_on, created_at) VALUES (?, 'repairs', 500, ?, ?)",
            property.id(), Fmt.today(), Fmt.nowIso());
        assertThat(client.get("/owner/expenses/" + expense + "/").status()).isEqualTo(405);
        assertThat(db.get("SELECT id FROM expenses WHERE id = ?", expense)).isNotNull();
    }

    @Test
    @DisplayName("data integrity: a unit or property with a tenancy and payments cannot be deleted")
    void protectedRecords() {
        tenancyWithPayment();
        client.login(owner);
        Response response = client.delete("/owner/units/" + unit.id() + "/");
        assertThat(response.status()).isEqualTo(400);
        assertThat(response.str("message")).contains("can't be deleted");
        assertThat(client.delete("/owner/properties/" + property.id() + "/").status()).isEqualTo(400);
        assertThat(rows("payments")).isEqualTo(1);
        assertThat(reload("units", unit)).isNotNull();
    }

    @Test
    @DisplayName("data integrity: a unit with only pending applications can still be deleted")
    void pendingOnlyDeletable() {
        makeApplication(tenant, unit);
        client.login(owner);
        assertThat(client.delete("/owner/units/" + unit.id() + "/").status()).isEqualTo(200);
        assertThat(rows("units")).isZero();
        assertThat(rows("applications")).isZero();
    }

    @Test
    @DisplayName("data integrity: the database itself refuses negative amounts")
    void databaseRefusesNegative() {
        Row app = tenancyWithPayment();
        assertThatThrownBy(() -> db.insert("""
            INSERT INTO payments (tenancy_id, amount, method, paid_on, status, created_at)
            VALUES (?, -100, 'cash', ?, 'confirmed', ?)""", app.id(), Fmt.today(), Fmt.nowIso()))
            .hasMessageContaining("check constraint");
    }

    @Test
    @DisplayName("500 errors: hide the error details unless DEBUG is on")
    void hidesErrorDetails() {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/dashboard/");
        ResponseEntity<?> quiet = new ApiErrors(AppConfig.isolated(Map.of(), Path.of("."))).unexpected(new RuntimeException("secret table detail"), req);
        assertThat(quiet.getStatusCode().value()).isEqualTo(500);
        assertThat(quiet.getBody()).isEqualTo(Map.of("message", "Something went wrong on the server. Please try again."));

        ResponseEntity<?> debug = new ApiErrors(AppConfig.isolated(Map.of("DEBUG", "true"), Path.of("."))).unexpected(
            new RuntimeException("secret table detail"), req);
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) debug.getBody();
        assertThat(body.get("debug")).isEqualTo("secret table detail");
        assertThat(body).doesNotContainKey("stack");
    }
}
