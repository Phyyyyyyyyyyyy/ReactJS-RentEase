package com.rentease;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.rentease.db.Row;
import com.rentease.domain.Billing;
import com.rentease.domain.Billing.Filter;
import com.rentease.domain.Billing.Ledger;
import com.rentease.domain.Billing.Line;
import com.rentease.domain.Billing.Tenancy;
import com.rentease.support.ApiTest;
import com.rentease.support.Client.FilePart;
import com.rentease.support.Response;
import com.rentease.util.Fmt;

/** Port of backend/test/payments.test.js. */
class PaymentsTest extends ApiTest {
    static final String REF = "1234567890123";

    @Autowired
    Billing billing;

    Row owner;
    Row otherOwner;
    Row tenant;
    Row otherTenant;
    Row unit;
    Row tenancyRow;
    String day;
    String start;

    @BeforeEach
    void setUp() {
        owner = makeUser("owner", "owner", "gcash_number", "09171234567", "gcash_name", "Ana Santos");
        otherOwner = makeUser("other_owner", "owner");
        tenant = makeUser("tenant", "tenant");
        otherTenant = makeUser("other_tenant", "tenant");
        Row prop = makeProperty(owner, "Lahug Apartments", "address", "Salinas Dr");
        unit = makeUnit(prop, "101", 8000, "occupied");
        // Approved two months ago (10 AM Manila time), so three monthly bills exist (two past, one current).
        day = Fmt.today();
        start = Billing.monthStart(Fmt.addDays(Billing.monthStart(day), -40));
        tenancyRow = makeApplication(tenant, unit, "status", "approved", "approved_at", start + "T02:00:00.000Z");
        client.login(tenant);
    }

    Tenancy tenancy() {
        return billing.tenanciesFor(Filter.id(tenancyRow.id())).get(0);
    }

    Ledger ledger() {
        return billing.buildLedger(tenancy(), true, day);
    }

    /** `amount` in pesos. */
    Row pay(long amount, String status, String method, String reference) {
        long id = db.insert("""
            INSERT INTO payments (tenancy_id, amount, method, reference_number, paid_on, status, recorded_by_id, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)""", tenancyRow.id(), amount * 100, method, reference, day, status, owner.id(), Fmt.nowIso());
        return db.get("SELECT * FROM payments WHERE id = ?", id);
    }

    Row pay(long amount) {
        return pay(amount, "confirmed", "cash", "");
    }

    // ----------------------------------------------------------------- billing

    @Test
    @DisplayName("billing: bills one charge per month, due on the last day")
    void billsMonthly() {
        Tenancy t = tenancy();
        billing.syncCharges(t, day);
        billing.syncCharges(t, day); // running twice adds nothing
        List<Row> charges = db.all("SELECT * FROM rent_charges ORDER BY period");
        assertThat(charges).hasSize(3);
        assertThat(charges.get(0).str("period")).isEqualTo(start);
        for (Row c : charges) {
            assertThat(c.str("period").substring(8)).isEqualTo("01");
            assertThat(c.str("due_date")).isEqualTo(Billing.monthEnd(c.str("period")));
            assertThat(c.num("amount")).isEqualTo(800000);
        }
    }

    @Test
    @DisplayName("billing: handles February and December month ends")
    void monthEnds() {
        assertThat(Billing.monthEnd("2028-02-10")).isEqualTo("2028-02-29");
        assertThat(Billing.monthEnd("2027-02-01")).isEqualTo("2027-02-28");
        assertThat(Billing.monthEnd("2026-12-05")).isEqualTo("2026-12-31");
    }

    @Test
    @DisplayName("billing: bills nothing before move-in")
    void nothingBeforeMoveIn() {
        db.run("UPDATE applications SET preferred_move_in = ? WHERE id = ?", Fmt.addDays(day, 60), tenancyRow.id());
        billing.syncCharges(tenancy(), day);
        assertThat(count("SELECT COUNT(*) AS n FROM rent_charges")).isZero();
    }

