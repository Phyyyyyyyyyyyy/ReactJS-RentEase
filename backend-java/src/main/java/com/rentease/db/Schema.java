package com.rentease.db;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Database tables: exactly the PostgreSQL schema the Node backend creates, so both
 * backends can use the same Supabase database. Everything here is safe to run on
 * every start (CREATE ... IF NOT EXISTS, added columns only when missing).
 *
 * Money is stored as whole centavos (8500.00 pesos = 850000). Dates are 'YYYY-MM-DD'
 * text and timestamps are ISO 8601 UTC text, which sort correctly as plain strings.
 * Booleans are 0/1.
 */
@Component
public class Schema {
    private static final Logger log = LoggerFactory.getLogger(Schema.class);

    static final String TABLES = """
        CREATE TABLE IF NOT EXISTS users (
          id BIGSERIAL PRIMARY KEY,
          username TEXT NOT NULL,
          email TEXT NOT NULL,
          password TEXT NOT NULL,
          first_name TEXT NOT NULL DEFAULT '',
          last_name TEXT NOT NULL DEFAULT '',
          role TEXT NOT NULL DEFAULT 'tenant',
          phone TEXT NOT NULL DEFAULT '',
          profile_photo TEXT NOT NULL DEFAULT '',
          is_active INTEGER NOT NULL DEFAULT 1,
          date_joined TEXT NOT NULL,
          last_login TEXT,
          referral_code_id BIGINT
        );
        CREATE UNIQUE INDEX IF NOT EXISTS users_username_unique ON users (LOWER(username));
        CREATE UNIQUE INDEX IF NOT EXISTS users_email_unique ON users (LOWER(email));

        CREATE TABLE IF NOT EXISTS sessions (
          id TEXT PRIMARY KEY,
          user_id BIGINT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
          expires_at TEXT NOT NULL
        );
        CREATE INDEX IF NOT EXISTS sessions_user ON sessions (user_id);

        CREATE TABLE IF NOT EXISTS referral_codes (
          id BIGSERIAL PRIMARY KEY,
          code TEXT NOT NULL,
          role TEXT NOT NULL,
          label TEXT NOT NULL DEFAULT '',
          is_active INTEGER NOT NULL DEFAULT 1,
          created_by_id BIGINT REFERENCES users (id) ON DELETE SET NULL,
          created_at TEXT NOT NULL
        );
        CREATE UNIQUE INDEX IF NOT EXISTS referral_codes_code_unique ON referral_codes (UPPER(code));

        CREATE TABLE IF NOT EXISTS properties (
          id BIGSERIAL PRIMARY KEY,
          owner_id BIGINT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
          manager_id BIGINT REFERENCES users (id) ON DELETE SET NULL,
          name TEXT NOT NULL,
          property_type TEXT NOT NULL,
          address TEXT NOT NULL,
          city TEXT NOT NULL,
          description TEXT NOT NULL DEFAULT '',
          amenities TEXT NOT NULL DEFAULT '',
          created_at TEXT NOT NULL
        );
        CREATE UNIQUE INDEX IF NOT EXISTS unique_property_per_owner_address
          ON properties (owner_id, LOWER(name), LOWER(address), LOWER(city));

        CREATE TABLE IF NOT EXISTS units (
          id BIGSERIAL PRIMARY KEY,
          property_id BIGINT NOT NULL REFERENCES properties (id) ON DELETE CASCADE,
          name TEXT NOT NULL,
          bedrooms INTEGER NOT NULL DEFAULT 0,
          bathrooms INTEGER NOT NULL DEFAULT 1,
          floor_area INTEGER NOT NULL DEFAULT 0,
          monthly_rent BIGINT NOT NULL,
          status TEXT NOT NULL DEFAULT 'vacant'
        );
        CREATE UNIQUE INDEX IF NOT EXISTS unique_unit_name_per_property ON units (property_id, LOWER(name));

        -- Photos of a property, shown to tenants. The one with the lowest sort_order is the cover.
        CREATE TABLE IF NOT EXISTS property_photos (
          id BIGSERIAL PRIMARY KEY,
          property_id BIGINT NOT NULL REFERENCES properties (id) ON DELETE CASCADE,
          path TEXT NOT NULL,
          sort_order INTEGER NOT NULL DEFAULT 0,
          created_at TEXT NOT NULL
        );
        CREATE INDEX IF NOT EXISTS property_photos_property ON property_photos (property_id, sort_order);

        CREATE TABLE IF NOT EXISTS applications (
          id BIGSERIAL PRIMARY KEY,
          tenant_id BIGINT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
          unit_id BIGINT NOT NULL REFERENCES units (id) ON DELETE CASCADE,
          message TEXT NOT NULL DEFAULT '',
          preferred_move_in TEXT,
          status TEXT NOT NULL DEFAULT 'pending',
          created_at TEXT NOT NULL,
          updated_at TEXT NOT NULL,
          approved_at TEXT
        );
        CREATE UNIQUE INDEX IF NOT EXISTS one_pending_application_per_tenant_unit
          ON applications (tenant_id, unit_id) WHERE status = 'pending';
        CREATE INDEX IF NOT EXISTS applications_unit ON applications (unit_id);

        CREATE TABLE IF NOT EXISTS leases (
          id BIGSERIAL PRIMARY KEY,
          application_id BIGINT NOT NULL UNIQUE REFERENCES applications (id) ON DELETE CASCADE,
          start_date TEXT NOT NULL,
          end_date TEXT NOT NULL,
          monthly_rent BIGINT NOT NULL CHECK (monthly_rent > 0),
          deposit BIGINT NOT NULL DEFAULT 0 CHECK (deposit >= 0),
          status TEXT NOT NULL DEFAULT 'active',
          created_at TEXT NOT NULL,
          updated_at TEXT NOT NULL,
          terminated_at TEXT
        );

        CREATE TABLE IF NOT EXISTS expenses (
          id BIGSERIAL PRIMARY KEY,
          property_id BIGINT NOT NULL REFERENCES properties (id) ON DELETE CASCADE,
          category TEXT NOT NULL,
          amount BIGINT NOT NULL CHECK (amount > 0),
          spent_on TEXT NOT NULL,
          note TEXT NOT NULL DEFAULT '',
          created_at TEXT NOT NULL
        );
        CREATE INDEX IF NOT EXISTS expenses_property ON expenses (property_id, spent_on);

        CREATE TABLE IF NOT EXISTS notifications (
          id BIGSERIAL PRIMARY KEY,
          user_id BIGINT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
          type TEXT NOT NULL,
          message TEXT NOT NULL,
          link TEXT NOT NULL DEFAULT '',
          is_read INTEGER NOT NULL DEFAULT 0,
          dedupe_key TEXT,
          created_at TEXT NOT NULL
        );
        CREATE INDEX IF NOT EXISTS notifications_user ON notifications (user_id, is_read);
        CREATE UNIQUE INDEX IF NOT EXISTS notifications_once ON notifications (user_id, dedupe_key) WHERE dedupe_key IS NOT NULL;

        CREATE TABLE IF NOT EXISTS rent_charges (
          id BIGSERIAL PRIMARY KEY,
          tenancy_id BIGINT NOT NULL REFERENCES applications (id) ON DELETE CASCADE,
          period TEXT NOT NULL,
          amount BIGINT NOT NULL,
          due_date TEXT NOT NULL,
          created_at TEXT NOT NULL
        );
        CREATE UNIQUE INDEX IF NOT EXISTS one_rent_charge_per_tenancy_month ON rent_charges (tenancy_id, period);

        CREATE TABLE IF NOT EXISTS payments (
          id BIGSERIAL PRIMARY KEY,
          tenancy_id BIGINT NOT NULL REFERENCES applications (id) ON DELETE CASCADE,
          amount BIGINT NOT NULL CHECK (amount > 0),
          method TEXT NOT NULL,
          reference_number TEXT NOT NULL DEFAULT '',
          proof TEXT NOT NULL DEFAULT '',
          paid_on TEXT NOT NULL,
          note TEXT NOT NULL DEFAULT '',
          status TEXT NOT NULL DEFAULT 'pending',
          recorded_by_id BIGINT REFERENCES users (id) ON DELETE SET NULL,
          reviewed_at TEXT,
          owner_note TEXT NOT NULL DEFAULT '',
          created_at TEXT NOT NULL
        );
        CREATE INDEX IF NOT EXISTS payments_tenancy ON payments (tenancy_id);
        CREATE UNIQUE INDEX IF NOT EXISTS unique_active_gcash_reference
          ON payments (reference_number) WHERE method = 'gcash' AND reference_number <> '' AND status <> 'rejected';

        CREATE TABLE IF NOT EXISTS wallets (
          user_id BIGINT PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
          balance BIGINT NOT NULL DEFAULT 0 CHECK (balance >= 0),
          updated_at TEXT NOT NULL
        );
        CREATE TABLE IF NOT EXISTS wallet_transactions (
          id BIGSERIAL PRIMARY KEY,
          user_id BIGINT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
          type TEXT NOT NULL,
          amount BIGINT NOT NULL CHECK (amount > 0),
          balance_after BIGINT NOT NULL CHECK (balance_after >= 0),
          payment_id BIGINT REFERENCES payments (id) ON DELETE SET NULL,
          utility_bill_id BIGINT,
          reference TEXT NOT NULL DEFAULT '',
          note TEXT NOT NULL DEFAULT '',
          created_at TEXT NOT NULL
        );
        CREATE INDEX IF NOT EXISTS wallet_transactions_user ON wallet_transactions (user_id, created_at DESC, id DESC);
        CREATE TABLE IF NOT EXISTS utility_bills (
          id BIGSERIAL PRIMARY KEY,
          tenancy_id BIGINT NOT NULL REFERENCES applications (id) ON DELETE CASCADE,
          category TEXT NOT NULL,
          description TEXT NOT NULL DEFAULT '',
          amount BIGINT NOT NULL CHECK (amount > 0),
          due_date TEXT NOT NULL,
          status TEXT NOT NULL DEFAULT 'unpaid',
          payment_id BIGINT REFERENCES payments (id) ON DELETE SET NULL,
          created_by_id BIGINT REFERENCES users (id) ON DELETE SET NULL,
          created_at TEXT NOT NULL,
          paid_at TEXT
        );
        CREATE INDEX IF NOT EXISTS utility_bills_tenancy ON utility_bills (tenancy_id, status, due_date);
        """;

