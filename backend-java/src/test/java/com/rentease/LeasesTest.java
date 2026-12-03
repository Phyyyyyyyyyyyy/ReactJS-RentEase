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
import com.rentease.domain.Billing.Filter;
import com.rentease.domain.Billing.Ledger;
import com.rentease.domain.Billing.Tenancy;
import com.rentease.domain.Leases;
import com.rentease.support.ApiTest;
import com.rentease.support.Response;
import com.rentease.util.Fmt;

/** Port of backend/test/leases.test.js. */
class LeasesTest extends ApiTest {
    @Autowired
    Billing billing;
    @Autowired
    Leases leases;

    Row owner;
    Row manager;
    Row tenant;
    Row prop;
    Row unit;
    Row application;

    @BeforeEach
    void setUp() {
        owner = makeUser("owner", "owner");
        manager = makeUser("mgr", "manager");
        tenant = makeUser("tenant", "tenant");
        prop = makeProperty(owner, "Lahug Apartments", "address", "Salinas Dr");
        unit = makeUnit(prop, "101", 8000);
        application = makeApplication(tenant, unit);
        client.login(owner);
    }

    Response approve() {
        return client.post("/owner/applications/" + application.id() + "/approve/");
    }

    Row lease() {
        return db.get("SELECT * FROM leases WHERE application_id = ?", application.id());
    }

    Tenancy tenancy() {
        return billing.tenanciesFor(Filter.id(application.id())).get(0);
    }

    @Test
    @DisplayName("approving an application creates a 12-month lease at the unit rent")
    void approvalCreatesLease() {
        approve();
        Row l = lease();
        assertThat(List.of(l.str("start_date"), l.str("end_date"), l.num("monthly_rent"), l.str("status")))
            .containsExactly(Fmt.today(), Fmt.addDays(Fmt.addMonths(Fmt.today(), 12), -1), 800000L, "active");
        client.login(tenant);
        Response r = client.get("/leases/");
        assertThat(r.size("leases")).isEqualTo(1);
        assertThat(List.of(r.str("leases.0.status"), r.str("leases.0.monthly_rent"), r.str("leases.0.property.name")))
            .containsExactly("active", "8000.00", "Lahug Apartments");
        assertThat(client.get("/payments/").str("ledgers.0.tenancy.lease.end_date")).isEqualTo(l.str("end_date"));
    }

    @Test
    @DisplayName("starts on the preferred move-in date when that is later")
    void startsOnMoveIn() {
        String moveIn = Fmt.addDays(Fmt.today(), 20);
        db.run("UPDATE applications SET preferred_move_in = ? WHERE id = ?", moveIn, application.id());
        approve();
        assertThat(lease().str("start_date")).isEqualTo(moveIn);
    }

    @Test
    @DisplayName("bills the lease rent, not later changes to the unit rent")
    void billsLeaseRent() {
        approve();
        db.run("UPDATE units SET monthly_rent = 999900 WHERE id = ?", unit.id());
        Ledger ledger = billing.buildLedger(tenancy(), true, Fmt.today());
        assertThat(ledger.lines().get(0).charge().num("amount")).isEqualTo(800000);
    }

    @Test
    @DisplayName("renews: a later end date, and a new rent for months not billed yet")
    void renews() {
        approve();
        Row old = lease();
        Response tooEarly = client.post("/owner/leases/" + old.id() + "/renew/", Map.of("end_date", old.str("end_date")));
        assertThat(tooEarly.list("errors.end_date").get(0)).contains("must be after");
        String newEnd = Fmt.addMonths(old.str("end_date"), 12);
        Response response = client.post("/owner/leases/" + old.id() + "/renew/", Map.of("end_date", newEnd, "monthly_rent", "8500"));
        assertThat(response.str("message")).contains("renewed until");
        Row renewed = lease();
        assertThat(renewed.str("end_date")).isEqualTo(newEnd);
        assertThat(renewed.num("monthly_rent")).isEqualTo(850000);
    }

    @Test
    @DisplayName("terminates: billing stops, the unit is vacant again, and it can’t be renewed")
    void terminates() {
        approve();
        Row l = lease();
        assertThat(client.post("/owner/leases/" + l.id() + "/terminate/").status()).isEqualTo(200);
        Row ended = lease();
        assertThat(List.of(ended.str("status"), ended.str("end_date"))).containsExactly("terminated", Fmt.today());
        assertThat(reload("units", unit).str("status")).isEqualTo("vacant");
        // Months after termination are never billed.
        Ledger later = billing.buildLedger(tenancy(), true, Fmt.addMonths(Fmt.today(), 3));
        assertThat(later.lines()).hasSize(1);
        assertThat(client.post("/owner/leases/" + l.id() + "/terminate/").status()).isEqualTo(400);
        assertThat(client.post("/owner/leases/" + l.id() + "/renew/", Map.of("end_date", Fmt.addMonths(Fmt.today(), 24))).status())
            .isEqualTo(400);
    }

