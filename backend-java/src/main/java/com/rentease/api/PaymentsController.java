package com.rentease.api;

import static com.rentease.domain.Payments.PAYMENT_ORDER;
import static com.rentease.domain.Payments.PAYMENT_SELECT;
import static com.rentease.domain.Properties.runs;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import com.rentease.db.Db;
import com.rentease.db.Row;
import com.rentease.domain.Billing;
import com.rentease.domain.Billing.Filter;
import com.rentease.domain.Billing.Ledger;
import com.rentease.domain.Billing.Tenancy;
import com.rentease.domain.Notifications;
import com.rentease.domain.Payments;
import com.rentease.domain.Users;
import com.rentease.http.ApiException;
import com.rentease.http.CurrentUser;
import com.rentease.http.Endpoint;
import com.rentease.http.Form;
import com.rentease.http.RequestData;
import com.rentease.util.Fmt;

/**
 * Rent payments API for tenants and property owners.
 *
 * Tenant queries are filtered by the signed-in tenant and owner queries by the signed-in owner's
 * properties, so nobody can see or change another person's payments (they get a 404).
 */
@RestController
public class PaymentsController {
    private final Db db;
    private final Billing billing;
    private final Notifications notifications;
    public PaymentsController(Db db, Billing billing, Notifications notifications) {
        this.db = db;
        this.billing = billing;
        this.notifications = notifications;
    }

    private static String paidOn(Form form) {
        String date = form.date("paid_on");
        if (date != null && date.compareTo(Fmt.today()) > 0) form.error("paid_on", "The payment date cannot be in the future.");
        return date;
    }

    private static ResponseEntity<Map<String, Object>> created(String message) {
        return ResponseEntity.status(201).body(Map.of("message", message));
    }

    // ---------------------------------------------------------------- tenant

    @Endpoint(roles = "tenant")
    @GetMapping("/api/payments/")
    public Map<String, Object> payments(@CurrentUser Row user) {
        List<Ledger> ledgers = billing.ledgersFor(billing.tenanciesFor(Filter.tenant(user.id())));
        List<Row> history = db.all(PAYMENT_SELECT + " WHERE a.tenant_id = ? " + PAYMENT_ORDER, user.id());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ledgers", ledgers.stream().map(Payments::ledgerJson).toList());
        result.put("history", history.stream().map(p -> Payments.paymentJson(p, user)).toList());
        result.put("utilities", db.all("""
            SELECT b.*, u.name AS unit_name, p.name AS property_name FROM utility_bills b
            JOIN applications a ON a.id = b.tenancy_id JOIN units u ON u.id = a.unit_id
            JOIN properties p ON p.id = u.property_id WHERE a.tenant_id = ?
            ORDER BY CASE WHEN b.status = 'unpaid' THEN 0 ELSE 1 END, b.due_date DESC, b.id DESC""", user.id())
            .stream().map(PaymentsController::utilityJson).toList());
        return result;
    }

