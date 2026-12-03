package com.rentease;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.rentease.api.FinancesController;
import com.rentease.db.Row;
import com.rentease.support.ApiTest;
import com.rentease.support.Response;
import com.rentease.util.Fmt;

import tools.jackson.databind.JsonNode;

/** Port of backend/test/finances.test.js. */
class FinancesTest extends ApiTest {
    Row owner;
    Row apt;
    Row studio;
    Row tenancy;

    @BeforeEach
    void setUp() {
        owner = makeUser("owner", "owner");
        Row tenant = makeUser("tenant", "tenant");
        apt = makeProperty(owner, "Apartments", "address", "A");
        studio = makeProperty(owner, "Studios", "address", "B");
        Row unit = makeUnit(apt, "101", 8000, "occupied");
        tenancy = makeApplication(tenant, unit, "status", "approved", "approved_at", Fmt.nowIso());
        client.login(owner);
    }

    /** amount in pesos */
    void payment(long amount, String status, String paidOn) {
        db.insert("INSERT INTO payments (tenancy_id, amount, method, paid_on, status, created_at) VALUES (?, ?, 'cash', ?, ?, ?)",
            tenancy.id(), amount * 100, paidOn, status, Fmt.nowIso());
    }

    void payment(long amount, String status) {
        payment(amount, status, Fmt.today());
    }

    Response addExpense(Object... overrides) {
        Map<String, Object> body = map("property", apt.id(), "category", "repairs", "amount", "1500", "spent_on", Fmt.today(),
            "note", "Fixed the sink");
        body.putAll(map(overrides));
        return client.post("/owner/expenses/", body);
    }

    // ---------------------------------------------------------------- expenses

    @Test
    @DisplayName("expenses: records, lists, and deletes expenses")
    void recordsListsDeletes() {
        assertThat(addExpense().status()).isEqualTo(201);
        addExpense("property", studio.id(), "category", "utilities", "amount", "500.50");
        Response all = client.get("/owner/expenses/");
        assertThat(all.size("expenses")).isEqualTo(2);
        assertThat(all.str("total")).isEqualTo("2000.50");
        Response studios = client.get("/owner/expenses/", Map.of("property", String.valueOf(studio.id())));
        assertThat(pluck(studios, "expenses", "category_display")).containsExactly("Utilities");
        assertThat(client.delete("/owner/expenses/" + studios.num("expenses.0.id") + "/").status()).isEqualTo(200);
        assertThat(client.get("/owner/expenses/").size("expenses")).isEqualTo(1);
    }

    @Test
    @DisplayName("expenses: checks the amount, date, category, and property")
    void checksFields() {
        Response bad = client.post("/owner/expenses/", map("property", "", "category", "bribes", "amount", "-5",
            "spent_on", Fmt.addDays(Fmt.today(), 1)));
        List<String> fields = new ArrayList<>(bad.at("errors").propertyNames());
        assertThat(fields).containsExactlyInAnyOrder("amount", "category", "property", "spent_on");
        assertThat(count("SELECT COUNT(*) AS n FROM expenses")).isZero();
    }

    @Test
    @DisplayName("expenses: can't touch another owner's properties or expenses")
    void othersOff() {
        addExpense();
        long id = db.get("SELECT id FROM expenses").id();
        client.login(makeUser("owner2", "owner"));
        assertThat(addExpense().status()).isEqualTo(400); // apt isn't theirs
        assertThat(client.get("/owner/expenses/").size("expenses")).isZero();
        assertThat(client.delete("/owner/expenses/" + id + "/").status()).isEqualTo(404);
        client.login(makeUser("mgr", "manager"));
        assertThat(client.get("/owner/reports/").status()).isEqualTo(403);
    }

    // -------------------------------------------------------- financial report

    @Test
    @DisplayName("financial report: adds up rent received and expenses per property for the period")
    void report() {
        payment(8000, "confirmed");
        payment(8000, "pending"); // not received yet
        payment(5000, "rejected");
        payment(3000, "confirmed", Fmt.addDays(Fmt.today(), -400)); // outside the period
        addExpense();
        addExpense("property", studio.id(), "category", "taxes", "amount", "2500");
        Response r = client.get("/owner/reports/", Map.of("start", Fmt.addDays(Fmt.today(), -30), "end", Fmt.today()));
        assertThat(List.of(r.str("total_income"), r.str("total_expenses"), r.str("net"))).containsExactly("8000.00", "4000.00", "4000.00");
        JsonNode apartments = byName(r, "Apartments");
        assertThat(List.of(apartments.path("income").asString(), apartments.path("expenses").asString(), apartments.path("net").asString()))
            .containsExactly("8000.00", "1500.00", "6500.00");
        assertThat(byName(r, "Studios").path("net").asString()).isEqualTo("-2500.00");
        assertThat(r.at("categories").valueStream().map(c -> List.of(c.path("label").asString(), c.path("total").asString())).toList())
            .containsExactly(List.of("Repairs", "1500.00"), List.of("Taxes & fees", "2500.00"));
    }

