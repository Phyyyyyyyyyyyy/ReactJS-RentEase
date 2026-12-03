package com.rentease.db;

import java.util.List;
import java.util.function.Supplier;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A small database layer with the same calls as the Node version:
 *
 *   db.all(sql, params...)     -> list of rows
 *   db.get(sql, params...)     -> first row or null
 *   db.run(sql, params...)     -> number of rows changed
 *   db.insert(sql, params...)  -> id of the new row
 *   db.tx(() -> ...)           -> runs everything inside in one transaction
 *
 * SQL is written with `?` placeholders (JDBC's own), so the Node queries work unchanged.
 * Pass ids as long, booleans become 0/1.
 */
@Component
public class Db {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public Db(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    public List<Row> all(String sql, Object... params) {
        return jdbc.queryForList(sql, normalize(params)).stream().map(Row::new).toList();
    }

    public Row get(String sql, Object... params) {
        List<Row> rows = all(sql, params);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public int run(String sql, Object... params) {
        return jdbc.update(sql, normalize(params));
    }

    public long insert(String sql, Object... params) {
        Long id = jdbc.queryForObject(sql + " RETURNING id", Long.class, normalize(params));
        return id == null ? 0 : id;
    }

    /** Runs `work` in one transaction (nested calls join the outer one). */
    public <T> T tx(Supplier<T> work) {
        return transactions.execute(status -> work.get());
    }

    public void tx(Runnable work) {
        transactions.executeWithoutResult(status -> work.run());
    }

    /** Runs a script of several statements (used by the schema). */
    public void exec(String sql) {
        jdbc.execute(sql);
    }

    /** True when `error` is a UNIQUE constraint violation. */
    public static boolean isUniqueViolation(Throwable error) {
        for (Throwable e = error; e != null; e = e.getCause()) {
            if (e instanceof DuplicateKeyException) return true;
            if (e instanceof java.sql.SQLException s && "23505".equals(s.getSQLState())) return true;
        }
        return false;
    }

    private static Object[] normalize(Object[] params) {
        Object[] out = new Object[params.length];
        for (int i = 0; i < params.length; i++) {
            Object v = params[i];
            out[i] = v instanceof Boolean b ? (b ? 1 : 0) : v;
        }
        return out;
    }
}
