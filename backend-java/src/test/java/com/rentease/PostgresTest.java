package com.rentease;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import javax.sql.DataSource;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.rentease.config.DatabaseConfig.LocalPostgres;
import com.rentease.db.Db;
import com.rentease.db.Row;
import com.rentease.db.Schema;
import com.rentease.support.ApiTest;

/** Port of backend/test/postgres.test.js: setting up a blank PostgreSQL database. */
class PostgresTest extends ApiTest {
    @Autowired
    LocalPostgres local;

    static Db dbFor(DataSource ds) {
        return new Db(new JdbcTemplate(ds), new TransactionTemplate(new DataSourceTransactionManager(ds)));
    }

    @Test
    @DisplayName("initializes a fresh PostgreSQL database safely across concurrent starts")
    void concurrentStarts() {
        db.exec("DROP DATABASE IF EXISTS rentease_fresh");
        db.exec("CREATE DATABASE rentease_fresh");
        try {
            DataSource ds = local.postgres().getDatabase("postgres", "rentease_fresh");
            Db control = dbFor(ds);
            assertThat(control.all("SELECT 1 AS x FROM pg_tables WHERE schemaname = 'public'")).isEmpty();
            control.exec("CREATE TABLE public.rentease_test_unrelated (id INTEGER)");
            control.exec("GRANT SELECT ON TABLE public.rentease_test_unrelated TO PUBLIC");

            // Two servers starting at once against the same blank database.
            Db writer = dbFor(ds);
            Db reader = dbFor(ds);
            CompletableFuture.allOf(CompletableFuture.runAsync(() -> new Schema(writer).migrate()),
                CompletableFuture.runAsync(() -> new Schema(reader).migrate())).join();

            long id = writer.insert("INSERT INTO users (username, email, password, date_joined) VALUES (?, ?, ?, ?)",
                "postgres_test", "postgres_test@example.com", "unused", "2026-01-01");
            assertThat(reader.get("SELECT username FROM users WHERE id = ?", id).str("username")).isEqualTo("postgres_test");

            List<Row> tables = reader.all("SELECT tablename, rowsecurity FROM pg_tables WHERE schemaname = 'public'");
            assertThat(tables).anyMatch(t -> t.str("tablename").equals("gcash_checkouts"));
            for (Row t : tables) {
                boolean locked = Boolean.TRUE.equals(t.get("rowsecurity"));
                assertThat(locked).as(t.str("tablename")).isEqualTo(!t.str("tablename").equals("rentease_test_unrelated"));
            }
            assertThat(control.get("""
                SELECT 1 AS x FROM information_schema.table_privileges
                WHERE table_schema = 'public' AND table_name = 'rentease_test_unrelated'
                  AND grantee = 'PUBLIC' AND privilege_type = 'SELECT'""")).isNotNull();
        } finally {
            db.exec("DROP DATABASE IF EXISTS rentease_fresh WITH (FORCE)");
        }
    }

    @Test
    @DisplayName("on Supabase, the public Data API is locked out of the RentEase tables")
    void supabaseLockdown() {
        assertThat(Schema.SUPABASE_LOCKDOWN).contains("ENABLE ROW LEVEL SECURITY").contains("REVOKE ALL ON TABLE %s FROM %s");
        assertThat(db.get("SELECT rowsecurity FROM pg_tables WHERE schemaname = 'public' AND tablename = 'users'").get("rowsecurity"))
            .isEqualTo(true);
    }
}
