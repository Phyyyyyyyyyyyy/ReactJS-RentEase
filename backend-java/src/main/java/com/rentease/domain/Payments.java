package com.rentease.domain;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.rentease.db.Row;
import com.rentease.domain.Billing.Ledger;
import com.rentease.domain.Billing.Line;
import com.rentease.domain.Billing.Tenancy;
import com.rentease.media.ImageType;
import com.rentease.util.Fmt;

/** Payment choices and the JSON shapes of ledgers and payments. */
public final class Payments {
    private Payments() {}

    /** Mode of payment. */
    public static final List<String[]> PAYMENT_METHODS = List.of(
        new String[] {"cash", "Cash (in person)"},
        new String[] {"check", "Check deposit"},
        new String[] {"online_bank", "Online bank deposit"},
        new String[] {"bank", "Bank transfer"},
        new String[] {"other", "Other"});
    public static final Map<String, String> METHOD_LABEL = Map.of(
        "wallet", "RentEase Wallet", "cash", "Cash (in person)", "check", "Check deposit",
        "online_bank", "Online bank deposit", "bank", "Bank transfer", "other", "Other", "gcash", "GCash");

    /**
     * What the payment is for. Reservation payments count toward a rent-to-own contract price but
     * not toward the regular (monthly) bills.
     */
    public static final List<String[]> PAYMENT_KINDS = List.of(
        new String[] {"monthly", "Rent payment"},
        new String[] {"utility", "Utility bill"},
        new String[] {"reservation", "Reservation payment"},
        new String[] {"other", "Other payment"});
    public static final Map<String, String> KIND_LABEL = Users.labels(PAYMENT_KINDS);

    private static final Map<String, String> STATUS_LABEL = Map.of(
        "pending", "Awaiting confirmation", "confirmed", "Confirmed", "rejected", "Rejected");

    /**
     * A voided payment is kept as rejected, with a note saying who voided it, e.g. "Voided by Ana
     * Reyes (property manager)". Older rows say "Voided by owner".
     */
    public static final String VOIDED_PREFIX = "Voided by ";

    public static String voidNote(Row user, String reason) {
        return VOIDED_PREFIX + Users.displayName(user) + " (" + Users.ROLE_LABEL.get(user.str("role")).toLowerCase() + ")"
            + (reason.isEmpty() ? "" : ": " + reason);
    }

    /** "gcash" etc., or "monthly" when a row has no kind. */
    public static String kind(Row p) {
        String kind = p.str("kind");
        return kind == null || kind.isEmpty() ? "monthly" : kind;
    }

    public static Map<String, Object> lineJson(Line line) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("period", line.charge().get("period"));
        data.put("due_date", line.charge().get("due_date"));
        data.put("amount", Fmt.money(line.amount()));
        data.put("paid", Fmt.money(line.paid()));
        data.put("remaining", Fmt.money(line.remaining()));
        data.put("through_total", Fmt.money(line.throughTotal()));
        data.put("state", line.state());
        data.put("label", line.label());
        return data;
    }

    public static Map<String, Object> tenancyJson(Tenancy t) {
        Map<String, Object> property = new LinkedHashMap<>();
        property.put("id", t.property().id());
        property.put("name", t.property().name());
        Map<String, Object> unit = new LinkedHashMap<>();
        unit.put("id", t.unit().id());
        unit.put("name", t.unit().name());
        unit.put("monthly_rent", Fmt.money(t.unit().monthlyRent()));
        unit.put("property", property);
        Map<String, Object> owner = Users.userBrief(t.owner());
        owner.put("phone", t.owner().get("phone"));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", t.id());
        data.put("tenancy_start", Fmt.iso(t.start()));
        data.put("tenant", Users.userBrief(t.tenant(), true));
        data.put("unit", unit);
        data.put("owner", owner);
        data.put("lease", Leases.leaseJson(t.lease()));
        return data;
    }

    public static Map<String, Object> ledgerJson(Ledger l) {
        List<Line> newestFirst = new ArrayList<>(l.lines());
        Collections.reverse(newestFirst);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("tenancy", tenancyJson(l.tenancy()));
        data.put("active", l.active());
        data.put("balance", Fmt.money(l.balance()));
        data.put("credit", Fmt.money(l.credit()));
        data.put("overdue", Fmt.money(l.overdue()));
        data.put("total_charged", Fmt.money(l.totalCharged()));
        data.put("total_paid", Fmt.money(l.totalPaid()));
        data.put("pending_total", Fmt.money(l.pendingTotal()));
        data.put("pending_count", l.pendingCount());
        data.put("months_covered", l.monthsCovered());
        data.put("suggested_amount", Fmt.money(l.suggestedAmount()));
        data.put("current", l.current() != null ? lineJson(l.current()) : null);
        data.put("lines", newestFirst.stream().map(Payments::lineJson).toList()); // newest month first
        return data;
    }

    public static final String PAYMENT_SELECT = """
        SELECT pay.*, a.tenant_id, a.unit_id, u.name AS unit_name, p.name AS property_name, p.owner_id, p.manager_id,
          t.username AS t_username, t.first_name AS t_first_name, t.last_name AS t_last_name,
          t.profile_photo AS t_profile_photo
        FROM payments pay
        JOIN applications a ON a.id = pay.tenancy_id
        JOIN units u ON u.id = a.unit_id
        JOIN properties p ON p.id = u.property_id
        JOIN users t ON t.id = a.tenant_id""";
    public static final String PAYMENT_ORDER = "ORDER BY pay.paid_on DESC, pay.created_at DESC, pay.id DESC";

    public static Map<String, Object> paymentJson(Row p, Row user) {
        String kind = kind(p);
        Long recordedBy = p.lng("recorded_by_id");
        Map<String, Object> unit = new LinkedHashMap<>();
        unit.put("id", p.get("unit_id"));
        unit.put("name", p.get("unit_name"));
        unit.put("property", Map.of("name", p.get("property_name")));
        Map<String, Object> tenancy = new LinkedHashMap<>();
        tenancy.put("id", p.get("tenancy_id"));
        tenancy.put("tenant", Users.userBrief(Billing.person(p, "t", p.get("tenant_id"))));
        tenancy.put("unit", unit);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", p.get("id"));
        data.put("amount", Fmt.money(p.lng("amount")));
        data.put("method", p.get("method"));
        data.put("method_display", METHOD_LABEL.get(p.str("method")));
        data.put("kind", kind);
        data.put("kind_display", KIND_LABEL.get(kind));
        data.put("reference_number", p.get("reference_number"));
        data.put("proof", ImageType.fileUrl(p.str("proof")));
        data.put("paid_on", p.get("paid_on"));
        data.put("note", p.get("note"));
        data.put("status", p.get("status"));
        data.put("status_display", STATUS_LABEL.get(p.str("status")));
        data.put("owner_note", p.get("owner_note"));
        data.put("voided", "rejected".equals(p.str("status")) && p.text("owner_note").startsWith(VOIDED_PREFIX));
        data.put("created_at", Fmt.iso(p.str("created_at")));
        data.put("recorded_by_owner", recordedBy != null && recordedBy != p.num("tenant_id"));
        data.put("recorded_by_me", recordedBy != null && recordedBy == user.id());
        data.put("tenancy", tenancy);
        return data;
    }
}
