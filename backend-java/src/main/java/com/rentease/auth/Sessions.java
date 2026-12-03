package com.rentease.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;

import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

import com.rentease.config.AppConfig;
import com.rentease.db.Db;
import com.rentease.db.Row;
import com.rentease.util.Fmt;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Sign-in sessions and the CSRF cookie (same scheme as the Node backend, so sessions carry over).
 *
 * Sessions: signing in creates a random token, sent to the browser in the HttpOnly `sessionid`
 * cookie. The database stores only its SHA-256 hash (hex), so a leaked database can't be used to
 * sign in. Sessions last two weeks.
 *
 * CSRF: GET /api/auth/session/ sets a `csrftoken` cookie. The React app sends it back in the
 * X-CSRFToken header on every request that changes data; see ApiFilter for the check.
 */
@Component
public class Sessions {
    public static final String SESSION_COOKIE = "sessionid";
    public static final String CSRF_COOKIE = "csrftoken";
    public static final String USER_ATTRIBUTE = "rentease.user";
    static final Duration SESSION_AGE = Duration.ofDays(14);
    static final Duration CSRF_AGE = Duration.ofDays(365);
    private static final Pattern CSRF_SHAPE = Pattern.compile("^[\\w-]{32}$");
    private static final SecureRandom RANDOM = new SecureRandom();
    /** Date.prototype.toUTCString(), e.g. "Thu, 03 Dec 2026 16:00:00 GMT". */
    private static final DateTimeFormatter COOKIE_DATE =
        DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).withZone(ZoneOffset.UTC);

    private final Db db;
    private final AppConfig config;

    public Sessions(Db db, AppConfig config) {
        this.db = db;
        this.config = config;
    }

    public static String hashToken(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String randomToken(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    /** The first cookie with this name, or null. */
    public static String cookie(HttpServletRequest req, String name) {
        Cookie[] cookies = req.getCookies();
        if (cookies == null) return null;
        for (Cookie c : cookies) if (name.equals(c.getName())) return c.getValue();
        return null;
    }

    /** The signed-in, active user for this request, or null. */
    public Row loadUser(HttpServletRequest req) {
        String token = cookie(req, SESSION_COOKIE);
        if (token == null || token.isEmpty()) return null;
        return db.get("""
            SELECT u.* FROM sessions s JOIN users u ON u.id = s.user_id
            WHERE s.id = ? AND s.expires_at > ? AND u.is_active = 1""", hashToken(token), Fmt.nowIso());
    }

    public static Row currentUser(HttpServletRequest req) {
        return (Row) req.getAttribute(USER_ATTRIBUTE);
    }

    /** Set-Cookie written exactly as Express's res.cookie() writes it (same attributes, same order). */
    private void setCookie(HttpServletResponse res, String name, String value, Duration maxAge, boolean httpOnly) {
        StringBuilder cookie = new StringBuilder(name).append('=').append(value)
            .append("; Max-Age=").append(maxAge.toSeconds())
            .append("; Path=/")
            .append("; Expires=").append(COOKIE_DATE.format(Instant.now().plus(maxAge)));
        if (httpOnly) cookie.append("; HttpOnly");
        if (config.secureCookies) cookie.append("; Secure");
        cookie.append("; SameSite=Lax");
        res.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    /** Start a session for `user` (replacing any current one) and set the cookies. */
    public String signIn(HttpServletRequest req, HttpServletResponse res, Row user) {
        signOut(req, res);
        String token = randomToken(32);
        Instant now = Instant.now();
        db.run("DELETE FROM sessions WHERE expires_at <= ?", Fmt.isoUtc(now));
        db.run("INSERT INTO sessions (id, user_id, expires_at) VALUES (?, ?, ?)",
            hashToken(token), user.id(), Fmt.isoUtc(now.plus(SESSION_AGE)));
        db.run("UPDATE users SET last_login = ? WHERE id = ?", Fmt.isoUtc(now), user.id());
        setCookie(res, SESSION_COOKIE, token, SESSION_AGE, true);
        // A new CSRF token after signing in, like Django does.
        setCsrfCookie(res);
        return token;
    }

    public void signOut(HttpServletRequest req, HttpServletResponse res) {
        String token = cookie(req, SESSION_COOKIE);
        if (token != null && !token.isEmpty()) db.run("DELETE FROM sessions WHERE id = ?", hashToken(token));
        // As Express's res.clearCookie(): an empty value that expired long ago.
        res.addHeader(HttpHeaders.SET_COOKIE, SESSION_COOKIE + "=; Path=/; Expires=Thu, 01 Jan 1970 00:00:00 GMT");
        req.setAttribute(USER_ATTRIBUTE, null);
    }

    /** A session token for `userId` without the cookie dance (tests, like Django's force_login). */
    public String createSessionToken(long userId) {
        String token = randomToken(32);
        db.run("INSERT INTO sessions (id, user_id, expires_at) VALUES (?, ?, ?)",
            hashToken(token), userId, Fmt.isoUtc(Instant.now().plus(SESSION_AGE)));
        return token;
    }

    private String setCsrfCookie(HttpServletResponse res) {
        String token = randomToken(24);
        setCookie(res, CSRF_COOKIE, token, CSRF_AGE, false);
        return token;
    }

    /** Make sure the browser has a CSRF cookie (GET /api/auth/session/ calls this). */
    public void ensureCsrfCookie(HttpServletRequest req, HttpServletResponse res) {
        String current = cookie(req, CSRF_COOKIE);
        if (current == null || !CSRF_SHAPE.matcher(current).matches()) setCsrfCookie(res);
    }
}
