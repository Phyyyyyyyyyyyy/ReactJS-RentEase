package com.rentease.domain;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.rentease.db.Db;
import com.rentease.db.Row;
import com.rentease.domain.Billing.Ledger;
import com.rentease.util.Fmt;

/**
 * In-app notifications: application results, payments, lease changes, and rent reminders.
 *
 *   notifications.notify(userId, "payment", "Your ₱8,000.00 payment was confirmed.", "/payments");
 *
 * A `key` makes a notification one-time: notifying the same user with the same key again does
 * nothing (used for reminders).
 */
@Component
public class Notifications {
    public static final List<String> NOTIFICATION_TYPES = List.of("application", "payment", "lease", "reminder");
    private static final int REMIND_DAYS_BEFORE_DUE = 5;

    private final Db db;
    private final Billing billing;

    public Notifications(Db db, Billing billing) {
        this.db = db;
        this.billing = billing;
    }

    public void notify(Long userId, String type, String message, String link) {
        notify(Arrays.asList(userId), type, message, link, null);
    }

    public void notify(Long userId, String type, String message, String link, String key) {
        notify(Arrays.asList(userId), type, message, link, key);
    }

    public void notify(Collection<Long> userIds, String type, String message, String link) {
        notify(userIds, type, message, link, null);
    }

    /** Notify several users (null and 0 ids are skipped, duplicates sent once). */
    public void notify(Collection<Long> userIds, String type, String message, String link, String key) {
        Set<Long> ids = new LinkedHashSet<>();
        for (Long id : userIds) if (id != null && id != 0) ids.add(id);
        for (Long userId : ids) {
            db.run("""
                INSERT INTO notifications (user_id, type, message, link, dedupe_key, created_at) VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING""", userId, type, message, link == null ? "" : link, key, Fmt.nowIso());
        }
    }

    /** The owner and the manager (if any) of the property a unit belongs to. */
    public List<Long> runnersOfUnit(long unitId) {
        Row row = db.get("SELECT p.owner_id, p.manager_id FROM units u JOIN properties p ON p.id = u.property_id WHERE u.id = ?",
            unitId);
        List<Long> ids = new ArrayList<>();
        if (row != null) {
            ids.add(row.lng("owner_id"));
            ids.add(row.lng("manager_id"));
        }
        return ids;
    }

    public void remindTenant(long tenantId) {
        remindTenant(tenantId, Fmt.today());
    }

    /**
     * Rent reminders for a tenant: one when this month's rent is due within 5 days and unpaid,
     * and one each month while anything is overdue. Created when the tenant opens the app, so no
     * scheduled job is needed; the key stops repeats.
     */
    public void remindTenant(long tenantId, String day) {
        List<Ledger> ledgers = billing.ledgersFor(billing.tenanciesFor(Billing.Filter.tenant(tenantId)), day);
        for (Ledger l : ledgers) {
            if (!l.active() || l.balance() == 0) continue;
            String where = l.tenancy().property().name() + " " + l.tenancy().unit().name();
            if (l.overdue() != 0) {
                notify(tenantId, "reminder", "You have " + Fmt.peso(l.overdue()) + " of overdue rent for " + where
                    + ". Please pay as soon as you can.", "/payments",
                    "overdue-" + l.tenancy().id() + "-" + Billing.monthStart(day));
            }
            Billing.Line current = l.current();
            if (current != null && current.remaining() != 0
                    && Fmt.addDays(day, REMIND_DAYS_BEFORE_DUE).compareTo(current.charge().str("due_date")) >= 0) {
                notify(tenantId, "reminder", "Rent of " + Fmt.peso(current.remaining()) + " for " + where + " is due on "
                    + current.charge().str("due_date") + ".", "/payments",
                    "due-" + l.tenancy().id() + "-" + current.charge().str("period"));
            }
        }
    }

    public static Map<String, Object> notificationJson(Row n) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", n.get("id"));
        data.put("type", n.get("type"));
        data.put("message", n.get("message"));
        data.put("link", n.get("link"));
        data.put("is_read", n.bool("is_read"));
        data.put("created_at", Fmt.iso(n.str("created_at")));
        return data;
    }
}
