package com.rentease;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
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
import com.rentease.domain.Users;
import com.rentease.support.ApiTest;
import com.rentease.support.Response;
import com.rentease.util.Fmt;

/** Port of backend/test/rent-to-own.test.js. */
class RentToOwnTest extends ApiTest {
    @Autowired
    Billing billing;

    Row owner;
    Row tenant;
    Row prop;

    @BeforeEach
    void setUp() {
        owner = makeUser("owner", "owner");
        tenant = makeUser("tenant", "tenant");
        prop = makeProperty(owner, "Lessandra Roma", "address", "Block 2 Lot 42, Lawaan", "city", "Talisay");
        client.login(owner);
    }

    static Map<String, Object> rto(Object... overrides) {
        Map<String, Object> d = map("name", "Block 2 Lot 42", "bedrooms", 3, "bathrooms", 2, "floor_area", 80, "status", "vacant",
            "listing_type", "rent_to_own", "monthly_rent", "20000", "contract_price", "3000000", "term_years", 12,
            "interest_rate", "5", "reservation_fee", "60000");
        d.putAll(map(overrides));
        return d;
    }

    static Map<String, Object> rent(Object... overrides) {
        Map<String, Object> d = map("name", "201", "bedrooms", 1, "bathrooms", 1, "floor_area", 30, "monthly_rent", "10000",
            "status", "vacant");
        d.putAll(map(overrides));
        return d;
    }

    Response addUnit(Map<String, Object> body) {
        return client.post("/owner/properties/" + prop.id() + "/units/", body);
    }

    /** Create a unit through the API, have the tenant apply, and approve it. Returns the tenancy. */
    Tenancy approved(Map<String, Object> body) {
        long unitId = addUnit(body).num("unit.id");
        Row app = makeApplication(tenant, Users.person("id", unitId));
        client.post("/owner/applications/" + app.id() + "/approve/");
        return tenancy(app.id());
    }

    Tenancy tenancy(long id) {
        return billing.tenanciesFor(Filter.id(id)).get(0);
    }

    Response record(long tenancyId, Object... body) {
        Map<String, Object> data = map("method", "check", "paid_on", Fmt.today());
        data.putAll(map(body));
        return client.post("/owner/payments/tenancy/" + tenancyId + "/", data);
    }

    // ---------------------------------------------------------- rent-to-own units

    @Test
    @DisplayName("rent-to-own units: saves the contract terms")
    void savesTerms() {
        Response response = addUnit(rto());
        assertThat(response.status()).isEqualTo(201);
        assertThat(List.of(response.str("unit.listing_type"), response.str("unit.listing_display"), response.str("unit.contract_price"),
            response.str("unit.term_years"), response.str("unit.interest_rate"), response.str("unit.reservation_fee"),
            response.str("unit.monthly_rent")))
            .containsExactly("rent_to_own", "Rent-to-own", "3000000.00", "12", "5.00", "60000.00", "20000.00");
        Response plain = addUnit(map("name", "Studio", "bedrooms", 0, "bathrooms", 1, "floor_area", 20, "monthly_rent", "8000", "status", "vacant"));
        assertThat(plain.str("unit.listing_type")).isEqualTo("rent");
        assertThat(plain.has("unit.contract_price")).isFalse();
    }

    @Test
    @DisplayName("rent-to-own units: checks the contract terms")
    void checksTerms() {
        Response r = addUnit(rto("contract_price", "", "term_years", 0, "interest_rate", "120"));
        List<String> fields = new ArrayList<>();
        r.at("errors").propertyNames().forEach(fields::add);
        assertThat(fields).containsExactlyInAnyOrder("contract_price", "interest_rate", "term_years");
        Response tooBig = addUnit(rto("monthly_rent", "4000000"));
        assertThat(tooBig.list("errors.monthly_rent").get(0)).contains("can’t be more than the contract price");
    }

