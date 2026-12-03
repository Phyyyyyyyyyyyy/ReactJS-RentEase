package com.rentease.domain;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import com.rentease.auth.Passwords;
import com.rentease.db.Db;
import com.rentease.db.Row;

/**
 * Make sure an admin account exists, from environment variables:
 *
 *   ADMIN_USERNAME=reuben  ADMIN_EMAIL=you@example.com  ADMIN_PASSWORD=a-strong-password
 *
 * On every start: creates the account if it's missing; if it already exists, sets its password to
 * ADMIN_PASSWORD and makes sure it is an active Admin. So these settings also recover the admin
 * account if you're locked out. Useful on hosts with no shell (like Render's free plan).
 */
@Component
public class Bootstrap {
    private static final Pattern EMAIL_RE = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@.]+$", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern USERNAME_RE = Pattern.compile("^[\\p{L}\\p{N}_.@+-]{1,150}$");

    private final Db db;
    private final Users users;

    public Bootstrap(Db db, Users users) {
        this.db = db;
        this.users = users;
    }

    /** Returns a short description of what happened (for the server log), or null. Never logs the password. */
    public String ensureAdmin(String username, String email, String password) {
        username = username == null ? "" : username.strip();
        email = email == null ? "" : email.strip().toLowerCase(Locale.ROOT);
        password = password == null ? "" : password;
        if (username.isEmpty() && password.isEmpty()) return null; // not configured
        if (!USERNAME_RE.matcher(username).matches()) {
            return "ADMIN_USERNAME is missing or has characters other than letters, numbers, and @/./+/-/_.";
        }
        if (password.isEmpty()) return "ADMIN_PASSWORD is missing.";
        List<String> problems = Passwords.problems(password, Map.of("username", username, "email", email));
        if (!problems.isEmpty()) return "ADMIN_PASSWORD was not used: " + String.join(" ", problems);

        Row existing = db.get("SELECT * FROM users WHERE LOWER(username) = LOWER(?)", username);
        if (existing != null) {
            db.run("UPDATE users SET role = 'admin', is_active = 1 WHERE id = ?", existing.id());
            if (Passwords.check(password, existing.str("password"))) return "Admin account \"" + existing.str("username") + "\" is ready.";
            db.run("UPDATE users SET password = ? WHERE id = ?", Passwords.hash(password), existing.id());
            db.run("DELETE FROM sessions WHERE user_id = ?", existing.id()); // the old password's sessions end
            return "Admin account \"" + existing.str("username") + "\" is ready (password set from ADMIN_PASSWORD).";
        }
        if (!EMAIL_RE.matcher(email).matches()) {
            return "ADMIN_EMAIL is missing or not a valid email address, so the admin account was not created.";
        }
        if (db.get("SELECT 1 AS x FROM users WHERE LOWER(email) = LOWER(?)", email) != null) {
            return "ADMIN_EMAIL " + email + " already belongs to another account, so the admin account was not created.";
        }
        users.createUser(new Users.NewUser(username, email, password, "Admin", "", "admin"));
        return "Admin account \"" + username + "\" created.";
    }
}
