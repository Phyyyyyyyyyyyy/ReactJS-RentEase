package com.rentease.domain;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.rentease.db.Db;
import com.rentease.db.Row;
import com.rentease.util.Fmt;

/**
 * Rent billing: monthly charges and what a tenant owes.
 *
 * A tenancy is an approved application. While its unit is occupied, the tenant owes one rent
 * charge per month, starting the month they move in (never before approval), due on the last
 * day of that month. Charges are created when a payments page or dashboard is opened, so no
 * scheduled job is needed.
 *
 * A payment counts only once it is confirmed. GCash payments submitted by the tenant wait for
 * the owner to confirm them; payments the owner records count right away. Confirmed money pays
 * off the oldest month first, and anything extra is credit for future months.
 */
@Component
public class Billing {
    private final Db db;

    public Billing(Db db) {
        this.db = db;
    }

    // ------------------------------------------------------------------ dates

    public static String monthStart(String date) {
        return date.substring(0, 8) + "01";
    }

    public static String monthEnd(String date) {
        LocalDate d = LocalDate.parse(monthStart(date));
        return d.withDayOfMonth(d.lengthOfMonth()).toString();
    }

    /** Whole months from one month-start date to another ('2026-01-01' -> '2026-03-01' = 2). */
    public static int monthsBetween(String from, String to) {
        int y1 = Integer.parseInt(from.substring(0, 4)), m1 = Integer.parseInt(from.substring(5, 7));
        int y2 = Integer.parseInt(to.substring(0, 4)), m2 = Integer.parseInt(to.substring(5, 7));
        return (y2 - y1) * 12 + (m2 - m1);
    }

    public static String nextMonth(String date) {
        return Fmt.addMonths(monthStart(date), 1);
    }

    /** First day the tenant is renting: the preferred move-in date, but never before approval. */
    public static String tenancyStart(String approvedAt, String preferredMoveIn) {
        if (approvedAt == null || approvedAt.isEmpty()) return null;
        String approved = Fmt.localDate(approvedAt);
        return preferredMoveIn != null && !preferredMoveIn.isEmpty() && preferredMoveIn.compareTo(approved) > 0
            ? preferredMoveIn : approved;
    }

    // ------------------------------------------------------------- tenancies

    /** A lease row (from the leases table, or joined into a tenancy). */
    public record Lease(long id, String startDate, String endDate, long monthlyRent, long deposit, String status,
            String terminatedAt, String leaseType, Long contractPrice, Integer termYears, Long interestRateBp,
            long reservationFee, int paymentIntervalMonths) {

        public static Lease of(Row r) {
            return of(r, "");
        }

        /** From columns named `<prefix>id`, `<prefix>start_date`, ... */
        static Lease of(Row r, String prefix) {
            return new Lease(r.num(prefix + "id"), r.str(prefix + "start_date"), r.str(prefix + "end_date"),
                r.num(prefix + "monthly_rent"), r.num(prefix + "deposit"), r.str(prefix + "status"),
                r.str(prefix + "terminated_at"), r.str(prefix + "lease_type"), r.lng(prefix + "contract_price"),
                r.integer(prefix + "term_years"), r.lng(prefix + "interest_rate_bp"), r.num(prefix + "reservation_fee"),
                r.integer(prefix + "payment_interval_months") == null ? 0 : r.integer(prefix + "payment_interval_months"));
        }

        /** Months each bill covers (1 when not set). */
        public int interval() {
            return paymentIntervalMonths > 0 ? paymentIntervalMonths : 1;
        }

        public boolean rentToOwn() {
            return "rent_to_own".equals(leaseType);
        }
    }

    public record Unit(long id, String name, long monthlyRent, String status) {}

    public record Property(long id, String name) {}

    public record Tenancy(long id, long tenantId, long unitId, String preferredMoveIn, String approvedAt, Lease lease,
            String start, long rent, int interval, Row tenant, Row owner, Unit unit, Property property) {}

    private static final String PERSON_COLUMNS = String.join(", ", personColumns("t"), personColumns("o"));

    private static String personColumns(String alias) {
        return List.of("username", "first_name", "last_name", "email", "phone", "profile_photo").stream()
            .map(col -> alias + "." + col + " AS " + alias + "_" + col).collect(Collectors.joining(", "));
    }

