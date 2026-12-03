package com.rentease;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.rentease.db.Row;
import com.rentease.support.ApiTest;
import com.rentease.support.Response;
import com.rentease.util.Fmt;

/** Port of backend/test/manager.test.js. */
class ManagerTest extends ApiTest {
    Row owner;
    Row manager;
    Row otherManager;
    Row tenant;
    Row managed;
    Row unmanaged;
    Row managedUnit;
    Row unmanagedUnit;

    @BeforeEach
    void setUp() {
        owner = makeUser("owner", "owner", "gcash_number", "09171234567", "gcash_name", "Ana Santos");
        manager = makeUser("mgr", "manager");
        otherManager = makeUser("mgr2", "manager");
        tenant = makeUser("tenant", "tenant");
        managed = makeProperty(owner, "Managed Place", "address", "A St");
        unmanaged = makeProperty(owner, "Owner Only", "address", "B St");
        db.run("UPDATE properties SET manager_id = ? WHERE id = ?", manager.id(), managed.id());
        managedUnit = makeUnit(managed, "1A", 8000);
        unmanagedUnit = makeUnit(unmanaged, "2A", 9000);
        client.login(manager);
    }

    @Test
    @DisplayName("Property Manager: sees only the properties assigned to them")
    void seesAssigned() {
        Response r = client.get("/owner/properties/");
        assertThat(pluck(r, "properties", "name")).containsExactly("Managed Place");
        assertThat(r.str("properties.0.manager.username")).isEqualTo("mgr");
        Response detail = client.get("/owner/properties/" + managed.id() + "/");
        assertThat(detail.status()).isEqualTo(200);
        assertThat(detail.bool("can_edit")).isFalse();
        assertThat(client.get("/owner/properties/" + unmanaged.id() + "/").status()).isEqualTo(404);
    }

    @Test
    @DisplayName("Property Manager: can't change properties, units, or managers")
    void cantChange() {
        Map<String, Object> property = map("name", "X", "property_type", "house", "address", "Y", "city", "Z");
        assertThat(client.post("/owner/properties/", property).status()).isEqualTo(403);
        assertThat(client.put("/owner/properties/" + managed.id() + "/", property).status()).isEqualTo(403);
        assertThat(client.delete("/owner/properties/" + managed.id() + "/").status()).isEqualTo(403);
        assertThat(client.post("/owner/properties/" + managed.id() + "/units/", Map.of()).status()).isEqualTo(403);
        assertThat(client.put("/owner/units/" + managedUnit.id() + "/", Map.of()).status()).isEqualTo(403);
        assertThat(client.put("/owner/properties/" + managed.id() + "/manager/", Map.of("manager", otherManager.id())).status())
            .isEqualTo(403);
        assertThat(reload("properties", managed)).isNotNull();
    }

    @Test
    @DisplayName("Property Manager: reviews applications for managed properties only")
    void reviewsManaged() {
        Row mine = makeApplication(tenant, managedUnit);
        Row notMine = makeApplication(tenant, unmanagedUnit);
        assertThat(ids(client.get("/owner/applications/"), "applications")).containsExactly(mine.id());
        assertThat(client.get("/badges/").num("pending_applications")).isEqualTo(1);
        assertThat(client.post("/owner/applications/" + notMine.id() + "/approve/").status()).isEqualTo(404);
        assertThat(client.post("/owner/applications/" + mine.id() + "/approve/").status()).isEqualTo(200);
        assertThat(reload("applications", mine).str("status")).isEqualTo("approved");
    }

