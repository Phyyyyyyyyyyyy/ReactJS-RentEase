package com.rentease.util;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.text.Collator;
import java.text.NumberFormat;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Dates, times, and money (same rules as the Node backend's lib/format.js).
 *
 * - Dates are 'YYYY-MM-DD' strings. "Today" is today in Manila.
 * - Timestamps are stored as ISO 8601 UTC ('2026-11-24T13:05:00.000Z') and sent
 *   to the browser in Manila time ('2026-11-24T21:05:00.000+08:00').
 * - Money is whole centavos in the database and in code; it goes out as a
 *   string with two decimals ("8500.00") so no centavos are lost.
 */
public final class Fmt {
    private Fmt() {}

    public static final ZoneOffset MANILA = ZoneOffset.ofHours(8);
    private static final DateTimeFormatter UTC_ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter MANILA_ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'+08:00'").withZone(MANILA);
    private static final Pattern DATE = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");

    /** Now, as stored: '2026-11-24T13:05:00.000Z'. */
    public static String nowIso() {
        return isoUtc(Instant.now());
    }

    public static String isoUtc(Instant instant) {
        return UTC_ISO.format(instant);
    }

    public static Instant parseInstant(String timestamp) {
        return Instant.parse(timestamp);
    }

    /** Today's date in Manila, e.g. '2026-11-24'. */
    public static String today() {
        return LocalDate.now(MANILA).toString();
    }

    /** The Manila calendar date of a stored UTC timestamp. */
    public static String localDate(String timestamp) {
        return Instant.parse(timestamp).atOffset(MANILA).toLocalDate().toString();
    }

    /** A stored UTC timestamp as ISO 8601 in Manila time; dates pass through unchanged. */
    public static String iso(String value) {
        if (value == null || value.isEmpty()) return null;
        if (DATE.matcher(value).matches()) return value;
        return MANILA_ISO.format(Instant.parse(value));
    }

    /** Add days to a 'YYYY-MM-DD' date. */
    public static String addDays(String date, long days) {
        return LocalDate.parse(date).plusDays(days).toString();
    }

    /** Add months; the day is kept, or clamped to the month's last day (Jan 31 + 1 month = Feb 28). */
    public static String addMonths(String date, long months) {
        return LocalDate.parse(date).plusMonths(months).toString();
    }

    /** True for a real calendar date written as YYYY-MM-DD. */
    public static boolean isValidDate(String value) {
        if (value == null || !DATE.matcher(value).matches()) return false;
        try {
            return LocalDate.parse(value).toString().equals(value);
        } catch (DateTimeParseException e) {
            return false;
        }
    }

    /** 850050 centavos -> "8500.50" (null stays null). */
    public static String money(Long cents) {
        if (cents == null) return null;
        long abs = Math.abs(cents);
        return (cents < 0 ? "-" : "") + (abs / 100) + "." + String.format("%02d", abs % 100);
    }

    public static String money(long cents) {
        return money(Long.valueOf(cents));
    }

    /** 850050 centavos -> "₱8,500.50", for messages. */
    public static String peso(long cents) {
        long abs = Math.abs(cents);
        String whole = NumberFormat.getIntegerInstance(Locale.US).format(abs / 100);
        return (cents < 0 ? "-" : "") + "₱" + whole + "." + String.format("%02d", abs % 100);
    }

    private static final Collator COLLATOR = Collator.getInstance(Locale.ENGLISH);

    /** Compares text for sorting the way people expect (like JavaScript's localeCompare). */
    public static int localeCompare(String a, String b) {
        return COLLATOR.compare(a, b);
    }
}
