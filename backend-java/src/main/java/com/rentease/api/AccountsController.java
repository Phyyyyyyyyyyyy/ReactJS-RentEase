package com.rentease.api;

import static com.rentease.domain.Users.count;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import com.rentease.auth.Passwords;
import com.rentease.auth.Sessions;
import com.rentease.config.AppConfig;
import com.rentease.db.Db;
import com.rentease.db.Row;
import com.rentease.domain.Billing;
import com.rentease.domain.Billing.Ledger;
import com.rentease.domain.Notifications;
import com.rentease.domain.Payments;
import com.rentease.domain.Properties;
import com.rentease.domain.Referrals;
import com.rentease.domain.Users;
import com.rentease.http.ApiException;
import com.rentease.http.ClientInfo;
import com.rentease.http.CurrentUser;
import com.rentease.http.Endpoint;
import com.rentease.http.Form;
import com.rentease.http.RateLimiter;
import com.rentease.http.RateLimits;
import com.rentease.http.RequestData;
import com.rentease.http.UploadedFile;
import com.rentease.media.ImageType;
import com.rentease.media.MediaStorage;
import com.rentease.util.Fmt;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** Accounts API: session, sign in/out, registration, profile, sidebar badges, dashboards. */
@RestController
public class AccountsController {
    /** Letters, digits and @/./+/-/_ only. */
    static final Pattern USERNAME_RE = Pattern.compile("^[\\p{L}\\p{N}_.@+-]+$");

    /** Checking a password takes time; do it even for unknown accounts so the response time doesn't reveal which exist. */
    private static volatile String dummyHash;

    private final Db db;
    private final Users users;
    private final Sessions sessions;
    private final Referrals referrals;
    private final Notifications notifications;
    private final Billing billing;
    private final MediaStorage media;
    private final AppConfig config;

    // Stop password guessing: after too many wrong passwords for one account, or from one network
    // address, sign-in is refused for a while (HTTP 429). Also stops mass sign-ups and guessing referral codes.
    private final RateLimits limits;

    public AccountsController(Db db, Users users, Sessions sessions, Referrals referrals, Notifications notifications,
            Billing billing, MediaStorage media, AppConfig config, RateLimits limits) {
        this.db = db;
        this.users = users;
        this.sessions = sessions;
        this.referrals = referrals;
        this.notifications = notifications;
        this.billing = billing;
        this.media = media;
        this.config = config;
        this.limits = limits;
    }

    // ---------------------------------------------------- shared validation