    static JsonNode byName(Response r, String name) {
        return r.at("properties").valueStream().filter(p -> p.path("name").asString().equals(name)).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("financial report: refuses an end date before the start date")
    void endBeforeStart() {
        Response r = client.get("/owner/reports/", Map.of("start", Fmt.today(), "end", Fmt.addDays(Fmt.today(), -1)));
        assertThat(r.status()).isEqualTo(400);
    }

    @Test
    @DisplayName("financial report: exports CSV, with formula-looking text made harmless")
    void exportCsv() {
        payment(8000, "confirmed");
        addExpense("note", "=HYPERLINK(\"http://evil.example\",\"click\")");
        Response response = client.raw("GET", "/api/owner/reports/export/?start=" + Fmt.addDays(Fmt.today(), -30) + "&end=" + Fmt.today(),
            Map.of("Cookie", "sessionid=" + client.cookies.get("sessionid")));
        assertThat(response.status()).isEqualTo(200);
        assertThat(response.header("content-type")).startsWith("text/csv");
        assertThat(response.header("content-disposition")).startsWith("attachment; filename=\"rentease-report-");
        assertThat(response.text()).containsPattern("Apartments,8000\\.00,1,1500\\.00,6500\\.00");
        assertThat(response.text()).containsPattern("\"'=HYPERLINK\\(\"\"http");
    }

    // ----------------------------------------------------------- monthly chart

    @Test
    @DisplayName("monthly chart: lists the last months oldest first, across a year boundary")
    void lastMonths() {
        assertThat(FinancesController.lastMonths("2026-02-15", 4)).containsExactly("2025-11", "2025-12", "2026-01", "2026-02");
        assertThat(FinancesController.lastMonths("2026-03-31", 2)).containsExactly("2026-02", "2026-03");
    }

    static List<String> month(JsonNode m) {
        return List.of(m.path("month").asString(), m.path("income").asString(), m.path("expenses").asString(), m.path("net").asString());
    }

    @Test
    @DisplayName("monthly chart: totals confirmed rent and expenses per month, with empty months as zero")
    void monthlyTotals() {
        String thisMonth = Fmt.today().substring(0, 7);
        String lastMonth = FinancesController.lastMonths(Fmt.today(), 2).get(0);
        payment(8000, "confirmed");
        payment(8000, "confirmed", lastMonth + "-05");
        payment(8000, "pending"); // not received yet
        addExpense("amount", "1500");
        addExpense("amount", "200", "spent_on", lastMonth + "-10");
        Response r = client.get("/owner/reports/monthly/", Map.of("months", "6"));
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.size("months")).isEqualTo(6);
        List<JsonNode> months = r.at("months").valueStream().toList();
        assertThat(months.get(5).size()).isEqualTo(4);
        assertThat(month(months.get(5))).containsExactly(thisMonth, "8000.00", "1500.00", "6500.00");
        assertThat(month(months.get(4))).containsExactly(lastMonth, "8000.00", "200.00", "7800.00");
        assertThat(month(months.get(0))).containsExactly(FinancesController.lastMonths(Fmt.today(), 6).get(0), "0.00", "0.00", "0.00");
        assertThat(client.get("/owner/reports/monthly/", Map.of("months", "999")).size("months")).isEqualTo(12);
    }

    @Test
    @DisplayName("monthly chart: shows only the owner's own money and is for owners only")
    void monthlyOwnOnly() {
        payment(8000, "confirmed");
        client.login(makeUser("owner2", "owner"));
        Response r = client.get("/owner/reports/monthly/");
        assertThat(r.at("months").valueStream()).allMatch(m -> m.path("income").asString().equals("0.00")
            && m.path("expenses").asString().equals("0.00"));
        client.login(makeUser("tenant2", "tenant"));
        assertThat(client.get("/owner/reports/monthly/").status()).isEqualTo(403);
    }
}