    @Test
    @DisplayName("billing: marks unpaid past months overdue")
    void overdue() {
        Ledger l = ledger();
        assertThat(l.balance()).isEqualTo(2400000);
        assertThat(l.overdue()).isEqualTo(1600000);
        assertThat(l.lines().stream().map(Line::state).toList()).containsExactly("overdue", "overdue", "due");
    }

    @Test
    @DisplayName("billing: applies a partial payment to the oldest month first")
    void oldestFirst() {
        pay(10000);
        Ledger l = ledger();
        assertThat(l.lines().stream().map(x -> List.of(x.state(), x.remaining())).toList())
            .containsExactly(List.of("paid", 0L), List.of("overdue", 600000L), List.of("due", 800000L));
        assertThat(l.balance()).isEqualTo(1400000);
    }

    @Test
    @DisplayName("billing: turns an upfront payment into credit")
    void upfrontCredit() {
        pay(40000);
        Ledger l = ledger();
        assertThat(l.balance()).isZero();
        assertThat(l.credit()).isEqualTo(1600000);
        assertThat(l.monthsCovered()).isEqualTo(2);
        assertThat(l.lines()).allMatch(x -> x.state().equals("paid"));
    }

    @Test
    @DisplayName("billing: counts only confirmed payments")
    void onlyConfirmed() {
        pay(8000, "pending", "gcash", REF);
        pay(8000, "rejected", "cash", "");
        Ledger l = ledger();
        assertThat(l.balance()).isEqualTo(2400000);
        assertThat(l.pendingTotal()).isEqualTo(800000);
    }

    @Test
    @DisplayName("billing: stops billing once the unit is vacated")
    void stopsWhenVacated() {
        db.run("UPDATE units SET status = 'vacant' WHERE id = ?", unit.id());
        client.get("/payments/");
        assertThat(count("SELECT COUNT(*) AS n FROM rent_charges")).isZero();
    }

    // ------------------------------------------------------------ tenant GCash

    String gcashUrl() {
        return "/payments/" + tenancyRow.id() + "/gcash/";
    }

    Response submit(Object... overrides) {
        Map<String, Object> form = map("amount", "8000", "reference_number", REF, "paid_on", day, "note", "");
        form.putAll(map(overrides));
        return client.postForm(gcashUrl(), form);
    }

    @Test
    @DisplayName("tenant GCash: shows the owner's GCash and the balance")
    void showsGcash() {
        Response r = client.get(gcashUrl());
        assertThat(r.str("gcash.name")).isEqualTo("Ana Santos");
        assertThat(r.str("gcash.number")).isEqualTo("09171234567");
        assertThat(r.isNull("gcash.qr")).isTrue();
        assertThat(r.at("gcash").size()).isEqualTo(3);
        assertThat(r.str("ledger.balance")).isEqualTo("24000.00");
        assertThat(r.str("ledger.suggested_amount")).isEqualTo("24000.00");
    }

    @Test
    @DisplayName("tenant GCash: stays pending until the owner confirms")
    void staysPending() {
        assertThat(submit().status()).isEqualTo(201);
        Row payment = db.get("SELECT * FROM payments");
        assertThat(List.of(payment.str("status"), payment.str("method"))).containsExactly("pending", "gcash");
        assertThat(payment.num("recorded_by_id")).isEqualTo(tenant.id());
        assertThat(ledger().balance()).isEqualTo(2400000);
    }

    @Test
    @DisplayName("tenant GCash: needs an unused 13-digit reference number")
    void referenceRules() {
        assertThat(submit("reference_number", "12345").has("errors.reference_number")).isTrue();
        assertThat(count("SELECT COUNT(*) AS n FROM payments")).isZero();
        submit();
        assertThat(submit("amount", "500").list("errors.reference_number").get(0)).contains("already been submitted");
        assertThat(count("SELECT COUNT(*) AS n FROM payments")).isEqualTo(1);
    }

    @Test
    @DisplayName("tenant GCash: accepts a rejected reference again")
    void rejectedReferenceReusable() {
        submit();
        db.run("UPDATE payments SET status = 'rejected'");
        submit();
        assertThat(count("SELECT COUNT(*) AS n FROM payments WHERE status = 'pending'")).isEqualTo(1);
    }