    /**
     * Validate the fields of a new account (registration, and admins creating users). `roles`
     * are the roles to choose from; without it (sign-up) the role comes from the referral code
     * instead. Returns the cleaned values; errors are recorded on `form`.
     */
    public static Map<String, String> validateNewAccount(Users users, Form form, List<String[]> roles) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("first_name", form.text("first_name", 150));
        values.put("last_name", form.text("last_name", 150));
        values.put("username", form.text("username", 150));
        values.put("email", form.email("email"));
        values.put("phone", form.text("phone", 20));
        if (roles != null) values.put("role", form.choice("role", roles));
        String username = values.get("username");
        if (!username.isEmpty() && form.ok("username")) {
            if (!USERNAME_RE.matcher(username).matches()) {
                form.error("username", "Enter a valid username. This value may contain only letters, numbers, and @/./+/-/_ characters.");
            } else if (users.usernameTaken(username, 0)) {
                form.error("username", "This username is already taken.");
            }
        }
        String email = values.get("email");
        if (!email.isEmpty() && form.ok("email") && users.emailTaken(email, 0)) {
            form.error("email", "An account with this email already exists.");
        }
        values.put("password", validateNewPassword(form, values, true));
        return values;
    }

    /** password1 + password2: must match and pass the password rules. Errors go on password2. */
    public static String validateNewPassword(Form form, Map<String, String> user, boolean required) {
        String password1 = form.text("password1", required, null, false);
        String password2 = form.text("password2", required || !password1.isEmpty(), null, false);
        if (password1.isEmpty() || password2.isEmpty()) return "";
        if (!password1.equals(password2)) {
            form.error("password2", "The two password fields didn’t match.");
            return "";
        }
        for (String problem : Passwords.problems(password2, user)) form.error("password2", problem);
        return password2;
    }

    private static ApiException tooMany(String message, long wait) {
        return ApiException.fail(message, 429).header("Retry-After", String.valueOf(wait));
    }

    // ------------------------------------------------------------- endpoints

    /** Who is signed in (or null). Also sets the CSRF cookie the React app needs. */
    @Endpoint(isPublic = true)
    @GetMapping("/api/auth/session/")
    public Map<String, Object> session(@CurrentUser Row user, HttpServletRequest req, HttpServletResponse res) {
        sessions.ensureCsrfCookie(req, res);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("user", user != null ? Users.userJson(user) : null);
        return body;
    }

    @Endpoint(isPublic = true)
    @PostMapping("/api/auth/login/")
    public Map<String, Object> login(RequestData body, HttpServletRequest req, HttpServletResponse res) {
        Form form = body.form();
        String username = form.text("username", 254);
        String password = form.text("password", true, null, false);
        form.check();
        // Usernames may contain '@', so always try both. A username match wins over another
        // account whose email happens to be the same text.
        Row user = db.get("""
            SELECT * FROM users WHERE LOWER(username) = LOWER(?) OR LOWER(email) = LOWER(?)
            ORDER BY CASE WHEN LOWER(username) = LOWER(?) THEN 0 ELSE 1 END, id LIMIT 1""", username, username, username);
        // Count by account id, so switching between username and email doesn't reset the count.
        String accountKey = user != null ? "user:" + user.id() : "name:" + username.toLowerCase();
        String ip = ClientInfo.ip(req, config);
        long wait = Math.max(limits.get("loginPerAccount").retryAfter(accountKey), limits.get("loginPerAddress").retryAfter(ip));
        if (wait > 0) {
            throw tooMany("Too many failed sign-in attempts. Please wait " + RateLimiter.minutes(wait) + " and try again.", wait);
        }
        boolean ok = false;
        if (user != null) {
            ok = Passwords.check(password, user.str("password"));
        } else {
            if (dummyHash == null) dummyHash = Passwords.hash("timing-only");
            Passwords.check(password, dummyHash);
        }
        if (!ok || !user.bool("is_active")) {
            limits.get("loginPerAccount").hit(accountKey);
            limits.get("loginPerAddress").hit(ip);
            String message = "Invalid username/email or password. Please try again.";
            throw ApiException.formErrors(Map.of("non_field_errors", List.of(message)), message);
        }
        limits.get("loginPerAccount").reset(accountKey);
        sessions.signIn(req, res, user);
        Row fresh = users.findUser(user.id());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("user", Users.userJson(fresh));
        String name = user.text("first_name").isEmpty() ? user.text("username") : user.text("first_name");
        result.put("message", "Welcome back, " + name + "!");
        return result;
    }

    @Endpoint(isPublic = true)
    @PostMapping("/api/auth/logout/")
    public Map<String, Object> logout(HttpServletRequest req, HttpServletResponse res) {
        sessions.signOut(req, res);
        return Map.of("message", "You have been signed out.");
    }

    /** Signing up needs a referral code from an admin. The code decides the role. */
    @Endpoint(isPublic = true)
    @PostMapping("/api/auth/register/")
    public ResponseEntity<Map<String, Object>> register(@CurrentUser Row current, RequestData body, HttpServletRequest req) {
        if (current != null) throw ApiException.fail("You are already signed in.");
        String ip = ClientInfo.ip(req, config);
        long wait = Math.max(limits.get("signupPerAddress").retryAfter(ip), limits.get("badCodesPerAddress").retryAfter(ip));
        if (wait > 0) {
            throw tooMany("Too many sign-up attempts from this network. Please wait " + RateLimiter.minutes(wait)
                + " and try again.", wait);
        }
        Form form = body.form();
        String codeText = form.text("referral_code", 64);
        Row referral = !codeText.isEmpty() && form.ok("referral_code") ? referrals.findReferralCode(codeText) : null;
        if (!codeText.isEmpty() && form.ok("referral_code") && referral == null) {
            limits.get("badCodesPerAddress").hit(ip);
            form.error("referral_code", "This referral code isn’t valid. Check it with the person who gave it to you.");
        }
        Map<String, String> values = validateNewAccount(users, form, null);
        form.check();
        try {
            db.insert("""
                INSERT INTO users (username, email, password, first_name, last_name, role, phone, date_joined, referral_code_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                values.get("username"), values.get("email"), Passwords.hash(values.get("password")), values.get("first_name"),
                values.get("last_name"), referral.str("role"), values.get("phone"), Fmt.nowIso(), referral.id());
        } catch (RuntimeException error) {
            // The same username or email registered at the same moment by another request.
            if (Db.isUniqueViolation(error)) {
                throw ApiException.formErrors(Map.of("username", List.of("This username or email is already taken.")));
            }
            throw error;
        }
        limits.get("signupPerAddress").hit(ip);
        return ResponseEntity.status(201).body(Map.of(
            "message", "Account created as " + Users.ROLE_LABEL.get(referral.str("role")) + ". You can now sign in."));
    }

    /** Always the signed-in user: there is no user id in the URL, so nobody can view or edit someone else's profile. */
    @Endpoint(uploads = true)
    @GetMapping("/api/profile/")
    public Map<String, Object> profile(@CurrentUser Row user) {
        return Map.of("user", Users.userJson(user));
    }

    @Endpoint(uploads = true)
    @PostMapping("/api/profile/")
    public Map<String, Object> updateProfile(@CurrentUser Row user, RequestData body) throws java.io.IOException {
        boolean isOwner = "owner".equals(user.str("role"));
        Form form = body.form();
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("first_name", form.text("first_name", 150));
        values.put("last_name", form.text("last_name", 150));
        String email = form.email("email");
        values.put("email", email);
        values.put("phone", form.optionalText("phone", 20));
        if (!email.isEmpty() && form.ok("email") && users.emailTaken(email, user.id())) {
            form.error("email", "That email is already used by another account.");
        }

        // Image fields work like a file input with a "Clear" checkbox.
        List<String> imageFields = isOwner ? List.of("profile_photo", "gcash_qr") : List.of("profile_photo");
        Map<String, UploadedFile> imageChanges = new LinkedHashMap<>();
        for (String field : imageFields) {
            UploadedFile file = form.file(field);
            boolean clear = List.of("on", "true", "1").contains(form.raw(field + "-clear"));
            if (file != null && clear) {
                form.error(field, "Please either submit a file or check the clear checkbox, not both.");
            } else if (file != null) {
                if (ImageType.of(file) != null) imageChanges.put(field, file);
                else form.error(field, ImageType.INVALID_IMAGE);
            } else if (clear) {
                imageChanges.put(field, null);
            }
        }

        // Only property owners receive rent, so only they set GCash details.
        if (isOwner) {
            String gcashName = form.optionalText("gcash_name", 100);
            values.put("gcash_name", gcashName);
            // Accept "0917 123 4567" or "0917-123-4567".
            String number = form.optionalText("gcash_number", 15).replaceAll("[\\s-]", "");
            if (!number.isEmpty() && form.ok("gcash_number") && !Users.GCASH_NUMBER_RE.matcher(number).matches()) {
                form.error("gcash_number", "Enter an 11-digit mobile number starting with 09, e.g. 09171234567.");
            }
            values.put("gcash_number", number);
            if (!number.isEmpty() && form.ok("gcash_number") && gcashName.isEmpty() && form.ok("gcash_name")) {
                form.error("gcash_name", "Enter the name on your GCash account so tenants can check they are paying you.");
            }
        }
        form.check();

        for (Map.Entry<String, UploadedFile> change : imageChanges.entrySet()) {
            String field = change.getKey();
            String folder = field.equals("gcash_qr") ? "gcash_qr" : "profile_photos";
            values.put(field, change.getValue() != null ? media.save(folder, change.getValue()) : "");
            media.remove(user.str(field));
        }
        StringBuilder sets = new StringBuilder();
        for (String column : values.keySet()) sets.append(sets.isEmpty() ? "" : ", ").append(column).append(" = ?");
        Object[] params = new Object[values.size() + 1];
        int i = 0;
        for (Object v : values.values()) params[i++] = v;
        params[i] = user.id();
        db.run("UPDATE users SET " + sets + " WHERE id = ?", params);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("user", Users.userJson(users.findUser(user.id())));
        result.put("message", "Profile updated successfully.");
        return result;
    }

    /** Sidebar "needs attention" counts. */
    @Endpoint
    @GetMapping("/api/badges/")
    public Map<String, Object> badges(@CurrentUser Row user) {
        String role = user.str("role");
        long pendingApplications = 0;
        long pendingPayments = 0;
        if (role.equals("tenant")) {
            pendingApplications = count(db, "SELECT COUNT(*) AS n FROM applications WHERE tenant_id = ? AND status = 'pending'",
                user.id());
        } else if (role.equals("owner") || role.equals("manager")) {
            pendingApplications = count(db, """
                SELECT COUNT(*) AS n FROM applications a JOIN units u ON u.id = a.unit_id
                JOIN properties p ON p.id = u.property_id WHERE %s AND a.status = 'pending'""".formatted(Properties.runs("p")),
                user.id(), user.id());
            pendingPayments = countPendingPayments(user.id());
        }
        if (role.equals("tenant")) notifications.remindTenant(user.id());
        long unread = count(db, "SELECT COUNT(*) AS n FROM notifications WHERE user_id = ? AND is_read = 0", user.id());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("pending_applications", pendingApplications);
        result.put("pending_payments", pendingPayments);
        result.put("unread_notifications", unread);
        return result;
    }

    /** The numbers for the signed-in user's own dashboard (one per role). */
    @Endpoint
    @GetMapping("/api/dashboard/")
    public Map<String, Object> dashboard(@CurrentUser Row user) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("role", user.get("role"));
        result.putAll(switch (user.str("role")) {
            case "admin" -> adminDashboard();
            case "tenant" -> tenantDashboard(user);
            default -> runnerDashboard(user);
        });
        return result;
    }

    /** GCash payments waiting for confirmation on properties the user owns or manages. */
    long countPendingPayments(long userId) {
        return count(db, """
            SELECT COUNT(*) AS n FROM payments pay JOIN applications a ON a.id = pay.tenancy_id
            JOIN units u ON u.id = a.unit_id JOIN properties p ON p.id = u.property_id
            WHERE %s AND pay.status = 'pending'""".formatted(Properties.runs("p")), userId, userId);
    }

    private Map<String, Object> adminDashboard() {
        Map<String, Long> counts = new HashMap<>();
        for (Row r : db.all("SELECT role, COUNT(*) AS n FROM users GROUP BY role")) counts.put(r.str("role"), r.num("n"));
        List<Row> recent = db.all("SELECT * FROM users ORDER BY date_joined DESC, id DESC LIMIT 8");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("total_users", count(db, "SELECT COUNT(*) AS n FROM users"));
        data.put("active_users", count(db, "SELECT COUNT(*) AS n FROM users WHERE is_active = 1"));
        data.put("active_codes", count(db, "SELECT COUNT(*) AS n FROM referral_codes WHERE is_active = 1"));
        data.put("role_counts", Users.ROLES.stream().map(r -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("role", r[0]);
            m.put("label", r[1]);
            m.put("count", counts.getOrDefault(r[0], 0L));
            return m;
        }).toList());
        data.put("recent_users", recent.stream().map(u -> {
            Map<String, Object> m = Users.userBrief(u, true);
            m.put("role_display", Users.ROLE_LABEL.get(u.str("role")));
            m.put("is_active", u.bool("is_active"));
            m.put("date_joined", Fmt.iso(u.str("date_joined")));
            return m;
        }).toList());
        return data;
    }

    /** Owner and Property Manager dashboards: the properties they own or manage. */
    private Map<String, Object> runnerDashboard(Row user) {
        String runs = Properties.runs("p");
        List<Row> pending = db.all("""
            SELECT a.id, a.created_at, u.name AS unit_name, p.name AS property_name, a.tenant_id,
              t.username AS t_username, t.first_name AS t_first_name, t.last_name AS t_last_name,
              t.profile_photo AS t_profile_photo
            FROM applications a JOIN units u ON u.id = a.unit_id JOIN properties p ON p.id = u.property_id
            JOIN users t ON t.id = a.tenant_id
            WHERE %s AND a.status = 'pending'
            ORDER BY a.created_at DESC, a.id DESC""".formatted(runs), user.id(), user.id());
        String unitsSql = "SELECT COUNT(*) AS n FROM units u JOIN properties p ON p.id = u.property_id WHERE " + runs;
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("payments_to_confirm", countPendingPayments(user.id()));
        data.put("property_count", count(db, "SELECT COUNT(*) AS n FROM properties p WHERE " + runs, user.id(), user.id()));
        data.put("unit_count", count(db, unitsSql, user.id(), user.id()));
        data.put("vacant_units", count(db, unitsSql + " AND u.status = 'vacant'", user.id(), user.id()));
        data.put("app_pending", pending.size());
        data.put("recent_pending", pending.stream().limit(5).map(a -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", a.get("id"));
            m.put("tenant", Users.userBrief(Users.person("id", a.get("tenant_id"), "username", a.get("t_username"),
                "first_name", a.get("t_first_name"), "last_name", a.get("t_last_name"),
                "profile_photo", a.get("t_profile_photo"))));
            m.put("property_name", a.get("property_name"));
            m.put("unit_name", a.get("unit_name"));
            m.put("created_at", Fmt.iso(a.str("created_at")));
            return m;
        }).toList());
        data.put("occupied_units", count(db, unitsSql + " AND u.status = 'occupied'", user.id(), user.id()));

        // GCash payments waiting for a check, oldest first (the order the payments page lists them).
        data.put("pending_payments", db.all(Payments.PAYMENT_SELECT + " WHERE " + runs
                + " AND pay.status = 'pending' ORDER BY pay.created_at, pay.id LIMIT 5", user.id(), user.id())
            .stream().map(p -> Payments.paymentJson(p, user)).toList());

        // Rent: what tenants owe now, what is past due, and what came in this month.
        List<Ledger> ledgers = billing.ledgersFor(billing.tenanciesFor(Billing.Filter.runner(user.id())));
        data.put("outstanding", Fmt.money(ledgers.stream().mapToLong(Ledger::balance).sum()));
        data.put("overdue_total", Fmt.money(ledgers.stream().mapToLong(Ledger::overdue).sum()));
        data.put("overdue_count", ledgers.stream().filter(l -> l.overdue() > 0).count());
        data.put("overdue_rent",ledgers.stream().filter(l -> l.overdue() > 0)
            .sorted((a, b) -> Long.compare(b.overdue(), a.overdue())).limit(5).map(l -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("tenancy_id", l.tenancy().id());
                m.put("tenant", Users.userBrief(l.tenancy().tenant()));
                m.put("property_name", l.tenancy().property().name());
                m.put("unit_name", l.tenancy().unit().name());
                m.put("overdue", Fmt.money(l.overdue()));
                return m;
            }).toList());
        data.put("received_this_month", Fmt.money(count(db, """
            SELECT COALESCE(SUM(pay.amount), 0) AS n FROM payments pay
            JOIN applications a ON a.id = pay.tenancy_id JOIN units u ON u.id = a.unit_id JOIN properties p ON p.id = u.property_id
            WHERE %s AND pay.status = 'confirmed' AND pay.paid_on >= ?""".formatted(runs),
            user.id(), user.id(), Billing.monthStart(Fmt.today()))));

        data.put("properties", db.all("""
            SELECT p.id, p.name, COUNT(u.id) AS units,
              COUNT(u.id) FILTER (WHERE u.status = 'occupied') AS occupied,
              COUNT(u.id) FILTER (WHERE u.status = 'vacant') AS vacant,
              (SELECT COUNT(*) FROM applications a JOIN units pu ON pu.id = a.unit_id
                WHERE pu.property_id = p.id AND a.status = 'pending') AS pending
            FROM properties p LEFT JOIN units u ON u.property_id = p.id
            WHERE %s GROUP BY p.id, p.name ORDER BY p.name, p.id""".formatted(runs), user.id(), user.id())
            .stream().map(r -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", r.id());
                m.put("name", r.get("name"));
                m.put("units", r.num("units"));
                m.put("occupied", r.num("occupied"));
                m.put("vacant", r.num("vacant"));
                m.put("pending", r.num("pending"));
                return m;
            }).toList());
        return data;
    }

    private Map<String, Object> tenantDashboard(Row user) {
        List<Ledger> ledgers = billing.ledgersFor(billing.tenanciesFor(Billing.Filter.tenant(user.id()))).stream()
            .filter(l -> l.active() || l.balance() != 0).toList();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("rent", ledgers.stream().map(l -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("tenancy_id", l.tenancy().id());
            m.put("property_name", l.tenancy().property().name());
            m.put("unit_name", l.tenancy().unit().name());
            m.put("balance", Fmt.money(l.balance()));
            m.put("overdue", Fmt.money(l.overdue()));
            m.put("credit", Fmt.money(l.credit()));
            m.put("pending_total", Fmt.money(l.pendingTotal()));
            m.put("pending_count", l.pendingCount());
            m.put("tenancy_start", Fmt.iso(l.tenancy().start()));
            m.put("lease_end", l.tenancy().lease() != null ? l.tenancy().lease().endDate() : null);
            Map<String, Object> current = null;
            if (l.current() != null) {
                current = new LinkedHashMap<>();
                current.put("period", l.current().charge().get("period"));
                current.put("due_date", l.current().charge().get("due_date"));
            }
            m.put("current", current);
            return m;
        }).toList());
        data.put("vacant_units", count(db, "SELECT COUNT(*) AS n FROM units WHERE status = 'vacant'"));
        data.put("app_total", count(db, "SELECT COUNT(*) AS n FROM applications WHERE tenant_id = ?", user.id()));
        data.put("app_pending", count(db, "SELECT COUNT(*) AS n FROM applications WHERE tenant_id = ? AND status = ?",
            user.id(), "pending"));
        data.put("app_approved", count(db, "SELECT COUNT(*) AS n FROM applications WHERE tenant_id = ? AND status = ?",
            user.id(), "approved"));
        // Open applications first, then the newest.
        data.put("applications", db.all("""
            SELECT a.id, a.status, a.created_at, u.name AS unit_name, u.monthly_rent, p.id AS property_id, p.name AS property_name,
              %s
            FROM applications a JOIN units u ON u.id = a.unit_id JOIN properties p ON p.id = u.property_id
            WHERE a.tenant_id = ?
            ORDER BY CASE a.status WHEN 'pending' THEN 0 WHEN 'approved' THEN 1 ELSE 2 END, a.created_at DESC, a.id DESC
            LIMIT 5""".formatted(Properties.COVER_PHOTO), user.id()).stream().map(a -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", a.id());
                m.put("status", a.get("status"));
                m.put("property_id", a.get("property_id"));
                m.put("property_name", a.get("property_name"));
                m.put("cover", ImageType.fileUrl(a.str("cover_photo")));
                m.put("unit_name", a.get("unit_name"));
                m.put("monthly_rent", Fmt.money(a.num("monthly_rent")));
                m.put("created_at", Fmt.iso(a.str("created_at")));
                return m;
            }).toList());
        data.put("recent_payments", db.all(Payments.PAYMENT_SELECT + " WHERE a.tenant_id = ? " + Payments.PAYMENT_ORDER + " LIMIT 3",
            user.id()).stream().map(p -> Payments.paymentJson(p, user)).toList());
        return data;
    }
}
