package com.rentease.db;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One database row, read by column name. Columns follow the schema's conventions:
 * dates and timestamps are text, booleans are 0/1 integers, money is whole centavos.
 */
public final class Row {
    private final Map<String, Object> values;

    public Row(Map<String, Object> values) {
        this.values = values;
    }

    public boolean has(String column) {
        return values.containsKey(column);
    }

    public Object get(String column) {
        return values.get(column);
    }

    /** Text, or null. */
    public String str(String column) {
        Object v = values.get(column);
        return v == null ? null : v.toString();
    }

    /** Text, or "" when null. */
    public String text(String column) {
        Object v = values.get(column);
        return v == null ? "" : v.toString();
    }

    /** A whole number, or null. */
    public Long lng(String column) {
        Object v = values.get(column);
        if (v == null) return null;
        if (v instanceof BigDecimal d) return d.longValue();
        if (v instanceof Number n) return n.longValue();
        return Long.parseLong(v.toString());
    }

    /** A whole number, or 0 when null. */
    public long num(String column) {
        Long v = lng(column);
        return v == null ? 0 : v;
    }

    /** A whole number as int, or null. */
    public Integer integer(String column) {
        Long v = lng(column);
        return v == null ? null : v.intValue();
    }

    /** A 0/1 flag. */
    public boolean bool(String column) {
        Object v = values.get(column);
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        return lng(column) != 0;
    }

    public long id() {
        return num("id");
    }

    public Map<String, Object> asMap() {
        return new LinkedHashMap<>(values);
    }

    @Override
    public String toString() {
        return values.toString();
    }
}