    @Test
    @DisplayName("a lease terminated before it starts bills nothing")
    void terminatedBeforeStart() {
        db.run("UPDATE applications SET preferred_move_in = ? WHERE id = ?", Fmt.addDays(Fmt.today(), 40), application.id());
        approve();
        client.post("/owner/leases/" + lease().id() + "/terminate/");
        Ledger ledger = billing.buildLedger(tenancy(), true, Fmt.addMonths(Fmt.today(), 3));
        assertThat(ledger.lines()).isEmpty();
    }

    @Test
    @DisplayName("an expired lease stops billing at its end date until renewed")
    void expiredStopsBilling() {
        approve();
        String start = Billing.monthStart(Fmt.addMonths(Fmt.today(), -3));
        String end = Billing.monthEnd(Fmt.addMonths(Fmt.today(), -2)); // ended last month or the month before
        db.run("UPDATE leases SET start_date = ?, end_date = ?", start, end);
        Tenancy t = tenancy();
        Ledger ledger = billing.buildLedger(t, false, Fmt.today());
        assertThat(ledger.lines().get(ledger.lines().size() - 1).charge().str("period")).isEqualTo(Billing.monthStart(end));
        client.login(tenant);
        assertThat(client.get("/leases/").str("leases.0.status")).isEqualTo("expired");
        client.login(owner);
        client.post("/owner/leases/" + t.lease().id() + "/renew/", Map.of("end_date", Fmt.addMonths(Fmt.today(), 6)));
        assertThat(client.get("/owner/payments/tenancy/" + application.id() + "/").str("ledger.tenancy.lease.status"))
            .isEqualTo("active");
    }

    @Test
    @DisplayName("sets the deposit, which must not be negative")
    void setsDeposit() {
        approve();
        Row l = lease();
        assertThat(client.put("/owner/leases/" + l.id() + "/", Map.of("deposit", "-1")).status()).isEqualTo(400);
        client.put("/owner/leases/" + l.id() + "/", Map.of("deposit", "16000"));
        assertThat(lease().num("deposit")).isEqualTo(1600000);
    }

    @Test
    @DisplayName("only the property's owner or manager can change a lease")
    void onlyRunners() {
        approve();
        Row l = lease();
        client.login(manager);
        assertThat(client.put("/owner/leases/" + l.id() + "/", Map.of("deposit", "1")).status()).isEqualTo(404); // not their property yet
        db.run("UPDATE properties SET manager_id = ? WHERE id = ?", manager.id(), prop.id());
        assertThat(client.put("/owner/leases/" + l.id() + "/", Map.of("deposit", "1")).status()).isEqualTo(200);
        client.login(makeUser("owner2", "owner"));
        assertThat(client.post("/owner/leases/" + l.id() + "/terminate/").status()).isEqualTo(404);
        client.login(tenant);
        assertThat(client.post("/owner/leases/" + l.id() + "/terminate/").status()).isEqualTo(403);
        assertThat(lease().str("status")).isEqualTo("active");
    }

    @Test
    @DisplayName("gives tenancies from before leases existed a lease")
    void backfills() {
        Row legacy = makeApplication(makeUser("t2", "tenant"), makeUnit(prop, "102", 9000),
            "status", "approved", "approved_at", Fmt.nowIso());
        assertThat(leases.backfillLeases()).isEqualTo(1);
        assertThat(leases.backfillLeases()).isZero();
        Row l = db.get("SELECT * FROM leases WHERE application_id = ?", legacy.id());
        assertThat(l.str("start_date")).isEqualTo(Fmt.today());
        assertThat(l.num("monthly_rent")).isEqualTo(900000);
    }

    @Test
    @DisplayName("adds months like a calendar (Jan 31 + 1 month = end of February)")
    void calendarMonths() {
        assertThat(Fmt.addMonths("2027-01-31", 1)).isEqualTo("2027-02-28");
        assertThat(Fmt.addMonths("2028-01-31", 1)).isEqualTo("2028-02-29");
        assertThat(Fmt.addMonths("2026-11-24", 12)).isEqualTo("2027-11-24");
        assertThat(Fmt.addMonths("2026-12-15", 1)).isEqualTo("2027-01-15");
    }
}
