package com.rentease.api;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import com.rentease.db.Db;
import com.rentease.db.Row;
import com.rentease.domain.Billing;
import com.rentease.domain.Billing.Filter;
import com.rentease.domain.Billing.Lease;
import com.rentease.domain.Billing.Ledger;
import com.rentease.domain.Billing.Tenancy;
import com.rentease.domain.Leases;
import com.rentease.domain.Payments;
import com.rentease.domain.Users;
import com.rentease.http.ApiException;
import com.rentease.http.CurrentUser;
import com.rentease.http.Endpoint;
import com.rentease.util.Csv;
import com.rentease.util.Fmt;

/**
 * Statement of account for one tenancy, like a landlord's spreadsheet: the contract terms at the
 * top, then every confirmed payment (date, description, amount, mode), then the totals. For
 * rent-to-own, the remaining balance is the contract price minus everything paid (reservation
 * included).
 *
 * Only the tenant, the property's owner, and its manager can see it.
 */
@RestController
public class StatementsController {

    private final Db db;
    private final Billing billing;

    public StatementsController(Db db, Billing billing) {
        this.db = db;
        this.billing = billing;
    }

    /** A number the way JavaScript prints it: 100 rather than 100.0. */
    private static Object jsNumber(double value) {
        return value == Math.rint(value) && Math.abs(value) < 1e15 ? (Object) (long) value : value;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> buildStatement(Tenancy tenancy) {
        Row property = db.get("SELECT * FROM properties WHERE id = ?", tenancy.property().id());
        Ledger ledger = billing.ledgerFor(tenancy);
        List<Row> payments = db.all(
            "SELECT * FROM payments WHERE tenancy_id = ? AND status = 'confirmed' ORDER BY paid_on, created_at, id", tenancy.id());
        Lease lease = tenancy.lease();
        boolean rentToOwn = lease != null && lease.rentToOwn();
        long totalPaid = payments.stream().mapToLong(p -> p.num("amount")).sum();
        long reservationPaid = payments.stream().filter(p -> "reservation".equals(p.str("kind"))).mapToLong(p -> p.num("amount")).sum();
        Long contractPrice = rentToOwn ? (lease.contractPrice() == null ? 0L : lease.contractPrice()) : null;

        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < payments.size(); i++) {
            Row p = payments.get(i);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("no", i + 1);
            row.put("id", p.get("id"));
            row.put("date", p.get("paid_on"));
            row.put("description", Payments.KIND_LABEL.get(Payments.kind(p)));
            row.put("amount", Fmt.money(p.lng("amount")));
            row.put("mode", Payments.METHOD_LABEL.get(p.str("method")));
            row.put("reference_number", p.get("reference_number"));
            row.put("note", p.get("note"));
            rows.add(row);
        }

        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("payments", payments.size());
        totals.put("total_paid", Fmt.money(totalPaid));
        totals.put("reservation_paid", Fmt.money(reservationPaid));
        totals.put("rent_paid", Fmt.money(totalPaid - reservationPaid));
        // Rent-to-own: what's left of the contract price.
        totals.put("contract_price", rentToOwn ? Fmt.money(contractPrice) : null);
        totals.put("remaining_balance", rentToOwn ? Fmt.money(Math.max(contractPrice - totalPaid, 0)) : null);
        totals.put("percent_paid", rentToOwn && contractPrice != 0
            ? jsNumber(Math.min(100, Math.round(((double) totalPaid / contractPrice) * 1000) / 10.0)) : null);
        // Bills due so far that aren't paid yet (all tenancies).
        totals.put("balance_due", Fmt.money(ledger.balance()));
        totals.put("overdue", Fmt.money(ledger.overdue()));
        totals.put("credit", Fmt.money(ledger.credit()));

        Map<String, Object> to = new LinkedHashMap<>();
        to.put("full_name", Users.displayName(tenancy.tenant()));
        to.put("email", tenancy.tenant().get("email"));
        Map<String, Object> place = new LinkedHashMap<>();
        place.put("name", property.get("name"));
        place.put("address", property.get("address"));
        place.put("city", property.get("city"));

        Map<String, Object> statement = new LinkedHashMap<>();
        statement.put("as_of", Fmt.today());
        statement.put("tenancy_id", tenancy.id());
        statement.put("to", to);
        statement.put("owner", Users.displayName(tenancy.owner()));
        statement.put("property", place);
        statement.put("unit", tenancy.unit().name());
        statement.put("lease", Leases.leaseJson(lease));
        statement.put("is_rent_to_own", rentToOwn);
        statement.put("payments", rows);
        statement.put("totals", totals);
        return statement;
    }