    @Test
    @DisplayName("tenant GCash: rejects a future date and a zero amount")
    void futureAndZero() {
        Response future = submit("paid_on", Fmt.addDays(day, 1));
        assertThat(future.list("errors.paid_on")).containsExactly("The payment date cannot be in the future.");
        Response zero = submit("amount", "0", "reference_number", "9999999999999");
        assertThat(zero.list("errors.amount")).containsExactly("Ensure this value is greater than or equal to 1.");
        assertThat(count("SELECT COUNT(*) AS n FROM payments")).isZero();
    }

    @Test
    @DisplayName("tenant GCash: can't pay by GCash if the owner hasn't set it up")
    void ownerWithoutGcash() {
        db.run("UPDATE users SET gcash_number = '' WHERE id = ?", owner.id());
        Response response = submit();
        assertThat(response.status()).isEqualTo(400);
        assertThat(response.str("message")).contains("has not set up GCash");
        assertThat(count("SELECT COUNT(*) AS n FROM payments")).isZero();
    }

    @Test
    @DisplayName("tenant GCash: can't pay into someone else's tenancy")
    void othersTenancy() {
        client.login(otherTenant);
        assertThat(submit().status()).isEqualTo(404);
    }

    @Test
    @DisplayName("tenant GCash: cancels your own pending submission")
    void cancelsOwn() {
        submit();
        Row payment = db.get("SELECT * FROM payments");
        assertThat(client.get("/payments/").bool("history.0.recorded_by_me")).isTrue();
        client.post("/payments/submissions/" + payment.id() + "/cancel/");
        assertThat(count("SELECT COUNT(*) AS n FROM payments")).isZero();
    }

    @Test
    @DisplayName("tenant GCash: shows the payments overview, newest month first")
    void overviewNewestFirst() {
        Response r = client.get("/payments/");
        assertThat(pluck(r, "ledgers.0.lines", "state")).containsExactly("due", "overdue", "overdue");
        assertThat(List.of(r.str("ledgers.0.balance"), r.str("ledgers.0.overdue"))).containsExactly("24000.00", "16000.00");
    }

    @Test
    @DisplayName("tenant GCash: saves a receipt screenshot")
    void savesScreenshot() {
        byte[] png = HexFormat.of().parseHex("89504e470d0a1a0a0000000d49484452000000010000000108060000001f15c489");
        assertThat(submit("proof", new FilePart("receipt.png", png)).status()).isEqualTo(201);
        assertThat(client.get("/payments/").str("history.0.proof")).matches("^/media/payment_proofs/receipt_[0-9a-f]+\\.png$");
    }

    // ---------------------------------------------------------- owner payments

    String ownerUrl() {
        return "/owner/payments/tenancy/" + tenancyRow.id() + "/";
    }

    Response record(String amount) {
        return client.post(ownerUrl(), map("amount", amount, "method", "cash", "paid_on", day, "reference_number", "",
            "note", "Paid in person"));
    }

    @Test
    @DisplayName("owner payments: records an in-person payment that counts immediately")
    void recordsInPerson() {
        client.login(owner);
        Response response = record("8000");
        assertThat(response.status()).isEqualTo(201);
        assertThat(response.str("message")).contains("₱16,000.00 still owed");
        Row payment = db.get("SELECT * FROM payments");
        assertThat(payment.str("status")).isEqualTo("confirmed");
        assertThat(payment.num("recorded_by_id")).isEqualTo(owner.id());
        assertThat(ledger().balance()).isEqualTo(1600000);
    }

    @Test
    @DisplayName("owner payments: recording the full balance marks everything paid")
    void fullBalance() {
        client.login(owner);
        record("24000");
        Ledger l = ledger();
        assertThat(List.of(l.balance(), l.credit())).containsExactly(0L, 0L);
    }

    @Test
    @DisplayName("owner payments: suggests the balance, and \"Mark paid\" totals settle up to each month")
    void suggestsBalance() {
        client.login(owner);
        Response r = client.get(ownerUrl());
        assertThat(r.str("ledger.suggested_amount")).isEqualTo("24000.00");
        assertThat(pluck(r, "ledger.lines", "through_total")).containsExactly("24000.00", "16000.00", "8000.00");
    }