    private static Map<String, Object> utilityJson(Row bill) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", bill.get("id"));
        data.put("tenancy_id", bill.get("tenancy_id"));
        data.put("category", utilityLabel(bill.str("category")));
        data.put("description", bill.get("description"));
        data.put("amount", Fmt.money(bill.num("amount")));
        data.put("due_date", bill.get("due_date"));
        data.put("status", bill.get("status"));
        data.put("payment_id", bill.get("payment_id"));
        data.put("where", bill.str("property_name") + " · " + bill.str("unit_name"));
        return data;
    }

    private static String utilityLabel(String key) {
        return switch (key) {
            case "electricity" -> "Electricity";
            case "water" -> "Water";
            case "internet" -> "Internet";
            default -> "Other";
        };
    }

    // ----------------------------------------------------------------- owner

    @Endpoint(roles = {"owner", "manager"})
    @GetMapping("/api/owner/payments/")
    public Map<String, Object> ownerPayments(@CurrentUser Row user) {
        List<Ledger> ledgers = new ArrayList<>(billing.ledgersFor(billing.tenanciesFor(Filter.runner(user.id()))));
        ledgers.sort(Comparator.<Ledger>comparingInt(l -> l.active() ? 0 : 1)
            .thenComparing(Comparator.<Ledger>comparingLong(Ledger::balance).reversed())
            .thenComparing((a, b) -> Fmt.localeCompare(a.tenancy().property().name(), b.tenancy().property().name()))
            .thenComparing((a, b) -> Fmt.localeCompare(a.tenancy().unit().name(), b.tenancy().unit().name())));
        List<Row> pending = db.all(PAYMENT_SELECT + " WHERE " + runs("p") + " AND pay.status = 'pending' ORDER BY pay.created_at, pay.id",
            user.id(), user.id());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ledgers", ledgers.stream().map(Payments::ledgerJson).toList());
        result.put("pending", pending.stream().map(p -> Payments.paymentJson(p, user)).toList());
        result.put("outstanding", Fmt.money(ledgers.stream().mapToLong(Ledger::balance).sum()));
        return result;
    }

    private Tenancy ownerTenancy(String id, Row user) {
        List<Tenancy> found = billing.tenanciesFor(Filter.runner(user.id()).andId(Ids.parse(id)));
        if (found.isEmpty()) throw ApiException.notFound();
        return found.get(0);
    }

    @Endpoint(roles = {"owner", "manager"})
    @GetMapping("/api/owner/payments/tenancy/{id}/")
    public Map<String, Object> tenancy(@PathVariable String id, @CurrentUser Row user) {
        Tenancy tenancy = ownerTenancy(id, user);
        List<Row> history = db.all(PAYMENT_SELECT + " WHERE pay.tenancy_id = ? " + PAYMENT_ORDER, tenancy.id());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ledger", Payments.ledgerJson(billing.ledgerFor(tenancy)));
        result.put("history", history.stream().map(p -> Payments.paymentJson(p, user)).toList());
        result.put("utilities", db.all("""
            SELECT b.*, u.name AS unit_name, p.name AS property_name FROM utility_bills b
            JOIN applications a ON a.id = b.tenancy_id JOIN units u ON u.id = a.unit_id
            JOIN properties p ON p.id = u.property_id WHERE b.tenancy_id = ? ORDER BY b.due_date DESC, b.id DESC""",
            tenancy.id()).stream().map(PaymentsController::utilityJson).toList());
        result.put("today", Fmt.today());
        return result;
    }

    /** Record money received in person, upfront, or any other way. Counts immediately. */
    @Endpoint(roles = {"owner", "manager"})
    @PostMapping("/api/owner/payments/tenancy/{id}/")
    public ResponseEntity<Map<String, Object>> record(@PathVariable String id, @CurrentUser Row user, RequestData body) {
        Tenancy tenancy = ownerTenancy(id, user);
        Form form = body.form();
        Long amount = form.money("amount", true, 1);
        String method = form.choice("method", Payments.PAYMENT_METHODS);
        String kind = form.has("kind") ? form.choice("kind", Payments.PAYMENT_KINDS) : "monthly";
        String date = paidOn(form);
        String reference = form.optionalText("reference_number", 20);
        String note = form.optionalText("note", 255);
        form.check();
        String now = Fmt.nowIso();
        db.insert("""
                INSERT INTO payments (tenancy_id, amount, method, reference_number, paid_on, note, status, recorded_by_id,
                  reviewed_at, created_at, kind)
                VALUES (?, ?, ?, ?, ?, ?, 'confirmed', ?, ?, ?, ?)""",
                tenancy.id(), amount, method, reference, date, note, user.id(), now, now, kind);
        Ledger after = billing.ledgerFor(tenancy);
        String status = "Fully paid.";
        if (after.balance() != 0) status = Fmt.peso(after.balance()) + " still owed.";
        else if (after.credit() != 0) status = "Fully paid, with " + Fmt.peso(after.credit()) + " credit for future months.";
        notifications.notify(tenancy.tenantId(), "payment", "A " + Fmt.peso(amount) + " payment for " + tenancy.property().name()
            + " " + tenancy.unit().name() + " was recorded. " + status, "/payments");
        return created("Recorded " + Fmt.peso(amount) + " from " + Users.displayName(tenancy.tenant()) + ". " + status);
    }

    /** Which status a payment must have for each action. */
    private static final Map<String, String> ALLOWED = Map.of("confirm", "pending", "reject", "pending", "void", "confirmed");

    @Endpoint(roles = {"owner", "manager"})
    @PostMapping("/api/owner/payments/{id}/{decision}/")
    public Map<String, Object> decide(@PathVariable String id, @PathVariable String decision, @CurrentUser Row user,
            RequestData body) {
        String allowed = ALLOWED.get(decision);
        if (allowed == null) throw ApiException.notFound();
        Row payment = db.get(PAYMENT_SELECT + " WHERE pay.id = ? AND " + runs("p"), Ids.parse(id), user.id(), user.id());
        if (payment == null) throw ApiException.notFound();
        String tenant = Users.displayName(Billing.person(payment, "t", payment.get("tenant_id")));
        String handled = "That payment has already been handled.";
        if (!allowed.equals(payment.str("status"))) throw ApiException.fail(handled);

        long amount = payment.num("amount");
        String status;
        String ownerNote = payment.str("owner_note");
        String message;
        if (decision.equals("confirm")) {
            status = "confirmed";
            message = "Confirmed " + Fmt.peso(amount) + " " + payment.str("method_display") + " payment from " + tenant + ".";
        } else {
            Object reasonValue = body.get("reason");
            String reason = reasonValue instanceof String s && s.length() <= 255 ? s.strip() : "";
            status = "rejected";
            ownerNote = decision.equals("void") ? Payments.voidNote(user, reason) : reason;
            String verb = decision.equals("void") ? "Voided" : "Rejected";
            message = verb + " " + Fmt.peso(amount) + " payment from " + tenant + ". It no longer counts toward the balance.";
        }
        // Only applies if nobody handled the payment in the meantime.
        int changes = db.run("UPDATE payments SET status = ?, reviewed_at = ?, owner_note = ? WHERE id = ? AND status = ?",
            status, Fmt.nowIso(), ownerNote, payment.id(), allowed);
        if (changes == 0) throw ApiException.fail(handled);
        String where = payment.str("property_name") + " " + payment.str("unit_name");
        String tenantMessage = switch (decision) {
            case "confirm" -> "Your " + Fmt.peso(amount) + " " + payment.str("method_display") + " payment for " + where + " was confirmed.";
            case "reject" -> "Your " + Fmt.peso(amount) + " payment for " + where + " was rejected"
                + (ownerNote != null && !ownerNote.isEmpty() ? ": " + ownerNote : ".");
            default -> "A " + Fmt.peso(amount) + " payment for " + where + " was voided and no longer counts toward your balance.";
        };
        notifications.notify(payment.lng("tenant_id"), "payment", tenantMessage, "/payments");
        return Map.of("message", message);
    }
}
