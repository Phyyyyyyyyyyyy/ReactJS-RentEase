package com.rentease.api;

import static com.rentease.domain.Payments.PAYMENT_ORDER;
import static com.rentease.domain.Payments.PAYMENT_SELECT;
import static com.rentease.domain.Properties.runs;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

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
import com.rentease.http.UploadedFile;
import com.rentease.media.ImageType;
import com.rentease.media.MediaStorage;
import com.rentease.util.Fmt;

/**
 * Rent payments API for tenants and property owners.
 *
 * Tenant queries are filtered by the signed-in tenant and owner queries by the signed-in owner's
 * properties, so nobody can see or change another person's payments (they get a 404).
 */
@RestController
public class PaymentsController {
    /** GCash reference numbers are 13 digits (shown on the receipt after sending money). */
    private static final Pattern GCASH_REFERENCE_RE = Pattern.compile("^\\d{13}$");
    private static final long MAX_PROOF_BYTES = 5L * 1024 * 1024;
    private static final String ALREADY_SUBMITTED = "This reference number has already been submitted.";

    private final Db db;
    private final Billing billing;
    private final Notifications notifications;
    private final MediaStorage media;

    public PaymentsController(Db db, Billing billing, Notifications notifications, MediaStorage media) {
        this.db = db;
        this.billing = billing;
        this.notifications = notifications;
        this.media = media;
    }

    private static String paidOn(Form form) {
        String date = form.date("paid_on");
        if (date != null && date.compareTo(Fmt.today()) > 0) form.error("paid_on", "The payment date cannot be in the future.");
        return date;
    }

    private boolean referenceInUse(String reference) {
        return db.get("SELECT 1 AS x FROM payments WHERE method = 'gcash' AND reference_number = ? AND status <> 'rejected'",
            reference) != null;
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
        return result;
    }

    private Tenancy tenantTenancy(String id, Row user) {
        List<Tenancy> found = billing.tenanciesFor(Filter.tenant(user.id()).andId(Ids.parse(id)));
        if (found.isEmpty()) throw ApiException.notFound();
        Tenancy tenancy = found.get(0);
        if (!Users.acceptsGcash(tenancy.owner())) {
            throw ApiException.fail(Users.displayName(tenancy.owner())
                + " has not set up GCash yet. Pay them in person, and they will record it here.");
        }
        return tenancy;
    }

    @Endpoint(roles = "tenant")
    @GetMapping("/api/payments/{id}/gcash/")
    public Map<String, Object> gcash(@PathVariable String id, @CurrentUser Row user) {
        Tenancy tenancy = tenantTenancy(id, user);
        Row owner = tenancy.owner();
        Map<String, Object> gcash = new LinkedHashMap<>();
        gcash.put("name", owner.get("gcash_name"));
        gcash.put("number", owner.get("gcash_number"));
        gcash.put("qr", ImageType.fileUrl(owner.str("gcash_qr")));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ledger", Payments.ledgerJson(billing.ledgerFor(tenancy)));
        result.put("gcash", gcash);
        result.put("today", Fmt.today());
        return result;
    }