    @Test
    @DisplayName("owner payments: confirms and rejects GCash payments")
    void confirmsAndRejects() {
        client.login(owner);
        Row a = pay(8000, "pending", "gcash", REF);
        Row b = pay(8000, "pending", "gcash", "3210987654321");
        client.post("/owner/payments/" + a.id() + "/confirm/");
        client.post("/owner/payments/" + b.id() + "/reject/", Map.of("reason", "Not received"));
        Row fa = reload("payments", a);
        Row fb = reload("payments", b);
        assertThat(List.of(fa.str("status"), fb.str("status"), fb.str("owner_note"))).containsExactly("confirmed", "rejected", "Not received");
        assertThat(ledger().balance()).isEqualTo(1600000);
    }

    @Test
    @DisplayName("owner payments: voids a confirmed payment")
    void voids() {
        client.login(owner);
        Row p = pay(8000);
        client.post("/owner/payments/" + p.id() + "/void/");
        Row voided = reload("payments", p);
        assertThat(voided.str("status")).isEqualTo("rejected");
        // The note says who voided it, so a manager's void isn't credited to the owner.
        assertThat(voided.str("owner_note")).matches("^Voided by .+ \\(property owner\\)$");
        assertThat(client.get(ownerUrl()).bool("history.0.voided")).isTrue();
        assertThat(ledger().balance()).isEqualTo(2400000);
    }

    @Test
    @DisplayName("owner payments: can't confirm twice or void a pending payment")
    void handledOnce() {
        client.login(owner);
        Row p = pay(8000, "pending", "gcash", REF);
        assertThat(client.post("/owner/payments/" + p.id() + "/void/").status()).isEqualTo(400);
        assertThat(reload("payments", p).str("status")).isEqualTo("pending");
        client.post("/owner/payments/" + p.id() + "/confirm/");
        assertThat(client.post("/owner/payments/" + p.id() + "/confirm/").status()).isEqualTo(400);
    }

    @Test
    @DisplayName("owner payments: gives other owners a 404")
    void othersGet404() {
        Row p = pay(8000, "pending", "gcash", REF);
        client.login(otherOwner);
        assertThat(client.get(ownerUrl()).status()).isEqualTo(404);
        assertThat(client.post("/owner/payments/" + p.id() + "/confirm/").status()).isEqualTo(404);
        assertThat(reload("payments", p).str("status")).isEqualTo("pending");
    }

    @Test
    @DisplayName("owner payments: lists tenants and pending payments in the overview")
    void ownerOverview() {
        client.login(owner);
        pay(8000, "pending", "gcash", REF);
        Response r = client.get("/owner/payments/");
        assertThat(List.of(r.size("ledgers"), r.size("pending"))).containsExactly(1, 1);
        assertThat(r.str("outstanding")).isEqualTo("24000.00");
        assertThat(r.bool("gcash_ready")).isTrue();
        assertThat(client.get("/badges/").num("pending_payments")).isEqualTo(1);
    }

    // ------------------------------------------------------ access and profile

    @Test
    @DisplayName("access: keeps the roles apart")
    void rolesApart() {
        assertThat(client.get("/owner/payments/").status()).isEqualTo(403);
        client.login(owner);
        assertThat(client.get("/payments/").status()).isEqualTo(403);
    }

    @Test
    @DisplayName("access: approval sets the tenancy start")
    void approvalSetsStart() {
        Row unit2 = makeUnit(db.get("SELECT * FROM properties WHERE id = ?", unit.num("property_id")), "102", 9000);
        Row app = makeApplication(otherTenant, unit2);
        client.login(owner);
        client.post("/owner/applications/" + app.id() + "/approve/");
        assertThat(reload("applications", app).str("approved_at")).isNotEmpty();
        Tenancy t = billing.tenanciesFor(Filter.id(app.id())).get(0);
        assertThat(t.start()).isEqualTo(day);
        assertThat(billing.ledgerFor(t).lines()).hasSize(1);
    }

    @Test
    @DisplayName("profile: shows GCash fields only to owners")
    void gcashFieldsOwnersOnly() {
        assertThat(client.get("/profile/").has("user.gcash_number")).isFalse();
        client.login(owner);
        assertThat(client.get("/profile/").str("user.gcash_number")).isEqualTo("09171234567");
    }

