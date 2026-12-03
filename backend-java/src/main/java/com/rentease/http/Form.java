package com.rentease.http;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.rentease.util.Fmt;

/**
 * Server-side form validation (same methods and messages as the Node backend's lib/forms.js).
 *
 *   Form form = body.form();
 *   String name = form.text("name", 150);
 *   Long rent = form.money("monthly_rent");
 *   if (form.valid() && rent <= 0) form.error("monthly_rent", "Monthly rent must be greater than zero.");
 *   form.check(); // throws a 400 with {message, errors: {field: [...]}} if anything failed
 *
 * Each field method returns the cleaned value and records an error if the value is missing or invalid.
 */
public class Form {
    public static final String REQUIRED = "This field is required.";
    private static final Pattern EMAIL_RE = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@.]+$");
    private static final Pattern INTEGER_RE = Pattern.compile("^[+-]?\\d+(\\.0*)?$");
    private static final Pattern MONEY_RE = Pattern.compile("^\\+?(\\d*)(?:\\.(\\d*))?$");
    private static final Pattern NEGATIVE_RE = Pattern.compile("^-\\d*(\\.\\d*)?$");

    private final Map<String, Object> data;
    private final Map<String, UploadedFile> files;
    private final Map<String, List<String>> errors = new LinkedHashMap<>();

    public Form(Map<String, Object> data, Map<String, UploadedFile> files) {
        this.data = data == null ? Map.of() : data;
        this.files = files == null ? Map.of() : files;
    }

    public Form(Map<String, Object> data) {
        this(data, Map.of());
    }

    public boolean valid() {
        return errors.isEmpty();
    }

    /** True when `field` has no error so far (so a later check can rely on its value). */
    public boolean ok(String field) {
        return !errors.containsKey(field);
    }

    public void error(String field, String message) {
        errors.computeIfAbsent(field, k -> new ArrayList<>()).add(message);
    }

    /** Form-wide error, shown at the top of the form. */
    public void formError(String message) {
        error("non_field_errors", message);
    }

    public Map<String, List<String>> errors() {
        return errors;
    }

    public void check() {
        check(null);
    }

    public void check(String message) {
        if (!valid()) throw ApiException.formErrors(errors, message);
    }

    /** A JSON value as JavaScript's String(value) would write it. */
    /** A value as text, like JavaScript's String(value). */
    public static String asText(Object value) {
        if (value instanceof String s) return s;
        if (value instanceof Double d && d == Math.rint(d) && !d.isInfinite()) return String.valueOf(d.longValue());
        if (value instanceof BigDecimal b) return b.stripTrailingZeros().toPlainString();
        if (value instanceof List<?> list) return String.join(",", list.stream().map(v -> v == null ? "" : asText(v)).toList());
        return String.valueOf(value);
    }

    public String raw(String field) {
        Object value = data.get(field);
        return value == null ? "" : asText(value);
    }

    public boolean has(String field) {
        return data.containsKey(field);
    }

    /** Required text. Surrounding spaces are removed. */
    public String text(String field) {
        return text(field, true, null, true);
    }

    public String text(String field, Integer max) {
        return text(field, true, max, true);
    }

    public String optionalText(String field, Integer max) {
        return text(field, false, max, true);
    }

    public String text(String field, boolean required, Integer max, boolean strip) {
        String value = raw(field);
        if (strip) value = value.strip();
        if (value.isEmpty()) {
            if (required) error(field, REQUIRED);
            return "";
        }
        if (max != null && value.length() > max) {
            error(field, "Ensure this value has at most " + max + " characters (it has " + value.length() + ").");
        }
        return value;
    }

    public String email(String field) {
        return email(field, true);
    }

    public String email(String field, boolean required) {
        String value = text(field, required, 254, true);
        if (!value.isEmpty() && ok(field) && !EMAIL_RE.matcher(value).matches()) error(field, "Enter a valid email address.");
        return value.toLowerCase(Locale.ROOT);
    }

    /** One of `choices`: [value, label] pairs. */
    public String choice(String field, List<String[]> choices) {
        return choice(field, choices, true);
    }

    public String choice(String field, List<String[]> choices, boolean required) {
        String value = text(field, required, null, true);
        if (!value.isEmpty() && choices.stream().noneMatch(c -> c[0].equals(value))) {
            error(field, "Select a valid choice. " + value + " is not one of the available choices.");
        }
        return value;
    }

    public Integer integer(String field) {
        return integer(field, true, null, null);
    }

    public Integer integer(String field, boolean required, Integer min, Integer max) {
        String value = text(field, required, null, true);
        if (value.isEmpty()) return null;
        if (!INTEGER_RE.matcher(value).matches()) {
            error(field, "Enter a whole number.");
            return null;
        }
        String digits = value.contains(".") ? value.substring(0, value.indexOf('.')) : value;
        long parsed;
        try {
            parsed = Long.parseLong(digits.startsWith("+") ? digits.substring(1) : digits);
        } catch (NumberFormatException e) {
            parsed = digits.startsWith("-") ? Long.MIN_VALUE : Long.MAX_VALUE;
        }
        int n = (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, parsed));
        if (min != null && parsed < min) error(field, "Ensure this value is greater than or equal to " + min + ".");
        if (max != null && parsed > max) error(field, "Ensure this value is less than or equal to " + max + ".");
        return n;
    }

    /** An amount of money in pesos (up to 99,999,999.99), returned as whole centavos. */
    public Long money(String field) {
        return money(field, true, null);
    }

    public Long money(String field, boolean required, Integer min) {
        String value = text(field, required, null, true);
        if (value.isEmpty()) return null;
        Matcher match = MONEY_RE.matcher(value);
        if (!match.matches() || match.group(1).isEmpty() && (match.group(2) == null || match.group(2).isEmpty())) {
            if (NEGATIVE_RE.matcher(value).matches() && min != null) {
                error(field, "Ensure this value is greater than or equal to " + min + ".");
            } else {
                error(field, "Enter a number.");
            }
            return null;
        }
        String whole = match.group(1).replaceFirst("^0+(?=\\d)", "");
        if (whole.isEmpty()) whole = "0";
        String fraction = match.group(2) == null ? "" : match.group(2);
        if (fraction.length() > 2) {
            error(field, "Ensure that there are no more than 2 decimal places.");
            return null;
        }
        if (whole.length() > 8) {
            error(field, "Ensure that there are no more than 8 digits before the decimal point.");
            return null;
        }
        long cents = Long.parseLong(whole) * 100 + Long.parseLong((fraction + "00").substring(0, 2));
        if (min != null && cents < min * 100L) {
            error(field, "Ensure this value is greater than or equal to " + min + ".");
        }
        return cents;
    }

    /** A date as YYYY-MM-DD, or null when left empty (and not required). */
    public String date(String field) {
        return date(field, true);
    }

    public String date(String field, boolean required) {
        String value = text(field, required, null, true);
        if (value.isEmpty()) return null;
        if (!Fmt.isValidDate(value)) {
            error(field, "Enter a valid date.");
            return null;
        }
        return value;
    }

    /** An uploaded file, or null. */
    public UploadedFile file(String field) {
        UploadedFile file = files.get(field);
        return file != null && file.size() > 0 ? file : null;
    }
}