    @Test
    @DisplayName("rent-to-own units: editing without the type keeps it rent-to-own")
    void editKeepsType() {
        long unitId = addUnit(rto()).num("unit.id");
        Map<String, Object> withoutType = rto("monthly_rent", "21000");
        withoutType.remove("listing_type");
        assertThat(client.put("/owner/units/" + unitId + "/", withoutType).str("unit.listing_type")).isEqualTo("rent_to_own");
    }

    @Test
    @DisplayName("rent-to-own units: the lease runs for the whole term and keeps the contract")
    void leaseRunsWholeTerm() {
        Tenancy t = approved(rto());
        assertThat(t.lease().endDate()).isEqualTo(Fmt.addDays(Fmt.addMonths(t.lease().startDate(), 144), -1));
        client.login(tenant);
        Response r = client.get("/payments/");
        assertThat(List.of(r.str("ledgers.0.tenancy.lease.type"), r.str("ledgers.0.tenancy.lease.contract_price"),
            r.str("ledgers.0.tenancy.lease.term_years"), r.str("ledgers.0.tenancy.lease.reservation_fee")))
            .containsExactly("rent_to_own", "3000000.00", "12", "60000.00");
    }

    @Test
    @DisplayName("rent-to-own units: a reservation payment counts toward the contract, not the monthly bills")
    void reservationCountsTowardContract() {
        Tenancy t = approved(rto());
        record(t.id(), "amount", "60000", "kind", "reservation", "method", "cash");
        record(t.id(), "amount", "20000", "kind", "monthly", "reference_number", "CHK-001");
        Ledger ledger = billing.buildLedger(tenancy(t.id()), true, Fmt.today());
        assertThat(ledger.balance()).isZero(); // this month's ₱20,000 is paid; the reservation didn't overpay it
        assertThat(ledger.credit()).isZero();
        Response s = client.get("/payments/" + t.id() + "/statement/");
        assertThat(s.at("statement.payments").valueStream()
            .map(p -> List.of(p.path("description").asString(), p.path("amount").asString(), p.path("mode").asString())).toList())
            .containsExactly(List.of("Reservation payment", "60000.00", "Cash (in person)"),
                List.of("Rent payment", "20000.00", "Check deposit"));
        assertThat(List.of(s.str("statement.totals.total_paid"), s.str("statement.totals.remaining_balance")))
            .containsExactly("80000.00", "2920000.00");
        assertThat(s.at("statement.totals.percent_paid").asDouble()).isEqualTo(2.7);
    }

    // ------------------------------------------------------------- payment terms

    @Test
    @DisplayName("payment terms: bills every 2 months, each bill covering 2 months")
    void everyTwoMonths() {
        Response unit = addUnit(rent("payment_interval_months", 2));
        assertThat(unit.num("unit.payment_interval_months")).isEqualTo(2);
        assertThat(unit.str("unit.payment_terms")).isEqualTo("Every 2 months");
        Tenancy t = approved(rent("name", "202", "payment_interval_months", 2));
        assertThat(t.lease().paymentIntervalMonths()).isEqualTo(2);
        String thisMonth = Billing.monthStart(Fmt.today());
        String fiveMonthsOn = Fmt.addMonths(thisMonth, 4);
        Ledger ledger = billing.buildLedger(t, true, fiveMonthsOn);
        assertThat(ledger.lines().stream().map(l -> List.<Object>of(l.charge().str("period"), l.amount(), l.months())).toList())
            .containsExactly(List.of(thisMonth, 2000000L, 2), List.of(Fmt.addMonths(thisMonth, 2), 2000000L, 2),
                List.of(Fmt.addMonths(thisMonth, 4), 2000000L, 2));
        assertThat(ledger.current().charge().str("period")).isEqualTo(fiveMonthsOn); // the bill covering this month
        Response r = client.get("/owner/payments/tenancy/" + t.id() + "/");
        assertThat(List.of(r.str("ledger.tenancy.lease.payment_terms"), r.str("ledger.tenancy.lease.amount_per_payment")))
            .containsExactly("Every 2 months", "20000.00");
    }

