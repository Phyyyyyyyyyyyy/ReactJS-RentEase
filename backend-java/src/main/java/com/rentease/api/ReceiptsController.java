package com.rentease.api;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import com.rentease.db.Db;
import com.rentease.db.Row;
import com.rentease.domain.Billing;
import com.rentease.domain.Billing.Filter;
import com.rentease.domain.Billing.Ledger;
import com.rentease.domain.Billing.Tenancy;
import com.rentease.domain.Payments;
import com.rentease.domain.Users;
import com.rentease.http.ApiException;
import com.rentease.http.CurrentUser;
import com.rentease.http.Endpoint;
import com.rentease.util.Fmt;

/**
 * Official receipts: any confirmed payment has one -> GET /payments/{payment}/receipt/
 *
 * Confirmed wallet and offline payments have a printable in-app receipt.
 */
@RestController
public class ReceiptsController {
    private final Db db;
    private final Billing billing;

    public ReceiptsController(Db db, Billing billing) {
        this.db = db;
        this.billing = billing;
    }

    @Endpoint(roles = {"tenant", "owner", "manager"})
    @GetMapping("/api/payments/{id}/receipt/")
    public Map<String, Object> receipt(@PathVariable String id, @CurrentUser Row user) {
        Row p = db.get("""
            SELECT pay.*, a.tenant_id, a.unit_id, u.name AS unit_name, p.name AS property_name, p.address, p.city,
              p.owner_id, p.manager_id,
              t.username AS t_username, t.first_name AS t_first_name, t.last_name AS t_last_name, t.email AS t_email,
              t.phone AS t_phone, t.profile_photo AS t_profile_photo,
              o.username AS o_username, o.first_name AS o_first_name, o.last_name AS o_last_name
            FROM payments pay JOIN applications a ON a.id = pay.tenancy_id JOIN units u ON u.id = a.unit_id
            JOIN properties p ON p.id = u.property_id JOIN users t ON t.id = a.tenant_id JOIN users o ON o.id = p.owner_id
            WHERE pay.id = ? AND pay.status = 'confirmed'""", Ids.parse(id));
        // Only the tenant who paid, and the owner or manager of the property, can see a receipt.
        Long me = user.id();
        if (p == null || (!me.equals(p.lng("tenant_id")) && !me.equals(p.lng("owner_id")) && !Objects.equals(me, p.lng("manager_id")))) {
            throw ApiException.notFound();
        }
        List<Tenancy> tenancies = billing.tenanciesFor(Filter.id(p.num("tenancy_id")));
        Ledger ledger = tenancies.isEmpty() ? null : billing.ledgerFor(tenancies.get(0));
        String reviewed = p.str("reviewed_at");
        Map<String, Object> property = new LinkedHashMap<>();
        property.put("name", p.get("property_name"));
        property.put("address", p.get("address"));
        property.put("city", p.get("city"));
        Map<String, Object> receipt = new LinkedHashMap<>();
        receipt.put("number", "RE-" + String.format("%06d", p.id()));
        receipt.put("amount", Fmt.money(p.lng("amount")));
        receipt.put("method", p.get("method"));
        receipt.put("method_display", Payments.METHOD_LABEL.get(p.str("method")));
        String kind = Payments.kind(p);
        receipt.put("kind_display", Payments.KIND_LABEL.get(kind));
        receipt.put("reference_number", p.get("reference_number"));
        receipt.put("paid_on", p.get("paid_on"));
        receipt.put("confirmed_at", Fmt.iso(reviewed != null && !reviewed.isEmpty() ? reviewed : p.str("created_at")));
        receipt.put("note", p.get("note"));
        receipt.put("tenant", Users.userBrief(Billing.person(p, "t", p.get("tenant_id")), true));
        receipt.put("received_by", Users.displayName(Billing.person(p, "o", p.get("owner_id"))));
        receipt.put("property", property);
        receipt.put("unit", p.get("unit_name"));
        receipt.put("balance_now", ledger != null ? Fmt.money(ledger.balance()) : null);
        receipt.put("credit_now", ledger != null ? Fmt.money(ledger.credit()) : null);
        return Map.of("receipt", receipt);
    }
}