    @Test
    @DisplayName("Property Manager: confirms payments for managed properties only")
    void confirmsManagedPayments() {
        String approvedAt = Fmt.nowIso();
        Row tenancy = makeApplication(tenant, managedUnit, "status", "approved", "approved_at", approvedAt);
        Row other = makeApplication(tenant, unmanagedUnit, "status", "approved", "approved_at", approvedAt);
        long mine = pay(tenancy, "1111111111111", approvedAt);
        long notMine = pay(other, "2222222222222", approvedAt);
        Response overview = client.get("/owner/payments/");
        assertThat(ids(overview, "pending")).containsExactly(mine);
        assertThat(overview.bool("gcash_ready")).isTrue();
        assertThat(client.post("/owner/payments/" + notMine + "/confirm/").status()).isEqualTo(404);
        assertThat(client.post("/owner/payments/" + mine + "/confirm/").status()).isEqualTo(200);
        assertThat(client.get("/owner/payments/tenancy/" + other.id() + "/").status()).isEqualTo(404);

        // Voiding records the manager, not "owner".
        assertThat(client.post("/owner/payments/" + mine + "/void/").status()).isEqualTo(200);
        Row voided = db.get("SELECT status, owner_note FROM payments WHERE id = ?", mine);
        assertThat(voided.str("status")).isEqualTo("rejected");
        assertThat(voided.str("owner_note")).matches("^Voided by .+ \\(property manager\\)$");
        Response history = client.get("/owner/payments/tenancy/" + tenancy.id() + "/");
        assertThat(history.at("history").valueStream().filter(p -> p.path("id").asLong() == mine).findFirst().orElseThrow()
            .path("voided").asBoolean()).isTrue();
    }

    long pay(Row tenancy, String reference, String createdAt) {
        return db.insert("""
            INSERT INTO payments (tenancy_id, amount, method, reference_number, paid_on, status, recorded_by_id, created_at)
            VALUES (?, 800000, 'gcash', ?, ?, 'pending', ?, ?)""", tenancy.id(), reference, Fmt.today(), tenant.id(), createdAt);
    }

    @Test
    @DisplayName("Property Manager: gets a dashboard for the managed properties")
    void dashboard() {
        Response r = client.get("/dashboard/");
        assertThat(r.str("role")).isEqualTo("manager");
        assertThat(List.of(r.num("property_count"), r.num("unit_count"))).containsExactly(1L, 1L);
    }

    @Test
    @DisplayName("owners assigning managers: lists active managers and assigns or removes one")
    void assignsManagers() {
        client.login(owner);
        assertThat(pluck(client.get("/owner/managers/"), "managers", "username")).containsExactlyInAnyOrder("mgr", "mgr2");
        Response response = client.put("/owner/properties/" + unmanaged.id() + "/manager/", Map.of("manager", otherManager.id()));
        assertThat(response.str("message")).contains("now manages Owner Only");
        assertThat(reload("properties", unmanaged).num("manager_id")).isEqualTo(otherManager.id());
        client.put("/owner/properties/" + unmanaged.id() + "/manager/", Map.of("manager", ""));
        assertThat(reload("properties", unmanaged).get("manager_id")).isNull();
    }

    @Test
    @DisplayName("owners assigning managers: only accepts active Property Manager accounts")
    void onlyActiveManagers() {
        client.login(owner);
        for (Object bad : List.of(tenant.id(), owner.id(), 99999, "abc")) {
            Response response = client.put("/owner/properties/" + managed.id() + "/manager/", Map.of("manager", bad));
            assertThat(response.status()).as(String.valueOf(bad)).isEqualTo(400);
        }
        db.run("UPDATE users SET is_active = 0 WHERE id = ?", otherManager.id());
        assertThat(client.put("/owner/properties/" + managed.id() + "/manager/", Map.of("manager", otherManager.id())).status())
            .isEqualTo(400);
        assertThat(reload("properties", managed).num("manager_id")).isEqualTo(manager.id());
    }

    @Test
    @DisplayName("owners assigning managers: can't assign a manager to another owner's property")
    void otherOwnersProperty() {
        client.login(makeUser("owner2", "owner"));
        assertThat(client.put("/owner/properties/" + managed.id() + "/manager/", Map.of("manager", otherManager.id())).status())
            .isEqualTo(404);
    }

    @Test
    @DisplayName("owners assigning managers: other users can't list managers")
    void othersCantList() {
        client.login(tenant);
        assertThat(client.get("/owner/managers/").status()).isEqualTo(403);
    }

    @Test
    @DisplayName("upgrading an existing database: turns Staff accounts into Property Managers")
    void staffBecomesManager() {
        db.run("""
            INSERT INTO users (username, email, password, role, date_joined)
            VALUES ('ana', 'ana@example.com', 'x', 'staff', '2026-01-01T00:00:00.000Z')""");
        schema.migrate();
        assertThat(db.get("SELECT role FROM users WHERE username = 'ana'").str("role")).isEqualTo("manager");
    }
}