    static final List<String> APP_TABLES = List.of("users", "sessions", "referral_codes", "properties", "units",
        "applications", "leases", "expenses", "notifications", "rent_charges", "payments",
        "property_photos", "wallets", "wallet_transactions", "utility_bills");

    /** Keep RentEase tables reachable only through the backend's own connection (Supabase's anon/authenticated roles get nothing). */
    public static final String SUPABASE_LOCKDOWN = """
        DO $$
        DECLARE
          app_table record;
          relation text;
          sequence_name text;
          grantees text;
        BEGIN
          SELECT concat_ws(', ', 'PUBLIC', string_agg(quote_ident(rolname), ', '))
            INTO grantees FROM pg_roles WHERE rolname IN ('anon', 'authenticated');

          FOR app_table IN SELECT tablename, rowsecurity FROM pg_tables
            WHERE schemaname = 'public' AND tablename IN (%s)
          LOOP
            relation := format('public.%%I', app_table.tablename);
            IF NOT app_table.rowsecurity THEN
              EXECUTE format('ALTER TABLE %%s ENABLE ROW LEVEL SECURITY', relation);
            END IF;
            EXECUTE format('REVOKE ALL ON TABLE %%s FROM %%s', relation, grantees);
            IF EXISTS (SELECT 1 FROM information_schema.columns
              WHERE table_schema = 'public' AND table_name = app_table.tablename AND column_name = 'id') THEN
              sequence_name := pg_get_serial_sequence(relation, 'id');
              IF sequence_name IS NOT NULL THEN
                EXECUTE format('REVOKE ALL ON SEQUENCE %%s FROM %%s', sequence_name, grantees);
              END IF;
            END IF;
          END LOOP;
        END
        $$;
        """.formatted(APP_TABLES.stream().map(t -> "'" + t + "'").collect(Collectors.joining(", ")));

