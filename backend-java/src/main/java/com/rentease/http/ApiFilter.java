package com.rentease.http;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.Set;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.rentease.auth.Sessions;
import com.rentease.config.AppConfig;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Runs first on every request, in the same order as the Node backend's middleware:
 *
 *   1. security headers (every response)
 *   2. for /api: read the JSON or form body, load the signed-in user, check CSRF,
 *      then mark the response as not cacheable
 *
 * CSRF: data-changing requests must come from this site (or a trusted origin like the Vite
 * dev server) and carry the csrftoken cookie's value in the X-CSRFToken header. Another
 * site can't read the cookie, so it can't forge the header.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class ApiFilter extends OncePerRequestFilter {
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    private final Sessions sessions;
    private final AppConfig config;
    private final Json json;

    public ApiFilter(Sessions sessions, AppConfig config, Json json) {
        this.sessions = sessions;
        this.config = config;
        this.json = json;
    }

    static boolean isApi(String uri) {
        return uri.equals("/api") || uri.startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        res.setHeader("X-Content-Type-Options", "nosniff");
        res.setHeader("X-Frame-Options", "DENY");
        res.setHeader("Referrer-Policy", "same-origin");
        if (!isApi(req.getRequestURI())) {
            chain.doFilter(req, res);
            return;
        }
        // Express matches /api/browse and /api/browse/ alike; the routes here all end in a slash.
        if (!req.getRequestURI().endsWith("/")) req = new TrailingSlash(req);

        try {
            req.setAttribute(Bodies.ATTRIBUTE, Bodies.read(req, json.mapper()));
        } catch (Bodies.BadBody bad) {
            json.write(res, bad.status, Map.of("message", bad.getMessage()));
            return;
        }
        req.setAttribute(Sessions.USER_ATTRIBUTE, sessions.loadUser(req));
        String problem = csrfProblem(req);
        if (problem != null) {
            json.write(res, 403, Map.of("message", problem));
            return;
        }
        res.setHeader("Cache-Control", "no-store");
        chain.doFilter(req, res);
    }

    /** Why the request fails the CSRF check, or null if it passes. */
    String csrfProblem(HttpServletRequest req) {
        if (SAFE_METHODS.contains(req.getMethod())) return null;
        String origin = req.getHeader("Origin");
        if (origin != null && !origin.equals("null")) {
            String own = ClientInfo.protocol(req, config) + "://" + req.getHeader("Host");
            if (!origin.equals(own) && !config.trustedOrigins.contains(origin)) {
                return "CSRF Failed: Origin checking failed - " + origin + " does not match any trusted origins.";
            }
        }
        String cookie = Sessions.cookie(req, Sessions.CSRF_COOKIE);
        if (cookie == null || cookie.isEmpty()) return "CSRF Failed: CSRF cookie not set.";
        String header = req.getHeader("X-CSRFToken");
        if (header == null || header.isEmpty()
                || !MessageDigest.isEqual(header.getBytes(StandardCharsets.UTF_8), cookie.getBytes(StandardCharsets.UTF_8))) {
            return "CSRF Failed: CSRF token missing or incorrect.";
        }
        return null;
    }

    /** The same request with a slash added to the end of its path. */
    static final class TrailingSlash extends HttpServletRequestWrapper {
        TrailingSlash(HttpServletRequest req) {
            super(req);
        }

        @Override
        public String getRequestURI() {
            return super.getRequestURI() + "/";
        }

        @Override
        public StringBuffer getRequestURL() {
            return super.getRequestURL().append('/');
        }

        @Override
        public String getServletPath() {
            String path = super.getServletPath();
            return path.endsWith("/") ? path : path + "/";
        }
    }
}