    private static final String TENANCY_SELECT = """
        SELECT a.id, a.tenant_id, a.unit_id, a.preferred_move_in, a.approved_at,
          u.name AS unit_name, u.monthly_rent AS unit_rent, u.status AS unit_status,
          p.id AS property_id, p.name AS property_name, p.owner_id,
          %s,
          o.gcash_name AS o_gcash_name, o.gcash_number AS o_gcash_number, o.gcash_qr AS o_gcash_qr,
          l.id AS lease_id, l.start_date AS lease_start_date, l.end_date AS lease_end_date, l.monthly_rent AS lease_monthly_rent,
          l.deposit AS lease_deposit, l.status AS lease_status, l.terminated_at AS lease_terminated_at,
          l.lease_type AS lease_lease_type, l.contract_price AS lease_contract_price, l.term_years AS lease_term_years,
          l.interest_rate_bp AS lease_interest_rate_bp, l.reservation_fee AS lease_reservation_fee,
          l.payment_interval_months AS lease_payment_interval_months
        FROM applications a
        JOIN units u ON u.id = a.unit_id
        JOIN properties p ON p.id = u.property_id
        JOIN users t ON t.id = a.tenant_id
        JOIN users o ON o.id = p.owner_id
        LEFT JOIN leases l ON l.application_id = a.id
        WHERE a.status = 'approved' AND a.approved_at IS NOT NULL""".formatted(PERSON_COLUMNS);