    @Test
    @DisplayName("payment terms: the last bill only covers the months left in the lease")
    void lastBillShorter() {
        Tenancy t = approved(rent("payment_interval_months", 5)); // 12-month lease: 5 + 5 + 2
        Ledger ledger = billing.buildLedger(t, true, Fmt.addMonths(Fmt.today(), 13));
        assertThat(ledger.lines().stream().map(Line::months).toList()).containsExactly(5, 5, 2);
        assertThat(ledger.lines().get(ledger.lines().size() - 1).amount()).isEqualTo(2000000);
    }

    @Test
    @DisplayName("payment terms: a 12-month lease starting mid-month gets 12 bills, not 13")
    void twelveBills() {
        Tenancy t = approved(rent());
        db.run("UPDATE leases SET start_date = '2025-01-15', end_date = '2026-01-14' WHERE id = ?", t.lease().id());
        Ledger ledger = billing.buildLedger(tenancy(t.id()), true, "2026-06-01");
        assertThat(ledger.lines()).hasSize(12);
        assertThat(List.of(ledger.lines().get(0).charge().str("period"), ledger.lines().get(11).charge().str("period")))
            .containsExactly("2025-01-01", "2025-12-01");
    }

    @Test
    @DisplayName("payment terms: only allows 1 to 12 months")
    void intervalRange() {
        assertThat(addUnit(rent("payment_interval_months", 0)).has("errors.payment_interval_months")).isTrue();
        assertThat(addUnit(rent("payment_interval_months", 13)).has("errors.payment_interval_months")).isTrue();
    }

    // --------------------------------------------- payment log and statement

    @Test
    @DisplayName("statement: records the mode of payment, including checks and online bank deposits")
    void modesOfPayment() {
        Tenancy t = approved(map("name", "1", "bedrooms", 1, "bathrooms", 1, "floor_area", 1, "monthly_rent", "5000", "status", "vacant"));
        for (String method : List.of("check", "online_bank")) {
            assertThat(record(t.id(), "amount", "100", "method", method).status()).isEqualTo(201);
        }
        assertThat(record(t.id(), "amount", "100", "kind", "bribe").has("errors.kind")).isTrue();
        Response history = client.get("/owner/payments/tenancy/" + t.id() + "/");
        assertThat(pluck(history, "history", "method_display")).containsExactlyInAnyOrder("Check deposit", "Online bank deposit");
    }

    @Test
    @DisplayName("statement: is visible only to the tenant, the owner, and the manager")
    void statementVisibility() {
        Tenancy t = approved(rto());
        Row manager = makeUser("mgr", "manager");
        db.run("UPDATE properties SET manager_id = ? WHERE id = ?", manager.id(), prop.id());
        for (Row user : List.of(owner, tenant, manager)) {
            client.login(user);
            assertThat(client.get("/payments/" + t.id() + "/statement/").status()).as(user.str("username")).isEqualTo(200);
        }
        for (String role : List.of("tenant", "owner")) {
            client.login(makeUser("other_" + role, role));
            assertThat(client.get("/payments/" + t.id() + "/statement/").status()).as(role).isEqualTo(404);
            assertThat(client.get("/payments/" + t.id() + "/statement/export/").status()).as(role).isEqualTo(404);
        }
    }

    @Test
    @DisplayName("statement: exports CSV like the spreadsheet")
    void exportsCsv() {
        Tenancy t = approved(rto());
        record(t.id(), "amount", "60000", "kind", "reservation", "method", "cash", "note", "=cmd()");
        Response response = client.raw("GET", "/api/payments/" + t.id() + "/statement/export/",
            Map.of("Cookie", "sessionid=" + client.cookies.get("sessionid")));
        assertThat(response.header("content-disposition")).matches("attachment; filename=\"statement-.*");
        String csv = response.text();
        for (String expected : List.of("Statement of Account", "Term,12 yrs / Rent to Own", "Contract price (PHP),3000000.00",
                "Interest rate,5.00% per annum", "1,Reservation payment", "60000.00,Cash (in person)",
                "Remaining balance (PHP),2940000.00")) {
            assertThat(csv).as(expected).contains(expected);
        }
        assertThat(csv).as("formula text is made harmless").contains("'=cmd()");
    }
}
