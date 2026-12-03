package com.rentease;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.rentease.db.Row;
import com.rentease.domain.Billing;
import com.rentease.support.ApiTest;
import com.rentease.support.Response;
import com.rentease.util.Fmt;

/** Port of backend/test/receipts.test.js. */
class ReceiptsTest extends ApiTest {
    Row owner;
    Row tenant;
    Row tenancy;

    @BeforeEach
    void setUp() {
        owner = makeUser("owner", "owner");
        tenant = makeUser("tenant", "tenant");
        Row prop = makeProperty(owner, "Lahug", "address", "A");
        Row unit = makeUnit(prop, "101", 8000, "occupied");
        String start = Billing.monthStart(Fmt.addDays(Billing.monthStart(Fmt.today()), -1)); // last month: two bills
        tenancy = makeApplication(tenant, unit, "status", "approved", "approved_at", start + "T02:00:00.000Z");
        client.login(tenant);
    }

    /** A ₱8,000 GCash payment with the given status. */
    long pay(String status) {
        return db.insert("""
            INSERT INTO payments (tenancy_id, amount, method, reference_number, paid_on, status, recorded_by_id, reviewed_at, created_at)
            VALUES (?, 800000, 'gcash', '1234567890123', ?, ?, ?, ?, ?)""",
            tenancy.id(), Fmt.today(), status, tenant.id(), status.equals("confirmed") ? Fmt.nowIso() : null, Fmt.nowIso());
    }

    @Test
    @DisplayName("receipts: shows a receipt for a confirmed payment to the tenant and the owner only")
    void receiptVisibility() {
        long id = pay("confirmed");
        Response r = client.get("/payments/" + id + "/receipt/");
        assertThat(r.str("receipt.number")).isEqualTo("RE-" + String.format("%06d", id));
        assertThat(List.of(r.str("receipt.amount"), r.str("receipt.method_display"), r.str("receipt.unit"), r.str("receipt.balance_now")))
            .containsExactly("8000.00", "GCash", "101", "8000.00");
        client.login(owner);
        assertThat(client.get("/payments/" + id + "/receipt/").status()).isEqualTo(200);
        client.login(makeUser("snoop", "tenant"));
        assertThat(client.get("/payments/" + id + "/receipt/").status()).isEqualTo(404);
        client.login(makeUser("owner2", "owner"));
        assertThat(client.get("/payments/" + id + "/receipt/").status()).isEqualTo(404);
    }

    @Test
    @DisplayName("receipts: has no receipt until a payment is confirmed")
    void noReceiptWhilePending() {
        long id = pay("pending");
        assertThat(client.get("/payments/" + id + "/receipt/").status()).isEqualTo(404);
    }

    @Test
    @DisplayName("no online checkout: can't start or pay a checkout")
    void noCheckout() {
        // Tenants pay the owner's own GCash and the owner confirms it. The old sandbox checkout
        // confirmed payments with no money moving, so it must stay gone.
        assertThat(client.post("/payments/" + tenancy.id() + "/checkout/", Map.of("amount", "8000")).status()).isEqualTo(404);
        assertThat(client.get("/payments/checkout/abcdefghijklmnop/").status()).isEqualTo(404);
        assertThat(client.post("/payments/checkout/abcdefghijklmnop/pay/").status()).isEqualTo(404);
        assertThat(count("SELECT COUNT(*) AS n FROM payments")).isZero();
    }
}