    /** Columns named `<prefix>_x` in `row`, as a Row { id, x, ... }. */
    public static Row person(Row row, String prefix, Object id) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", id);
        for (Map.Entry<String, Object> e : row.asMap().entrySet()) {
            if (e.getKey().startsWith(prefix + "_")) result.put(e.getKey().substring(prefix.length() + 1), e.getValue());
        }
        return new Row(result);
    }

    static Tenancy tenancyFromRow(Row r) {
        Lease lease = r.get("lease_id") != null ? Lease.of(r, "lease_") : null;
        return new Tenancy(
            r.id(), r.num("tenant_id"), r.num("unit_id"), r.str("preferred_move_in"), r.str("approved_at"), lease,
            // Tenancies approved before leases existed have no lease: billed from approval at the unit's rent.
            lease != null ? lease.startDate() : tenancyStart(r.str("approved_at"), r.str("preferred_move_in")),
            lease != null ? lease.monthlyRent() : r.num("unit_rent"),
            // Payment terms: a bill every `interval` months, each covering that many months.
            lease != null ? lease.interval() : 1,
            person(r, "t", r.get("tenant_id")), person(r, "o", r.get("owner_id")),
            new Unit(r.num("unit_id"), r.str("unit_name"), r.num("unit_rent"), r.str("unit_status")),
            new Property(r.num("property_id"), r.str("property_name")));
    }

    /** Which tenancies to list; null fields don't filter. */
    public record Filter(Long tenantId, Long ownerId, Long runnerId, Long id) {
        public static Filter tenant(long id) {
            return new Filter(id, null, null, null);
        }

        public static Filter owner(long id) {
            return new Filter(null, id, null, null);
        }

        /** Properties the user owns or manages. */
        public static Filter runner(long id) {
            return new Filter(null, null, id, null);
        }

        public static Filter id(long id) {
            return new Filter(null, null, null, id);
        }

        public Filter andId(long tenancyId) {
            return new Filter(tenantId, ownerId, runnerId, tenancyId);
        }
    }

    /** Approved applications (tenancies), newest approval first. */
    public List<Tenancy> tenanciesFor(Filter f) {
        StringBuilder sql = new StringBuilder(TENANCY_SELECT);
        List<Object> params = new ArrayList<>();
        if (f.tenantId() != null) { sql.append(" AND a.tenant_id = ?"); params.add(f.tenantId()); }
        if (f.ownerId() != null) { sql.append(" AND p.owner_id = ?"); params.add(f.ownerId()); }
        if (f.runnerId() != null) { sql.append(" AND (p.owner_id = ? OR p.manager_id = ?)"); params.add(f.runnerId()); params.add(f.runnerId()); }
        if (f.id() != null) { sql.append(" AND a.id = ?"); params.add(f.id()); }
        sql.append(" ORDER BY a.approved_at DESC, a.id DESC");
        return db.all(sql.toString(), params.toArray()).stream().map(Billing::tenancyFromRow).toList();
    }

    /** For each unit, the id of the most recently approved application. */
    public Map<Long, Long> latestApprovedByUnit(java.util.Collection<Long> unitIds) {
        Map<Long, Long> latest = new HashMap<>();
        Set<Long> ids = new LinkedHashSet<>(unitIds);
        if (ids.isEmpty()) return latest;
        String marks = ids.stream().map(i -> "?").collect(Collectors.joining(", "));
        for (Row row : db.all("""
                SELECT id, unit_id FROM applications
                WHERE status = 'approved' AND approved_at IS NOT NULL AND unit_id IN (%s)
                ORDER BY unit_id, approved_at DESC, id DESC""".formatted(marks), ids.toArray())) {
            latest.putIfAbsent(row.num("unit_id"), row.id());
        }
        return latest;
    }

    /** "active", "expired" (past its end date), or "terminated". */
    public static String leaseState(Lease lease, String day) {
        if ("terminated".equals(lease.status())) return "terminated";
        return lease.endDate().compareTo(day) < 0 ? "expired" : "active";
    }

    /**
     * A tenancy is active while its unit is occupied, no later tenant was approved for that
     * unit, and its lease (if it has one) is neither terminated nor expired.
     */
    public static boolean isActive(Tenancy t, Map<Long, Long> latest, String day) {
        return "occupied".equals(t.unit().status()) && Long.valueOf(t.id()).equals(latest.get(t.unitId()))
            && (t.lease() == null || leaseState(t.lease(), day).equals("active"));
    }

    /**
     * The last calendar month a lease is billed for. Billing is by calendar month, so a lease
     * that runs a whole number of months from a mid-month start (Nov 26 - Nov 25) ends with the
     * month before its end month: 12 bills, not 13. A lease ended on any other day (e.g.
     * terminated) is billed for the month it ended in.
     */
    public static String lastBillingMonth(String startDate, String endDate) {
        String next = Fmt.addDays(endDate, 1);
        int months = monthsBetween(monthStart(startDate), monthStart(next));
        return months > 0 && Fmt.addMonths(startDate, months).equals(next)
            ? Fmt.addMonths(monthStart(next), -1) : monthStart(endDate);
    }

    /** Create any missing charges from the tenancy's first month up to this month, or the lease's last billing month. */
    public void syncCharges(Tenancy t, String day) {
        String start = t.start();
        if (start == null || start.compareTo(day) > 0) return;
        if (t.lease() != null && t.lease().endDate().compareTo(start) < 0) return; // ended before it began
        String finalMonth = t.lease() != null ? lastBillingMonth(start, t.lease().endDate()) : null;
        String last = finalMonth != null && finalMonth.compareTo(monthStart(day)) < 0 ? finalMonth : monthStart(day);
        Set<String> existing = new HashSet<>();
        for (Row r : db.all("SELECT period FROM rent_charges WHERE tenancy_id = ?", t.id())) existing.add(r.str("period"));
        String created = Fmt.nowIso();
        int interval = t.interval() > 0 ? t.interval() : 1;
        for (String period = monthStart(start); period.compareTo(last) <= 0; period = Fmt.addMonths(period, interval)) {
            if (existing.contains(period)) continue;
            // The last bill of a lease only covers the months left in it.
            int months = finalMonth != null ? Math.min(interval, monthsBetween(period, finalMonth) + 1) : interval;
            db.run("""
                INSERT INTO rent_charges (tenancy_id, period, amount, due_date, created_at, months) VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING""", t.id(), period, t.rent() * months, monthEnd(period), created, months);
        }
    }

    // --------------------------------------------------------------- ledgers

    private static final Map<String, String> LINE_LABELS = Map.of(
        "paid", "Paid", "partial", "Partly paid", "due", "Due", "overdue", "Overdue");

    /** One month's charge and how much of it is paid. */
    public record Line(Row charge, long paid, long remaining, long throughTotal, String state, String label) {
        public long amount() {
            return charge.num("amount");
        }

        public int months() {
            Integer m = charge.integer("months");
            return m == null || m == 0 ? 1 : m;
        }
    }

    /** What the tenant owes: one line per month, plus totals. All amounts in centavos. */
    public record Ledger(Tenancy tenancy, boolean active, String today, List<Line> lines, long totalCharged,
            long totalPaid, long pendingTotal, long pendingCount, long balance, long credit, long overdue, Line current,
            long monthsCovered, long suggestedAmount) {}

    public Ledger buildLedger(Tenancy t, boolean active, String day) {
        // An ended lease (expired or terminated) still gets its remaining months up to its end date.
        if (active || (t.lease() != null && !leaseState(t.lease(), day).equals("active"))) syncCharges(t, day);
        List<Row> charges = db.all("SELECT * FROM rent_charges WHERE tenancy_id = ? ORDER BY period", t.id());
        Map<String, Long> totals = new HashMap<>();
        Map<String, Long> counts = new HashMap<>();
        // Reservation payments go toward a rent-to-own contract price, not the monthly bills.
        for (Row row : db.all("""
                SELECT status, SUM(amount) AS total, COUNT(*) AS n FROM payments
                WHERE tenancy_id = ? AND kind <> 'reservation' GROUP BY status""", t.id())) {
            totals.put(row.str("status"), row.num("total"));
            counts.put(row.str("status"), row.num("n"));
        }

        long totalCharged = charges.stream().mapToLong(c -> c.num("amount")).sum();
        long totalPaid = totals.getOrDefault("confirmed", 0L);

        // Apply confirmed payments to the oldest month first.
        List<Line> lines = new ArrayList<>();
        long available = totalPaid;
        long running = 0;
        for (Row charge : charges) {
            long amount = charge.num("amount");
            long paid = Math.min(available, amount);
            available -= paid;
            long remaining = amount - paid;
            running += remaining;
            String state;
            if (remaining == 0) state = "paid";
            else if (charge.str("due_date").compareTo(day) < 0) state = "overdue";
            else if (paid > 0) state = "partial";
            else state = "due";
            lines.add(new Line(charge, paid, remaining, running, state, LINE_LABELS.get(state)));
        }

        long rent = t.rent();
        long balance = Math.max(totalCharged - totalPaid, 0);
        long credit = Math.max(totalPaid - totalCharged, 0);
        Line last = lines.isEmpty() ? null : lines.get(lines.size() - 1);
        String thisMonth = monthStart(day);
        // This month's line, if the tenancy has started.
        Line current = last != null && last.charge().str("period").compareTo(thisMonth) <= 0
            && Fmt.addMonths(last.charge().str("period"), last.months()).compareTo(thisMonth) > 0 ? last : null;
        long overdue = lines.stream().filter(l -> l.state().equals("overdue")).mapToLong(Line::remaining).sum();
        return new Ledger(t, active, day, lines, totalCharged, totalPaid, totals.getOrDefault("pending", 0L),
            counts.getOrDefault("pending", 0L), balance, credit, overdue, current,
            // How many future months the credit pays for at the current rent.
            rent != 0 ? Math.floorDiv(credit, rent) : 0,
            // Prefill for a payment form: the balance, or one month's rent if nothing is owed (paying ahead).
            balance != 0 ? balance : rent * (t.interval() > 0 ? t.interval() : 1));
    }

    /** The ledger of one tenancy, working out whether it is still active. */
    public Ledger ledgerFor(Tenancy t) {
        String day = Fmt.today();
        Map<Long, Long> latest = latestApprovedByUnit(List.of(t.unitId()));
        return buildLedger(t, isActive(t, latest, day), day);
    }

    public List<Ledger> ledgersFor(List<Tenancy> tenancies) {
        return ledgersFor(tenancies, Fmt.today());
    }

    /** Ledgers for active tenancies, plus ended ones that still have charges or payments on record. */
    public List<Ledger> ledgersFor(List<Tenancy> tenancies, String day) {
        Map<Long, Long> latest = latestApprovedByUnit(tenancies.stream().map(Tenancy::unitId).toList());
        List<Ledger> ledgers = new ArrayList<>();
        for (Tenancy t : tenancies) {
            boolean active = isActive(t, latest, day);
            if (!active && t.lease() == null) {
                Row hasRecords = db.get("""
                    SELECT 1 AS x FROM rent_charges WHERE tenancy_id = ?
                    UNION ALL SELECT 1 AS x FROM payments WHERE tenancy_id = ?""", t.id(), t.id());
                if (hasRecords == null) continue;
            }
            ledgers.add(buildLedger(t, active, day));
        }
        return ledgers;
    }
}