    /** The tenant, or the owner or manager of the property; anyone else gets a 404. */
    private Tenancy visibleTenancy(String id, Row user) {
        List<Tenancy> found = billing.tenanciesFor(Filter.id(Ids.parse(id)));
        if (found.isEmpty()) throw ApiException.notFound();
        Tenancy tenancy = found.get(0);
        Row property = db.get("SELECT owner_id, manager_id FROM properties WHERE id = ?", tenancy.property().id());
        Long me = user.id();
        if (me != tenancy.tenantId() && !me.equals(property.lng("owner_id")) && !Objects.equals(me, property.lng("manager_id"))) {
            throw ApiException.notFound();
        }
        return tenancy;
    }

    @Endpoint(roles = {"tenant", "owner", "manager"})
    @GetMapping("/api/payments/{id}/statement/")
    public Map<String, Object> statement(@PathVariable String id, @CurrentUser Row user) {
        return Map.of("statement", buildStatement(visibleTenancy(id, user)));
    }

    @SuppressWarnings("unchecked")
    @Endpoint(roles = {"tenant", "owner", "manager"})
    @GetMapping("/api/payments/{id}/statement/export/")
    public ResponseEntity<byte[]> export(@PathVariable String id, @CurrentUser Row user) {
        Map<String, Object> s = buildStatement(visibleTenancy(id, user));
        Map<String, Object> l = (Map<String, Object>) s.get("lease");
        Map<String, Object> to = (Map<String, Object>) s.get("to");
        Map<String, Object> property = (Map<String, Object>) s.get("property");
        Map<String, Object> totals = (Map<String, Object>) s.get("totals");
        boolean rentToOwn = (Boolean) s.get("is_rent_to_own");

        List<List<Object>> lines = new ArrayList<>();
        lines.add(List.of("Statement of Account"));
        lines.add(List.of());
        lines.add(List.of("Date", "As of " + s.get("as_of")));
        lines.add(List.of("To", to.get("full_name") + " (" + to.get("email") + ")"));
        lines.add(List.of("Re", s.get("unit") + ", " + property.get("name") + ", " + property.get("address") + ", " + property.get("city")));
        if (l != null) {
            lines.add(List.of("Type", l.get("type_display")));
            if (rentToOwn) {
                lines.add(List.of("Term", l.get("term_years") + " yrs / Rent to Own"));
                lines.add(row("Contract price (PHP)", l.get("contract_price")));
                lines.add(List.of("Interest rate", l.get("interest_rate") == null ? "" : l.get("interest_rate") + "% per annum"));
                lines.add(row("Reservation fee (PHP)", l.get("reservation_fee")));
            }
            lines.add(List.of("Payment terms", l.get("payment_terms") + ", PHP " + l.get("amount_per_payment") + " per payment"));
            lines.add(List.of("Lease", l.get("start_date") + " to " + l.get("end_date") + " (" + l.get("status_display") + ")"));
        }
        lines.add(List.of());
        lines.add(List.of("No.", "Payment", "Date", "Amount (PHP)", "Mode of payment", "Reference no.", "Note"));
        for (Map<String, Object> p : (List<Map<String, Object>>) s.get("payments")) {
            lines.add(row(p.get("no"), p.get("description"), p.get("date"), p.get("amount"), p.get("mode"),
                p.get("reference_number"), p.get("note")));
        }
        lines.add(List.of());
        lines.add(row("Total paid (PHP)", totals.get("total_paid")));
        if (rentToOwn) {
            lines.add(row("Remaining balance (PHP)", totals.get("remaining_balance")));
            lines.add(List.of("Paid so far", totals.get("percent_paid") + "%"));
        }
        lines.add(row("Balance due now (PHP)", totals.get("balance_due")));

        String safeName = (property.get("name") + "-" + s.get("unit")).replaceAll("[^\\w-]+", "-");
        if (safeName.length() > 60) safeName = safeName.substring(0, 60);
        return Csv.download(lines, "statement-" + safeName + "-" + s.get("as_of") + ".csv");
    }

    private static List<Object> row(Object... cells) {
        return Csv.row(cells);
    }
}
