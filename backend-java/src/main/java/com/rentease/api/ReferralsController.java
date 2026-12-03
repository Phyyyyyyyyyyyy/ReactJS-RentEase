package com.rentease.api;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;

import com.rentease.db.Db;
import com.rentease.db.Row;
import com.rentease.domain.Referrals;
import com.rentease.domain.Users;
import com.rentease.http.ApiException;
import com.rentease.http.CurrentUser;
import com.rentease.http.Endpoint;
import com.rentease.http.Form;
import com.rentease.http.RequestData;
import com.rentease.util.Fmt;

/** Admin API: create, list, enable/disable, and delete referral codes. */
@RestController
@Endpoint(roles = "admin")
public class ReferralsController {
    private static final String LIST_SQL = """
        SELECT rc.*, c.username AS creator_username, c.first_name AS creator_first_name, c.last_name AS creator_last_name,
          (SELECT COUNT(*) FROM users u WHERE u.referral_code_id = rc.id) AS uses
        FROM referral_codes rc LEFT JOIN users c ON c.id = rc.created_by_id""";

    private final Db db;

    public ReferralsController(Db db) {
        this.db = db;
    }

    private Row target(String rawId) {
        long id = Ids.parse(rawId);
        Row row = db.get(LIST_SQL + " WHERE rc.id = ?", id);
        if (row == null) throw ApiException.notFound();
        return row;
    }

    @GetMapping("/api/admin/referral-codes/")
    public Map<String, Object> list() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("codes", db.all(LIST_SQL + " ORDER BY rc.created_at DESC, rc.id DESC").stream().map(Referrals::referralJson).toList());
        result.put("roles", Users.options(Users.REFERRAL_ROLES));
        return result;
    }

    @PostMapping("/api/admin/referral-codes/")
    public ResponseEntity<Map<String, Object>> create(@CurrentUser Row user, RequestData body) {
        Form form = body.form();
        String role = form.choice("role", Users.REFERRAL_ROLES);
        String label = form.optionalText("label", 100);
        // Leave the code empty to generate a random one, or type your own.
        String custom = Referrals.normalizeCode(form.optionalText("code", 32));
        if (!custom.isEmpty() && form.ok("code") && !Referrals.CUSTOM_CODE_RE.matcher(custom).matches()) {
            form.error("code", "Use 4–32 letters, numbers, or dashes.");
        }
        form.check();
        for (int attempt = 0; attempt < 5; attempt++) {
            String code = custom.isEmpty() ? Referrals.generateCode() : custom;
            try {
                long id = db.insert(
                    "INSERT INTO referral_codes (code, role, label, is_active, created_by_id, created_at) VALUES (?, ?, ?, 1, ?, ?)",
                    code, role, label, user.id(), Fmt.nowIso());
                Row row = db.get(LIST_SQL + " WHERE rc.id = ?", id);
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("code", Referrals.referralJson(row));
                result.put("message", "Referral code " + code + " created for " + Users.ROLE_LABEL.get(role) + " accounts.");
                return ResponseEntity.status(201).body(result);
            } catch (RuntimeException error) {
                if (!Db.isUniqueViolation(error)) throw error;
                if (!custom.isEmpty()) throw ApiException.formErrors(Map.of("code", List.of("That code already exists. Choose another.")));
                // A random code clashed (extremely unlikely): try another.
            }
        }
        throw ApiException.fail("Could not create a unique code. Please try again.");
    }

    /** Turn a code on or off, or change its label. Disabling stops new sign-ups; existing accounts are unaffected. */
    @PutMapping("/api/admin/referral-codes/{id}/")
    public Map<String, Object> update(@PathVariable String id, RequestData body) {
        Row row = target(id);
        Form form = body.form();
        String label = form.has("label") ? form.optionalText("label", 100) : row.str("label");
        boolean active = form.has("is_active")
            ? List.of("true", "on", "1").contains(form.raw("is_active").toLowerCase())
            : row.bool("is_active");
        form.check();
        db.run("UPDATE referral_codes SET label = ?, is_active = ? WHERE id = ?", label, active ? 1 : 0, row.id());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("code", Referrals.referralJson(target(id)));
        result.put("message", "Referral code " + row.str("code") + (active ? " is active." : " is disabled."));
        return result;
    }

    /** Only unused codes can be deleted; used ones are disabled instead so the record stays. */
    @DeleteMapping("/api/admin/referral-codes/{id}/")
    public Map<String, Object> delete(@PathVariable String id) {
        Row row = target(id);
        if (row.num("uses") > 0) throw ApiException.fail("This code has been used to create accounts, so it can only be disabled.");
        db.run("DELETE FROM referral_codes WHERE id = ?", row.id());
        return Map.of("message", "Referral code " + row.str("code") + " deleted.");
    }
}
