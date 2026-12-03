package com.rentease.api;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;

import com.rentease.db.Db;
import com.rentease.db.Row;
import com.rentease.domain.Billing;
import com.rentease.domain.Billing.Filter;
import com.rentease.domain.Billing.Lease;
import com.rentease.domain.Billing.Tenancy;
import com.rentease.domain.Leases;
import com.rentease.domain.Notifications;
import com.rentease.domain.Users;
import com.rentease.http.ApiException;
import com.rentease.http.CurrentUser;
import com.rentease.http.Endpoint;
import com.rentease.http.Form;
import com.rentease.http.RequestData;
import com.rentease.util.Fmt;

/**
 * Leasing API: tenants view their leases; owners and property managers renew, terminate, or set
 * the deposit of leases on the properties they run.
 */
@RestController
public class LeasesController {
    private static final String ONLY_ACTIVE = "Only an active lease can be terminated.";

    private final Db db;
    private final Billing billing;
    private final Notifications notifications;

    public LeasesController(Db db, Billing billing, Notifications notifications) {
        this.db = db;
        this.billing = billing;
        this.notifications = notifications;
    }

    /** Leases are found through their tenancy, filtered by who's asking (404 for anyone else's). */
    private Tenancy runnerTenancyByLease(String id, Row user) {
        long leaseId = Ids.parse(id);
        Row row = db.get("SELECT application_id FROM leases WHERE id = ?", leaseId);
        List<Tenancy> found = row == null ? List.of()
            : billing.tenanciesFor(Filter.runner(user.id()).andId(row.num("application_id")));
        if (found.isEmpty()) throw ApiException.notFound();
        return found.get(0);
    }

    @Endpoint(roles = "tenant")
    @GetMapping("/api/leases/")
    public Map<String, Object> leases(@CurrentUser Row user) {
        List<Map<String, Object>> leases = billing.tenanciesFor(Filter.tenant(user.id())).stream()
            .filter(t -> t.lease() != null)
            .map(t -> {
                Map<String, Object> data = new LinkedHashMap<>(Leases.leaseJson(t.lease()));
                data.put("tenancy_id", t.id());
                Map<String, Object> unit = new LinkedHashMap<>();
                unit.put("id", t.unit().id());
                unit.put("name", t.unit().name());
                Map<String, Object> property = new LinkedHashMap<>();
                property.put("id", t.property().id());
                property.put("name", t.property().name());
                data.put("unit", unit);
                data.put("property", property);
                return data;
            }).toList();
        return Map.of("leases", leases);
    }

    /** Set the security deposit (money held, not rent; it doesn't count toward the balance). */
    @Endpoint(roles = {"owner", "manager"})
    @PutMapping("/api/owner/leases/{id}/")
    public Map<String, Object> setDeposit(@PathVariable String id, @CurrentUser Row user, RequestData body) {
        Tenancy tenancy = runnerTenancyByLease(id, user);
        Form form = body.form();
        Long deposit = form.money("deposit", true, 0);
        form.check();
        db.run("UPDATE leases SET deposit = ?, updated_at = ? WHERE id = ?", deposit, Fmt.nowIso(), tenancy.lease().id());
        return Map.of("message", "Deposit for " + tenancy.unit().name() + " set to " + Fmt.peso(deposit) + ".");
    }

    @Endpoint(roles = {"owner", "manager"})
    @PostMapping("/api/owner/leases/{id}/renew/")
    public Map<String, Object> renew(@PathVariable String id, @CurrentUser Row user, RequestData body) {
        Tenancy tenancy = runnerTenancyByLease(id, user);
        Lease lease = tenancy.lease();
        if (Billing.leaseState(lease, Fmt.today()).equals("terminated")) {
            throw ApiException.fail("A terminated lease can’t be renewed. The tenant needs to apply again.");
        }
        Form form = body.form();
        String endDate = form.date("end_date");
        // A new rent applies to months not billed yet.
        Long rent = form.money("monthly_rent", false, null);
        if (endDate != null && form.ok("end_date") && endDate.compareTo(lease.endDate()) <= 0) {
            form.error("end_date", "The new end date must be after the current one (" + lease.endDate() + ").");
        }
        if (rent != null && form.ok("monthly_rent") && rent <= 0) form.error("monthly_rent", "Monthly rent must be greater than zero.");
        form.check();
        db.run("UPDATE leases SET end_date = ?, monthly_rent = ?, status = ?, updated_at = ? WHERE id = ?",
            endDate, rent != null ? rent : lease.monthlyRent(), "active", Fmt.nowIso(), lease.id());
        notifications.notify(tenancy.tenantId(), "lease", "Your lease for " + tenancy.property().name() + " "
            + tenancy.unit().name() + " was renewed until " + endDate + ".", "/payments");
        return Map.of("message", "Lease for " + tenancy.unit().name() + " renewed until " + endDate + ".");
    }

    @Endpoint(roles = {"owner", "manager"})
    @PostMapping("/api/owner/leases/{id}/terminate/")
    public Map<String, Object> terminate(@PathVariable String id, @CurrentUser Row user) {
        Tenancy tenancy = runnerTenancyByLease(id, user);
        Lease lease = tenancy.lease();
        String day = Fmt.today();
        if (!Billing.leaseState(lease, day).equals("active")) throw ApiException.fail(ONLY_ACTIVE);
        // Billing stops after this month. A lease ended before it started bills nothing.
        String end = lease.startDate().compareTo(day) > 0 ? Fmt.addDays(lease.startDate(), -1) : day;
        String now = Fmt.nowIso();
        db.tx(() -> {
            int changes = db.run("""
                UPDATE leases SET status = 'terminated', end_date = ?, terminated_at = ?, updated_at = ?
                WHERE id = ? AND status = 'active'""",
                end.compareTo(lease.endDate()) < 0 ? end : lease.endDate(), now, now, lease.id());
            if (changes == 0) throw ApiException.fail(ONLY_ACTIVE);
            // The unit is free again if this was its current tenant.
            Map<Long, Long> latest = billing.latestApprovedByUnit(List.of(tenancy.unitId()));
            if (Long.valueOf(tenancy.id()).equals(latest.get(tenancy.unitId()))) {
                db.run("UPDATE units SET status = 'vacant' WHERE id = ?", tenancy.unitId());
            }
        });
        notifications.notify(tenancy.tenantId(), "lease", "Your lease for " + tenancy.property().name() + " "
            + tenancy.unit().name() + " was terminated.", "/payments");
        return Map.of("message", "Lease for " + Users.displayName(tenancy.tenant()) + " (" + tenancy.unit().name()
            + ") terminated. The unit is now vacant.");
    }
}