    /** Columns added after the first version: added on start when missing, `fill` sets existing rows. */
    record AddedColumn(String table, String column, String type, String fill) {
        AddedColumn(String table, String column, String type) {
            this(table, column, type, null);
        }
    }

    static final List<AddedColumn> ADDED_COLUMNS = List.of(
        new AddedColumn("users", "referral_code_id", "BIGINT"),
        new AddedColumn("properties", "manager_id", "BIGINT REFERENCES users (id) ON DELETE SET NULL"),
        // Rent or rent-to-own, per unit. For rent-to-own, monthly_rent is the monthly payment, and these hold
        // the contract: price, term in years, yearly interest rate in basis points, and the reservation fee.
        new AddedColumn("units", "listing_type", "TEXT NOT NULL DEFAULT 'rent'"),
        new AddedColumn("units", "contract_price", "BIGINT"),
        new AddedColumn("units", "term_years", "INTEGER"),
        new AddedColumn("units", "interest_rate_bp", "INTEGER"),
        new AddedColumn("units", "reservation_fee", "BIGINT NOT NULL DEFAULT 0"),
        // A lease keeps the contract terms it was approved with, even if the unit changes later.
        new AddedColumn("leases", "lease_type", "TEXT NOT NULL DEFAULT 'rent'"),
        new AddedColumn("leases", "contract_price", "BIGINT"),
        new AddedColumn("leases", "term_years", "INTEGER"),
        new AddedColumn("leases", "interest_rate_bp", "INTEGER"),
        new AddedColumn("leases", "reservation_fee", "BIGINT NOT NULL DEFAULT 0"),
        // What a payment is for: the monthly payment, the reservation fee, or something else.
        new AddedColumn("payments", "kind", "TEXT NOT NULL DEFAULT 'monthly'"),
        // Pay every N months; monthly_rent stays the monthly rate and each bill covers N months.
        new AddedColumn("units", "payment_interval_months", "INTEGER NOT NULL DEFAULT 1"),
        new AddedColumn("leases", "payment_interval_months", "INTEGER NOT NULL DEFAULT 1"),
        new AddedColumn("rent_charges", "months", "INTEGER NOT NULL DEFAULT 1"));

