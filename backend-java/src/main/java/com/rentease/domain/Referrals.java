package com.rentease.domain;

import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import com.rentease.db.Db;
import com.rentease.db.Row;
import com.rentease.util.Fmt;

/**
 * Referral codes: signing up needs one. An admin creates each code for one role (Property
 * Owner, Tenant, or Property Manager); the new account gets that role. A code works any number
 * of times until an admin disables it.
 */
@Component
public class Referrals {
    /** No 0/O or 1/I/L, so codes are easy to read out and type. */
    private static final String ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    public static final Pattern CUSTOM_CODE_RE = Pattern.compile("^[A-Z0-9-]{4,32}$");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Db db;

    public Referrals(Db db) {
        this.db = db;
    }

    /** A random code like "K7QX-M2PA" (31^8, about 850 billion possibilities, so it can't be guessed). */
    public static String generateCode() {
        return part() + "-" + part();
    }

    private static String part() {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 4; i++) s.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        return s.toString();
    }

    public static String normalizeCode(String text) {
        return text == null ? "" : text.strip().toUpperCase(Locale.ROOT);
    }

    /** The active referral code matching `text` (any letter case), or null. */
    public Row findReferralCode(String text) {
        String code = normalizeCode(text);
        if (code.isEmpty()) return null;
        return db.get("SELECT * FROM referral_codes WHERE UPPER(code) = ? AND is_active = 1", code);
    }

    public static Map<String, Object> referralJson(Row r) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", r.get("id"));
        data.put("code", r.get("code"));
        data.put("role", r.get("role"));
        data.put("role_display", Users.ROLE_LABEL.get(r.str("role")));
        data.put("label", r.get("label"));
        data.put("is_active", r.bool("is_active"));
        data.put("uses", r.num("uses"));
        String creator = r.str("creator_username");
        data.put("created_by", creator != null && !creator.isEmpty()
            ? Users.displayName(Users.person("username", creator, "first_name", r.get("creator_first_name"),
                "last_name", r.get("creator_last_name")))
            : null);
        data.put("created_at", Fmt.iso(r.str("created_at")));
        return data;
    }
}
