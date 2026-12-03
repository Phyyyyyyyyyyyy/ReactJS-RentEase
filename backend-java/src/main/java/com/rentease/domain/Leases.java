package com.rentease.domain;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rentease.db.Db;
import com.rentease.db.Row;
import com.rentease.domain.Billing.Lease;
import com.rentease.util.Fmt;

/**
 * Leases: created when an application is approved, then renewed or terminated by the owner or
 * the property's manager. Rent is billed from the lease's start date to its end date at its
 * monthly rent (see Billing).
 *
 * A rent-to-own lease also keeps the contract: price, term, interest rate (for reference), and
 * reservation fee. It runs for the whole term, and its remaining balance is the contract price
 * minus everything paid.
 */
@Component
public class Leases {
    public static final int LEASE_MONTHS = 12;
    private static final Map<String, String> STATE_LABEL = Map.of(
        "active", "Active", "expired", "Expired", "terminated", "Terminated");
    private static final Map<String, String> TYPE_LABEL = Map.of("rent", "Rent", "rent_to_own", "Rent-to-own");

    private final Db db;

    public Leases(Db db) {
        this.db = db;
    }

    /**
     * Create the lease for a just-approved application from the unit's current terms.
     * `application` needs id, approved_at and preferred_move_in; `unit` is the unit's row.
     */
    public long createLease(Row application, Row unit) {
        String start = Billing.tenancyStart(application.str("approved_at"), application.str("preferred_move_in"));
        boolean rentToOwn = "rent_to_own".equals(unit.str("listing_type"));
        Integer termYears = unit.integer("term_years");
        int months = rentToOwn && termYears != null && termYears != 0 ? termYears * 12 : LEASE_MONTHS;
        String now = Fmt.nowIso();
        Integer interval = unit.integer("payment_interval_months");
        return db.insert("""
            INSERT INTO leases (application_id, start_date, end_date, monthly_rent, deposit, status, created_at, updated_at,
              lease_type, contract_price, term_years, interest_rate_bp, reservation_fee, payment_interval_months)
            VALUES (?, ?, ?, ?, 0, 'active', ?, ?, ?, ?, ?, ?, ?, ?)""",
            application.id(), start, Fmt.addDays(Fmt.addMonths(start, months), -1), unit.num("monthly_rent"), now, now,
            rentToOwn ? "rent_to_own" : "rent", rentToOwn ? unit.lng("contract_price") : null, rentToOwn ? termYears : null,
            rentToOwn ? unit.lng("interest_rate_bp") : null, rentToOwn ? unit.num("reservation_fee") : 0,
            interval == null || interval == 0 ? 1 : interval);
    }

    /** Give a lease to approved applications from before leases existed. Safe to run on every start. */
    public int backfillLeases() {
        List<Row> missing = db.all("""
            SELECT a.id, a.approved_at, a.preferred_move_in, u.monthly_rent, u.listing_type, u.contract_price, u.term_years,
              u.interest_rate_bp, u.reservation_fee, u.payment_interval_months
            FROM applications a JOIN units u ON u.id = a.unit_id LEFT JOIN leases l ON l.application_id = a.id
            WHERE a.status = 'approved' AND a.approved_at IS NOT NULL AND l.id IS NULL""");
        for (Row row : missing) createLease(row, row);
        return missing.size();
    }

    public static String intervalLabel(Integer months) {
        return months == null || months == 0 || months == 1 ? "Monthly" : "Every " + months + " months";
    }

    public static Map<String, Object> leaseJson(Lease lease) {
        return leaseJson(lease, Fmt.today());
    }

    public static Map<String, Object> leaseJson(Lease lease, String day) {
        if (lease == null) return null;
        String state = Billing.leaseState(lease, day);
        boolean rentToOwn = lease.rentToOwn();
        String type = rentToOwn ? "rent_to_own" : "rent";
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", lease.id());
        data.put("type", type);
        data.put("type_display", TYPE_LABEL.get(type));
        data.put("start_date", lease.startDate());
        data.put("end_date", lease.endDate());
        data.put("monthly_rent", Fmt.money(lease.monthlyRent()));
        data.put("payment_interval_months", lease.interval());
        data.put("payment_terms", intervalLabel(lease.paymentIntervalMonths()));
        // What each bill is: the monthly rate times the months it covers.
        data.put("amount_per_payment", Fmt.money(lease.monthlyRent() * lease.interval()));
        data.put("deposit", Fmt.money(lease.deposit()));
        if (rentToOwn) {
            data.put("contract_price", Fmt.money(lease.contractPrice()));
            data.put("term_years", lease.termYears());
            data.put("interest_rate", lease.interestRateBp() == null ? null : Fmt.money(lease.interestRateBp()));
            data.put("reservation_fee", Fmt.money(lease.reservationFee()));
        }
        data.put("status", state);
        data.put("status_display", STATE_LABEL.get(state));
        data.put("is_active", state.equals("active"));
        data.put("can_renew", !state.equals("terminated"));
        data.put("can_terminate", state.equals("active"));
        return data;
    }
}