    /** Data changes that are safe to run on every start (they do nothing once applied). */
    static final List<String> DATA_MIGRATIONS = List.of(
        // The Staff role became Property Manager.
        "UPDATE users SET role = 'manager' WHERE role = 'staff'");

    private final Db db;

    public Schema(Db db) {
        this.db = db;
    }

    /** Create missing tables and columns. Holds an advisory lock so two servers can start at once. */
    public void migrate() {
        db.tx(() -> {
            db.get("SELECT pg_advisory_xact_lock(hashtext('rentease.schema'))");
            db.exec("SET LOCAL search_path TO public");
            db.exec(TABLES + SUPABASE_LOCKDOWN);
            Set<String> columns = db.all("SELECT table_name, column_name FROM information_schema.columns WHERE table_schema = 'public'")
                .stream().map(r -> r.text("table_name") + "." + r.text("column_name")).collect(Collectors.toSet());
            for (AddedColumn c : ADDED_COLUMNS) {
                if (!columns.contains(c.table() + "." + c.column())) {
                    db.exec("ALTER TABLE " + c.table() + " ADD COLUMN " + c.column() + " " + c.type());
                    if (c.fill() != null) db.exec(c.fill());
                    log.info("Added column {}.{}", c.table(), c.column());
                }
            }
            for (String sql : DATA_MIGRATIONS) db.exec(sql);
        });
    }

    /** Empty every table (tests). */
    public void truncateAll() {
        db.exec("TRUNCATE " + String.join(", ", APP_TABLES) + " RESTART IDENTITY CASCADE");
    }
}
