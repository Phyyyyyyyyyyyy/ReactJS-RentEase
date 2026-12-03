package com.rentease.domain;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.rentease.auth.Passwords;
import com.rentease.db.Db;
import com.rentease.db.Row;
import com.rentease.media.ImageType;
import com.rentease.util.Fmt;

/** Users: roles, creating accounts, and the JSON shapes the React app reads. */
@Component
public class Users {
    public static final List<String[]> ROLES = List.of(
        new String[] {"admin", "Admin"},
        new String[] {"owner", "Property Owner"},
        new String[] {"tenant", "Tenant"},
        new String[] {"manager", "Property Manager"});
    public static final Map<String, String> ROLE_LABEL = labels(ROLES);

    /** Roles a referral code can give. Admin accounts can only be created by an admin in Users & Access. */
    public static final List<String[]> REFERRAL_ROLES = ROLES.stream().filter(r -> !r[0].equals("admin")).toList();

    /** Philippine mobile number as GCash uses it: 09XXXXXXXXX (11 digits). */
    public static final Pattern GCASH_NUMBER_RE = Pattern.compile("^09\\d{9}$");

    private static final Pattern SPACES = Pattern.compile("(?U)\\s+");

    private final Db db;

    public Users(Db db) {
        this.db = db;
    }

    public static Map<String, String> labels(List<String[]> choices) {
        Map<String, String> map = new LinkedHashMap<>();
        for (String[] c : choices) map.put(c[0], c[1]);
        return map;
    }

    /** [[value, label], ...] as [{value, label}, ...]. */
    public static List<Map<String, Object>> options(List<String[]> choices) {
        return choices.stream().map(c -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("value", c[0]);
            m.put("label", c[1]);
            return m;
        }).toList();
    }

    public static String fullName(Row u) {
        return (u.text("first_name") + " " + u.text("last_name")).strip();
    }

    public static String displayName(Row u) {
        String full = fullName(u);
        return full.isEmpty() ? u.text("username") : full;
    }

    public static String initials(Row u) {
        return Arrays.stream(SPACES.split(displayName(u))).filter(s -> !s.isEmpty()).limit(2)
            .map(part -> String.valueOf(part.charAt(0))).collect(Collectors.joining()).toUpperCase(Locale.ROOT);
    }

    public static boolean acceptsGcash(Row u) {
        return !u.text("gcash_number").isEmpty();
    }

    /** A Row from column, value pairs (for people joined into another query). */
    public static Row person(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) map.put((String) pairs[i], pairs[i + 1]);
        return new Row(map);
    }

    /** Name and avatar of another person (an owner or a tenant). */
    public static Map<String, Object> userBrief(Row u) {
        return userBrief(u, false);
    }

    public static Map<String, Object> userBrief(Row u, boolean contact) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", u.get("id"));
        data.put("username", u.get("username"));
        data.put("full_name", displayName(u));
        data.put("initials", initials(u));
        data.put("photo", ImageType.fileUrl(u.str("profile_photo")));
        if (contact) {
            data.put("email", u.get("email"));
            data.put("phone", u.get("phone"));
        }
        return data;
    }

    /** The signed-in user's own account. */
    public static Map<String, Object> userJson(Row u) {
        Map<String, Object> data = userBrief(u, true);
        data.put("first_name", u.get("first_name"));
        data.put("last_name", u.get("last_name"));
        data.put("role", u.get("role"));
        data.put("role_display", ROLE_LABEL.get(u.str("role")));
        data.put("is_active", u.bool("is_active"));
        data.put("is_superuser", "admin".equals(u.str("role")));
        data.put("date_joined", Fmt.iso(u.str("date_joined")));
        data.put("last_login", Fmt.iso(u.str("last_login")));
        if ("owner".equals(u.str("role"))) {
            data.put("gcash_name", u.get("gcash_name"));
            data.put("gcash_number", u.get("gcash_number"));
            data.put("gcash_qr", ImageType.fileUrl(u.str("gcash_qr")));
            data.put("accepts_gcash", acceptsGcash(u));
        }
        return data;
    }

    /** What createUser needs; the password is hashed, never stored as plain text. */
    public record NewUser(String username, String email, String password, String firstName, String lastName,
            String role, String phone, String gcashName, String gcashNumber, boolean isActive, Long referralCodeId) {
        public NewUser(String username, String email, String password, String firstName, String lastName, String role) {
            this(username, email, password, firstName, lastName, role, "", "", "", true, null);
        }
    }

    public Row createUser(NewUser u) {
        long id = db.insert("""
            INSERT INTO users (username, email, password, first_name, last_name, role, phone, gcash_name, gcash_number,
              is_active, date_joined, referral_code_id)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            u.username(), u.email().toLowerCase(Locale.ROOT), Passwords.hash(u.password()), nz(u.firstName()),
            nz(u.lastName()), u.role() == null ? "tenant" : u.role(), nz(u.phone()), nz(u.gcashName()), nz(u.gcashNumber()),
            u.isActive() ? 1 : 0, Fmt.nowIso(), u.referralCodeId());
        return findUser(id);
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    public Row findUser(long id) {
        return db.get("SELECT * FROM users WHERE id = ?", id);
    }

    public boolean usernameTaken(String username, long exceptId) {
        return db.get("SELECT 1 AS x FROM users WHERE LOWER(username) = LOWER(?) AND id <> ?", username, exceptId) != null;
    }

    public boolean emailTaken(String email, long exceptId) {
        return db.get("SELECT 1 AS x FROM users WHERE LOWER(email) = LOWER(?) AND id <> ?", email, exceptId) != null;
    }

    /** SELECT COUNT(*) AS n ... as a number. */
    public static long count(Db db, String sql, Object... params) {
        return db.get(sql, params).num("n");
    }
}