    @Endpoint(roles = "tenant", uploads = true)
    @PostMapping("/api/payments/{id}/gcash/")
    public ResponseEntity<Map<String, Object>> submitGcash(@PathVariable String id, @CurrentUser Row user, RequestData body)
            throws IOException {
        Tenancy tenancy = tenantTenancy(id, user);
        Form form = body.form();
        Long amount = form.money("amount", true, 1);
        String reference = form.text("reference_number", 20);
        if (!reference.isEmpty() && form.ok("reference_number")) {
            if (!GCASH_REFERENCE_RE.matcher(reference).matches()) {
                form.error("reference_number", "Enter the 13-digit reference number from your GCash receipt.");
            } else if (referenceInUse(reference)) {
                form.error("reference_number", ALREADY_SUBMITTED);
            }
        }
        String date = paidOn(form);
        String note = form.optionalText("note", 255);
        UploadedFile proof = form.file("proof");
        if (proof != null) {
            if (ImageType.of(proof) == null) form.error("proof", ImageType.INVALID_IMAGE);
            else if (proof.size() > MAX_PROOF_BYTES) form.error("proof", "The screenshot must be 5 MB or smaller.");
        }
        form.check();

        String proofPath = proof != null ? media.save("payment_proofs", proof) : "";
        try {
            db.insert("""
                INSERT INTO payments (tenancy_id, amount, method, reference_number, proof, paid_on, note, status,
                  recorded_by_id, created_at)
                VALUES (?, ?, 'gcash', ?, ?, ?, ?, 'pending', ?, ?)""",
                tenancy.id(), amount, reference, proofPath, date, note, user.id(), Fmt.nowIso());
        } catch (RuntimeException error) {
            media.remove(proofPath);
            // The same reference submitted at the same moment by another request.
            if (Db.isUniqueViolation(error)) throw ApiException.formErrors(Map.of("reference_number", List.of(ALREADY_SUBMITTED)));
            throw error;
        }
        notifications.notify(notifications.runnersOfUnit(tenancy.unitId()), "payment",
            Users.displayName(tenancy.tenant()) + " sent a " + Fmt.peso(amount) + " GCash payment for " + tenancy.unit().name()
                + ". Check reference " + reference + " and confirm it.", "/owner/payments");
        return created("GCash payment of " + Fmt.peso(amount)
            + " submitted. It will count toward your balance once the owner confirms it.");
    }

    @Endpoint(roles = "tenant")
    @PostMapping("/api/payments/submissions/{id}/cancel/")
    public Map<String, Object> cancel(@PathVariable String id, @CurrentUser Row user) {
        Row payment = db.get(PAYMENT_SELECT
            + " WHERE pay.id = ? AND a.tenant_id = ? AND pay.recorded_by_id = ? AND pay.status = 'pending'",
            Ids.parse(id), user.id(), user.id());
        if (payment == null) throw ApiException.notFound();
        int changes = db.run("DELETE FROM payments WHERE id = ? AND status = 'pending'", payment.id());
        if (changes == 0) throw ApiException.notFound();
        media.remove(payment.text("proof"));
        return Map.of("message", "GCash submission cancelled.");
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
        // Managers don't receive rent themselves, so they never need to set up GCash.
        result.put("gcash_ready", "manager".equals(user.str("role")) || Users.acceptsGcash(user));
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
        String duplicate = "This GCash reference number is already recorded.";
        if ("gcash".equals(method) && !reference.isEmpty() && form.ok("reference_number") && referenceInUse(reference)) {
            form.error("reference_number", duplicate);
        }
        form.check();
        String now = Fmt.nowIso();
        try {
            db.insert("""
                INSERT INTO payments (tenancy_id, amount, method, reference_number, paid_on, note, status, recorded_by_id,
                  reviewed_at, created_at, kind)
                VALUES (?, ?, ?, ?, ?, ?, 'confirmed', ?, ?, ?, ?)""",
                tenancy.id(), amount, method, reference, date, note, user.id(), now, now, kind);
        } catch (RuntimeException error) {
            if (Db.isUniqueViolation(error)) throw ApiException.formErrors(Map.of("reference_number", List.of(duplicate)));
            throw error;
        }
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
            message = "Confirmed " + Fmt.peso(amount) + " GCash payment from " + tenant + ".";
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
            case "confirm" -> "Your " + Fmt.peso(amount) + " GCash payment for " + where + " was confirmed.";
            case "reject" -> "Your " + Fmt.peso(amount) + " payment for " + where + " was rejected"
                + (ownerNote != null && !ownerNote.isEmpty() ? ": " + ownerNote : ".");
            default -> "A " + Fmt.peso(amount) + " payment for " + where + " was voided and no longer counts toward your balance.";
        };
        notifications.notify(payment.lng("tenant_id"), "payment", tenantMessage, "/payments");
        return Map.of("message", message);
    }
}
