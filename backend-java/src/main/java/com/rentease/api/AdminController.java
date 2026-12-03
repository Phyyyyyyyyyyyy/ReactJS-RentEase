package com.rentease.api;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;

import com.rentease.auth.Passwords;
import com.rentease.db.Db;
import com.rentease.db.Row;
import com.rentease.domain.Users;
import com.rentease.http.ApiException;
import com.rentease.http.CurrentUser;
import com.rentease.http.Endpoint;
import com.rentease.http.Form;
import com.rentease.http.Query;
import com.rentease.http.RequestData;
import com.rentease.util.Fmt;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Admin API: manage user accounts and roles (Users & Access).
 *
 * Admins can list and search users, create accounts with any role (including Admin, which
 * can't self-register), change roles, reset passwords, and deactivate accounts. Deactivated
 * users are signed out and can't sign in.
 */
@RestController
@Endpoint(roles = "admin")
public class AdminController {
    private final Db db;
    private final Users users;

    public AdminController(Db db, Users users) {
        this.db = db;
        this.users = users;
    }

    private Row target(String rawId) {
        Row user = users.findUser(Ids.parse(rawId));
        if (user == null) throw ApiException.notFound();
        return user;
    }

    @GetMapping("/api/admin/users/")
    public Map<String, Object> list(HttpServletRequest req) {
        String q = Query.text(req, "q").strip().toLowerCase();
        String role = Query.text(req, "role");
        List<String> where = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        if (!q.isEmpty()) {
            String like = "%" + q.replaceAll("([\\\\%_])", "\\\\$1") + "%";
            where.add("(LOWER(username) LIKE ? ESCAPE '\\' OR LOWER(email) LIKE ? ESCAPE '\\' "
                + "OR LOWER(first_name) LIKE ? ESCAPE '\\' OR LOWER(last_name) LIKE ? ESCAPE '\\')");
            for (int i = 0; i < 4; i++) params.add(like);
        }
        if (Users.ROLE_LABEL.containsKey(role)) {
            where.add("role = ?");
            params.add(role);
        }
        List<Row> rows = db.all("SELECT * FROM users " + (where.isEmpty() ? "" : "WHERE " + String.join(" AND ", where))
            + " ORDER BY date_joined DESC, id DESC", params.toArray());
        Map<String, Long> counts = new HashMap<>();
        for (Row r : db.all("SELECT role, COUNT(*) AS n FROM users GROUP BY role")) counts.put(r.str("role"), r.num("n"));
        long total = counts.values().stream().mapToLong(Long::longValue).sum();
        List<Map<String, Object>> tabs = new ArrayList<>();
        tabs.add(tab("", "All", total));
        for (String[] r : Users.ROLES) tabs.add(tab(r[0], r[1], counts.getOrDefault(r[0], 0L)));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("users", rows.stream().map(Users::userJson).toList());
        result.put("role_tabs", tabs);
        return result;
    }

    private static Map<String, Object> tab(String value, String label, long count) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("value", value);
        m.put("label", label);
        m.put("count", count);
        return m;
    }

    @PostMapping("/api/admin/users/")
    public ResponseEntity<Map<String, Object>> create(RequestData body) {
        Form form = body.form();
        Map<String, String> values = AccountsController.validateNewAccount(users, form, Users.ROLES);
        form.check();
        long id;
        try {
            id = db.insert("""
                INSERT INTO users (username, email, password, first_name, last_name, role, phone, date_joined)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)""",
                values.get("username"), values.get("email"), Passwords.hash(values.get("password")), values.get("first_name"),
                values.get("last_name"), values.get("role"), values.get("phone"), Fmt.nowIso());
        } catch (RuntimeException error) {
            if (Db.isUniqueViolation(error)) throw ApiException.formErrors(Map.of("username", List.of("This username is already taken.")));
            throw error;
        }
        Row user = users.findUser(id);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("user", Users.userJson(user));
        result.put("message", "Account " + user.str("username") + " created.");
        return ResponseEntity.status(201).body(result);
    }

    @GetMapping("/api/admin/users/{id}/")
    public Map<String, Object> get(@PathVariable String id) {
        return Map.of("user", Users.userJson(target(id)));
    }

    @PutMapping("/api/admin/users/{id}/")
    public Map<String, Object> update(@PathVariable String id, @CurrentUser Row me, RequestData body) {
        Row user = target(id);
        boolean self = user.id() == me.id();
        Form form = body.form();
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("first_name", form.text("first_name", 150));
        values.put("last_name", form.text("last_name", 150));
        String email = form.email("email");
        values.put("email", email);
        values.put("phone", form.optionalText("phone", 20));
        String role = form.choice("role", Users.ROLES);
        values.put("role", role);
        int active = List.of("true", "on", "1").contains(form.raw("is_active").toLowerCase()) ? 1 : 0;
        values.put("is_active", active);
        if (!email.isEmpty() && form.ok("email") && users.emailTaken(email, user.id())) {
            form.error("email", "That email is already used by another account.");
        }
        // Admins can't lock themselves out.
        if (self && !role.isEmpty() && !role.equals("admin")) form.error("role", "You can’t remove your own Admin role.");
        if (self && active == 0) form.error("is_active", "You can’t deactivate your own account.");
        Map<String, String> person = new HashMap<>();
        for (String key : List.of("username", "first_name", "last_name", "email")) person.put(key, user.str(key));
        for (String key : List.of("first_name", "last_name", "email")) person.put(key, (String) values.get(key));
        String password = AccountsController.validateNewPassword(form, person, false);
        form.check();

        StringBuilder sql = new StringBuilder("UPDATE users SET ");
        List<Object> params = new ArrayList<>();
        for (Map.Entry<String, Object> e : values.entrySet()) {
            if (!params.isEmpty()) sql.append(", ");
            sql.append(e.getKey()).append(" = ?");
            params.add(e.getValue());
        }
        if (!password.isEmpty()) {
            sql.append(", password = ?");
            params.add(Passwords.hash(password));
        }
        params.add(user.id());
        db.tx(() -> {
            db.run(sql + " WHERE id = ?", params.toArray());
            // A new password or a deactivated account ends that user's sessions (in the same transaction).
            if ((!password.isEmpty() && !self) || active == 0) db.run("DELETE FROM sessions WHERE user_id = ?", user.id());
        });
        Row updated = users.findUser(user.id());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("user", Users.userJson(updated));
        result.put("message", "Account " + updated.str("username") + " updated.");
        return result;
    }
}
