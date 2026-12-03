package com.rentease;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.rentease.db.Row;
import com.rentease.domain.Billing;
import com.rentease.domain.Notifications;
import com.rentease.support.ApiTest;
import com.rentease.support.Response;
import com.rentease.util.Fmt;

/** Port of backend/test/notifications.test.js. */
class NotificationsTest extends ApiTest {
    @Autowired
    Notifications notifications;

    Row owner;
    Row manager;
    Row tenant;
    Row prop;
    Row unit;

    @BeforeEach
    void setUp() {
        owner = makeUser("owner", "owner", "gcash_number", "09171234567", "gcash_name", "Ana Santos");
        manager = makeUser("mgr", "manager");
        tenant = makeUser("tenant", "tenant");
        prop = makeProperty(owner, "Lahug", "address", "A");
        db.run("UPDATE properties SET manager_id = ? WHERE id = ?", manager.id(), prop.id());
        unit = makeUnit(prop, "101", 8000);
    }

    List<Row> inbox(Row user) {
        return db.all("SELECT * FROM notifications WHERE user_id = ? ORDER BY id", user.id());
    }

    @Test
    @DisplayName("tells the owner and manager about a new application, and the tenant about the result")
    void applicationNotices() {
        client.login(tenant);
        client.post("/browse/" + prop.id() + "/apply/", Map.of("unit", unit.id()));
        assertThat(inbox(owner).get(0).str("message")).contains("Tenant Test applied for 101 at Lahug");
        assertThat(inbox(manager)).hasSize(1);

        Row loser = makeUser("loser", "tenant");
        makeApplication(loser, unit);
        Row app = db.get("SELECT id FROM applications WHERE tenant_id = ?", tenant.id());
        client.login(manager);
        client.post("/owner/applications/" + app.id() + "/approve/");
        assertThat(inbox(tenant).get(0).str("message")).contains("was approved");
        assertThat(inbox(loser).get(0).str("message")).contains("not approved: the unit has been rented");
    }

    @Test
    @DisplayName("tells the owner about GCash payments and the tenant about the decision")
    void paymentNotices() {
        Row tenancy = makeApplication(tenant, unit, "status", "approved", "approved_at", Fmt.nowIso());
        client.login(tenant);
        client.postForm("/payments/" + tenancy.id() + "/gcash/", map("amount", "8000", "reference_number", "1234567890123",
            "paid_on", Fmt.today()));
        assertThat(inbox(owner).get(0).str("message")).contains("sent a ₱8,000.00 GCash payment");
        Row payment = db.get("SELECT id FROM payments");
        client.login(owner);
        client.post("/owner/payments/" + payment.id() + "/reject/", Map.of("reason", "Not in my GCash history"));
        List<Row> tenantInbox = inbox(tenant);
        assertThat(tenantInbox.get(tenantInbox.size() - 1).str("message")).contains("was rejected: Not in my GCash history");
    }

    @Test
    @DisplayName("lists your own notifications, counts unread, and marks them read")
    void listsAndMarksRead() {
        notifications.notify(tenant.id(), "payment", "Hello", "/payments");
        notifications.notify(owner.id(), "payment", "Not yours", "/payments");
        client.login(tenant);
        Response r = client.get("/notifications/");
        assertThat(pluck(r, "notifications", "message")).containsExactly("Hello");
        assertThat(r.num("unread")).isEqualTo(1);
        assertThat(client.get("/badges/").num("unread_notifications")).isEqualTo(1);
        Row theirs = inbox(owner).get(0);
        assertThat(client.post("/notifications/" + theirs.id() + "/read/").status()).isEqualTo(404);
        client.post("/notifications/" + r.num("notifications.0.id") + "/read/");
        assertThat(client.get("/notifications/").num("unread")).isZero();
        notifications.notify(tenant.id(), "lease", "Two", "");
        notifications.notify(tenant.id(), "lease", "Three", "");
        client.post("/notifications/read-all/");
        assertThat(client.get("/notifications/").num("unread")).isZero();
        assertThat(inbox(owner).get(0).num("is_read")).isZero();
    }

    @Test
    @DisplayName("reminds a tenant about overdue rent once a month")
    void overdueReminder() {
        String twoMonthsAgo = Billing.monthStart(Fmt.addDays(Billing.monthStart(Fmt.today()), -40));
        makeApplication(tenant, unit, "status", "approved", "approved_at", twoMonthsAgo + "T02:00:00.000Z");
        db.run("UPDATE units SET status = 'occupied' WHERE id = ?", unit.id());
        notifications.remindTenant(tenant.id());
        notifications.remindTenant(tenant.id()); // no duplicate
        List<Row> reminders = inbox(tenant).stream()
            .filter(n -> n.str("type").equals("reminder") && n.str("message").contains("overdue")).toList();
        assertThat(reminders).hasSize(1);
        assertThat(reminders.get(0).str("message")).contains("₱16,000.00 of overdue rent");
    }

    @Test
    @DisplayName("reminds a tenant when rent is due within 5 days")
    void dueSoonReminder() {
        makeApplication(tenant, unit, "status", "approved", "approved_at", Fmt.nowIso());
        db.run("UPDATE units SET status = 'occupied' WHERE id = ?", unit.id());
        String dueSoon = Fmt.addDays(Billing.monthStart(Fmt.addDays(Billing.monthStart(Fmt.today()), 40)), -3); // 3 days before this month ends
        notifications.remindTenant(tenant.id(), dueSoon);
        assertThat(inbox(tenant)).anyMatch(n -> n.str("message").contains("is due on"));
    }
}
