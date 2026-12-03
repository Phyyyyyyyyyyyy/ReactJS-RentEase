package com.rentease.http;

import java.util.Arrays;

import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import com.rentease.auth.Sessions;
import com.rentease.db.Row;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** Runs the @Endpoint checks before an API handler: signed in (401), then role (403). */
public class Access implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
        if (!(handler instanceof HandlerMethod method) || !req.getRequestURI().startsWith("/api/")) return true;
        Endpoint rules = rules(method);
        if (rules == null) return true; // the fallback controller does its own checks
        check(rules, Sessions.currentUser(req));
        return true;
    }

    static Endpoint rules(HandlerMethod method) {
        Endpoint rules = method.getMethodAnnotation(Endpoint.class);
        return rules != null ? rules : method.getBeanType().getAnnotation(Endpoint.class);
    }

    static void check(Endpoint rules, Row user) {
        if (!rules.isPublic() && user == null) throw ApiException.message(401, "Please sign in to continue.");
        if (rules.roles().length > 0 && (user == null || !Arrays.asList(rules.roles()).contains(user.text("role")))) {
            throw ApiException.message(403, "You do not have permission to open that page.");
        }
    }
}