    @Test
    @DisplayName("profile: validates the owner's GCash number")
    void validatesGcashNumber() {
        client.login(otherOwner);
        Map<String, Object> data = map("first_name", "Ben", "last_name", "Cruz", "email", "other_owner@example.com", "phone", "",
            "gcash_name", "Ben Cruz", "gcash_number", "12345");
        assertThat(client.postForm("/profile/", data).has("errors.gcash_number")).isTrue();
        assertThat(reload("users", otherOwner).str("gcash_number")).isEmpty();
        data.put("gcash_number", "0918 765 4321");
        client.postForm("/profile/", data);
        assertThat(reload("users", otherOwner).str("gcash_number")).isEqualTo("09187654321");
        data.put("gcash_number", "09187654321");
        data.put("gcash_name", "");
        assertThat(client.postForm("/profile/", data).has("errors.gcash_name")).isTrue();
    }

    @Test
    @DisplayName("dashboard: shows rent due on the tenant dashboard")
    void tenantDashboardRent() {
        Response r = client.get("/dashboard/");
        assertThat(r.size("rent")).isEqualTo(1);
        assertThat(List.of(r.str("rent.0.balance"), r.str("rent.0.overdue"))).containsExactly("24000.00", "16000.00");
    }

    @Test
    @DisplayName("dashboard: lists the tenant's applications (open ones first) and latest payments")
    void tenantDashboardLists() {
        Row other = makeUnit(makeProperty(otherOwner, "Banilad Homes"), "B1", 9000, "vacant");
        makeApplication(tenant, other);
        pay(2000);
        Response r = client.get("/dashboard/");
        assertThat(pluck(r, "applications", "status")).containsExactly("pending", "approved");
        assertThat(List.of(r.str("applications.0.property_name"), r.str("applications.0.unit_name"),
            r.str("applications.0.monthly_rent"))).containsExactly("Banilad Homes", "B1", "9000.00");
        assertThat(r.size("recent_payments")).isEqualTo(1);
        assertThat(r.str("recent_payments.0.amount")).isEqualTo("2000.00");
        assertThat(r.isNull("rent.0.lease_end")).isTrue(); // approved without a lease record
    }

    @Test
    @DisplayName("dashboard: shows owners the payments to confirm, overdue rent, and how full each property is")
    void ownerDashboard() {
        pay(5000, "pending", "gcash", REF);
        pay(3000); // confirmed today, applied to the oldest month
        client.login(owner);
        Response r = client.get("/dashboard/");
        assertThat(r.size("pending_payments")).isEqualTo(1);
        assertThat(r.str("pending_payments.0.amount")).isEqualTo("5000.00");
        assertThat(r.str("received_this_month")).isEqualTo("3000.00");
        assertThat(List.of(r.str("outstanding"), r.str("overdue_total"))).containsExactly("21000.00", "13000.00");
        assertThat(List.of(r.size("overdue_rent"), r.num("overdue_count"))).containsExactly(1, 1L);
        assertThat(r.num("overdue_rent.0.tenancy_id")).isEqualTo(tenancyRow.id());
        assertThat(r.str("overdue_rent.0.overdue")).isEqualTo("13000.00");
        assertThat(r.num("occupied_units")).isEqualTo(1);
        assertThat(r.size("properties")).isEqualTo(1);
        assertThat(List.of(r.str("properties.0.name"), String.valueOf(r.num("properties.0.units")),
            String.valueOf(r.num("properties.0.occupied")), String.valueOf(r.num("properties.0.vacant"))))
            .containsExactly("Lahug Apartments", "1", "1", "0");

        // Another owner sees none of it.
        client.login(otherOwner);
        Response other = client.get("/dashboard/");
        assertThat(List.of(other.size("pending_payments"), other.size("overdue_rent"), other.size("properties")))
            .containsExactly(0, 0, 0);
        assertThat(other.str("received_this_month")).isEqualTo("0.00");
        assertThat(other.num("overdue_count")).isZero();
    }
}
