package com.rentease.api;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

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

/** Sandbox wallet: balances and ledger movements are internal test credits only. */
@RestController
public class WalletController {
    private static final long MAX_TOP_UP = 5_000_000L; // ₱50,000 per simulated checkout
    private static final List<String> UTILITY_TYPES = List.of("Electricity", "Water", "Internet", "Other");

    private final Db db;
    private final Billing billing;
    private final Notifications notifications;

    public WalletController(Db db, Billing billing, Notifications notifications) {
        this.db = db;
        this.billing = billing;
        this.notifications = notifications;
    }

    private void ensureWallet(long userId) {
        db.run("INSERT INTO wallets (user_id, balance, updated_at) VALUES (?, 0, ?) ON CONFLICT (user_id) DO NOTHING",
            userId, Fmt.nowIso());
    }

    private long lockBalance(long userId) {
        ensureWallet(userId);
        Row row = db.get("SELECT balance FROM wallets WHERE user_id = ? FOR UPDATE", userId);
        return row.num("balance");
    }

    private long changeBalance(long userId, long delta, String type, long paymentId, Long utilityBillId,
            String reference, String note, String at) {
        long current = lockBalance(userId);
        if (current + delta < 0) throw ApiException.fail("Your wallet does not have enough funds.");
        long next = current + delta;
        db.run("UPDATE wallets SET balance = ?, updated_at = ? WHERE user_id = ?", next, at, userId);
        db.run("""
            INSERT INTO wallet_transactions (user_id, type, amount, balance_after, payment_id, utility_bill_id,
              reference, note, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            userId, type, Math.abs(delta), next, paymentId == 0 ? null : paymentId, utilityBillId, reference, note, at);
        return next;
    }

    private Map<String, Object> transactionJson(Row row) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", row.get("id"));
        data.put("type", row.get("type"));
        data.put("amount", Fmt.money(row.num("amount")));
        data.put("balance_after", Fmt.money(row.num("balance_after")));
        data.put("reference", row.get("reference"));
        data.put("note", row.get("note"));
        data.put("created_at", Fmt.iso(row.str("created_at")));
        data.put("payment_id", row.get("payment_id"));
        return data;
    }

    @Endpoint(roles = {"tenant", "owner"})
    @GetMapping("/api/wallet/")
    public Map<String, Object> wallet(@CurrentUser Row user) {
        ensureWallet(user.id());
        Row account = db.get("SELECT balance FROM wallets WHERE user_id = ?", user.id());
        List<Row> history = db.all("SELECT * FROM wallet_transactions WHERE user_id = ? ORDER BY created_at DESC, id DESC LIMIT 100",
            user.id());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("balance", Fmt.money(account.num("balance")));
        result.put("sandbox", true);
        result.put("history", history.stream().map(this::transactionJson).toList());
        return result;
    }

    @Endpoint(roles = "tenant")
    @PostMapping("/api/wallet/top-ups/")
    public Map<String, Object> topUp(@CurrentUser Row user, RequestData body) {
        Form form = body.form();
        Long amount = form.money("amount", true, 1);
        String gateway = form.choice("gateway", List.of(new String[] {"mock_gcash", "Mock GCash"}, new String[] {"mock_maya", "Mock Maya"}));
        if (amount != null && amount > MAX_TOP_UP) form.error("amount", "Sandbox top-ups are limited to ₱50,000 each.");
        form.check();
        String at = Fmt.nowIso();
        String reference = "SANDBOX-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        db.tx(() -> changeBalance(user.id(), amount, "sandbox_top_up", 0, null, reference,
            "Simulated " + ("mock_maya".equals(gateway) ? "Maya" : "GCash") + " sandbox top-up", at));
        return Map.of("message", "Sandbox top-up of " + Fmt.peso(amount) + " completed.", "reference", reference);
    }

    @Endpoint(roles = "tenant")
    @PostMapping("/api/wallet/rent/{id}/pay/")
    public Map<String, Object> payRent(@PathVariable String id, @CurrentUser Row user, RequestData body) {
        Tenancy tenancy = tenantTenancy(id, user);
        Form form = body.form();
        Long amount = form.money("amount", true, 1);
        form.check();
        String at = Fmt.nowIso();
        String reference = "WALLET-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        db.tx(() -> {
            long available = lockBalance(user.id());
            Ledger ledger = billing.ledgerFor(tenancy);
            if (!ledger.active()) throw ApiException.fail("Rent payments are unavailable because this tenancy has ended.");
            if (amount > available) throw ApiException.fail("Your wallet does not have enough funds.");
            changeBalance(user.id(), -amount, "rent_payment", 0, null, reference,
                tenancy.property().name() + " · " + tenancy.unit().name(), at);
            long paymentId = db.insert("""
                INSERT INTO payments (tenancy_id, amount, method, reference_number, paid_on, note, status, recorded_by_id,
                  reviewed_at, created_at, kind)
                VALUES (?, ?, 'wallet', ?, ?, 'Paid from RentEase Wallet', 'confirmed', ?, ?, ?, 'monthly')""",
                tenancy.id(), amount, reference, Fmt.today(), user.id(), at, at);
            // Store the same reference on wallet history and the payment receipt.
            db.run("UPDATE wallet_transactions SET payment_id = ? WHERE user_id = ? AND reference = ?", paymentId, user.id(), reference);
            changeBalance(tenancy.owner().id(), amount, "rent_received", paymentId, null, reference,
                "Rent from " + Users.displayName(tenancy.tenant()), at);
            return paymentId;
        });
        notifications.notify(tenancy.owner().id(), "payment", Users.displayName(tenancy.tenant()) + " paid "
            + Fmt.peso(amount) + " rent for " + tenancy.property().name() + " · " + tenancy.unit().name()
            + " from their RentEase Wallet. The bill is marked paid.", "/owner/payments");
        notifications.notify(user.id(), "payment", "Your owner has been notified: " + Fmt.peso(amount)
            + " rent payment for " + tenancy.property().name() + " · " + tenancy.unit().name()
            + " was received and recorded. A receipt is available in your payment history.", "/payments");
        return Map.of("message", "Rent paid from your wallet. Your owner has been notified.");
    }

    @Endpoint(roles = "tenant")
    @PostMapping("/api/wallet/tenancy/{id}/charges/pay/")
    public Map<String, Object> payTenantCharge(@PathVariable String id, @CurrentUser Row user, RequestData body) {
        Tenancy tenancy = tenantTenancy(id, user);
        Form form = body.form();
        String category = form.choice("category", List.of(
            new String[] {"electricity", "Electricity"}, new String[] {"water", "Water"}, new String[] {"other", "Other"}));
        Long amount = form.money("amount", true, 1);
        String reason = form.optionalText("reason", 200);
        form.check();
        String categoryName = utilityLabel(category);
        String note = categoryName + " bill" + (reason.isEmpty() ? "" : " · " + reason);
        String at = Fmt.nowIso();
        String reference = "WALLET-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        db.tx(() -> {
            long available = lockBalance(user.id());
            if (amount > available) throw ApiException.fail("Your wallet does not have enough funds.");
            changeBalance(user.id(), -amount, "utility_payment", 0, null, reference, note, at);
            long paymentId = db.insert("""
                INSERT INTO payments (tenancy_id, amount, method, reference_number, paid_on, note, status, recorded_by_id,
                  reviewed_at, created_at, kind)
                VALUES (?, ?, 'wallet', ?, ?, ?, 'confirmed', ?, ?, ?, 'utility')""",
                tenancy.id(), amount, reference, Fmt.today(), note, user.id(), at, at);
            db.run("UPDATE wallet_transactions SET payment_id = ? WHERE user_id = ? AND reference = ?", paymentId, user.id(), reference);
            changeBalance(tenancy.owner().id(), amount, "utility_received", paymentId, null, reference,
                note + " · from " + Users.displayName(tenancy.tenant()), at);
        });
        notifications.notify(tenancy.owner().id(), "payment", Users.displayName(tenancy.tenant()) + " paid "
            + Fmt.peso(amount) + " for " + note + " at " + tenancy.property().name() + " · " + tenancy.unit().name()
            + " from their RentEase Wallet.", "/owner/payments");
        notifications.notify(user.id(), "payment", "Your " + categoryName + " payment of " + Fmt.peso(amount)
            + (reason.isEmpty() ? "" : " for “" + reason + "”") + " was received. Your owner has been notified.", "/payments");
        return Map.of("message", categoryName + " payment completed from your wallet. Your owner has been notified.");
    }

    @Endpoint(roles = "tenant")
    @PostMapping("/api/wallet/utilities/{id}/pay/")
    public Map<String, Object> payUtility(@PathVariable String id, @CurrentUser Row user) {
        long billId = Ids.parse(id);
        Row bill = db.get("""
            SELECT b.*, a.tenant_id, u.name AS unit_name, p.name AS property_name, p.owner_id
            FROM utility_bills b JOIN applications a ON a.id = b.tenancy_id JOIN units u ON u.id = a.unit_id
            JOIN properties p ON p.id = u.property_id WHERE b.id = ? AND a.tenant_id = ?""", billId, user.id());
        if (bill == null) throw ApiException.notFound();
        String at = Fmt.nowIso();
        String reference = "WALLET-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        db.tx(() -> {
            Row current = db.get("SELECT * FROM utility_bills WHERE id = ? FOR UPDATE", billId);
            if (current == null || !"unpaid".equals(current.str("status"))) throw ApiException.fail("This utility bill has already been paid.");
            long amount = current.num("amount");
            String category = utilityLabel(current.str("category"));
            changeBalance(user.id(), -amount, "utility_payment", 0, billId, reference, category + " bill", at);
            long paymentId = db.insert("""
                INSERT INTO payments (tenancy_id, amount, method, reference_number, paid_on, note, status, recorded_by_id,
                  reviewed_at, created_at, kind)
                VALUES (?, ?, 'wallet', ?, ?, ?, 'confirmed', ?, ?, ?, 'utility')""",
                current.num("tenancy_id"), amount, reference, Fmt.today(), category + " bill paid from wallet", user.id(), at, at);
            db.run("UPDATE wallet_transactions SET payment_id = ? WHERE user_id = ? AND reference = ?", paymentId, user.id(), reference);
            changeBalance(bill.num("owner_id"), amount, "utility_received", paymentId, billId, reference,
                category + " bill received", at);
            db.run("UPDATE utility_bills SET status = 'paid', payment_id = ?, paid_at = ? WHERE id = ? AND status = 'unpaid'",
                paymentId, at, billId);
        });
        String where = bill.str("property_name") + " · " + bill.str("unit_name");
        notifications.notify(bill.num("owner_id"), "payment", Users.displayName(user) + " paid "
            + Fmt.peso(bill.num("amount")) + " for the " + utilityLabel(bill.str("category")) + " bill at " + where
            + " from their RentEase Wallet.", "/owner/payments");
        notifications.notify(user.id(), "payment", "Your owner has been notified: your " + utilityLabel(bill.str("category"))
            + " bill payment for " + where + " was received. A receipt is available in your payment history.", "/payments");
        return Map.of("message", "Utility bill paid from your wallet. Your owner has been notified.");
    }

    @Endpoint(roles = {"owner", "manager"})
    @PostMapping("/api/owner/payments/tenancy/{id}/utilities/")
    public Map<String, Object> createUtilityBill(@PathVariable String id, @CurrentUser Row user, RequestData body) {
        List<Tenancy> found = billing.tenanciesFor(Filter.runner(user.id()).andId(Ids.parse(id)));
        if (found.isEmpty()) throw ApiException.notFound();
        Tenancy tenancy = found.get(0);
        Form form = body.form();
        String category = form.choice("category", UTILITY_TYPES.stream().map(s -> new String[] {s.toLowerCase(), s}).toList());
        Long amount = form.money("amount", true, 1);
        String dueDate = form.date("due_date");
        String description = form.optionalText("description", 200);
        form.check();
        long billId = db.insert("""
            INSERT INTO utility_bills (tenancy_id, category, description, amount, due_date, created_by_id, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)""", tenancy.id(), category, description, amount, dueDate, user.id(), Fmt.nowIso());
        notifications.notify(tenancy.tenantId(), "payment", "A new " + category + " bill of " + Fmt.peso(amount)
            + " is due " + dueDate + (description.isEmpty() ? "" : ": " + description) + ". Pay it from your RentEase Wallet.", "/payments");
        return Map.of("message", "Utility bill added and tenant notified.", "id", billId);
    }

    private Tenancy tenantTenancy(String id, Row user) {
        List<Tenancy> found = billing.tenanciesFor(Filter.tenant(user.id()).andId(Ids.parse(id)));
        if (found.isEmpty()) throw ApiException.notFound();
        return found.get(0);
    }

    private static String utilityLabel(String key) {
        return switch (key) {
            case "electricity" -> "Electricity";
            case "water" -> "Water";
            case "internet" -> "Internet";
            default -> "Other";
        };
    }
}
