package com.rentease.http;

import java.util.Arrays;
import java.util.List;

import com.rentease.config.AppConfig;

import jakarta.servlet.http.HttpServletRequest;

/** The visitor's address and the request's protocol, honoring TRUST_PROXY (like Express's "trust proxy"). */
public final class ClientInfo {
    private ClientInfo() {}

    /** The client's IP: behind N trusted proxies, the Nth address from the right of X-Forwarded-For. */
    public static String ip(HttpServletRequest req, AppConfig config) {
        String remote = req.getRemoteAddr();
        if (config.trustProxy <= 0) return remote;
        String forwarded = req.getHeader("X-Forwarded-For");
        if (forwarded == null || forwarded.isBlank()) return remote;
        List<String> hops = Arrays.stream(forwarded.split(",")).map(String::strip).filter(s -> !s.isEmpty()).toList();
        // Addresses from closest to farthest: the socket peer, then X-Forwarded-For right to left.
        int index = hops.size() - config.trustProxy;
        return index >= 0 ? hops.get(index) : hops.get(0);
    }

    public static String protocol(HttpServletRequest req, AppConfig config) {
        if (config.trustProxy > 0) {
            String proto = req.getHeader("X-Forwarded-Proto");
            if (proto != null && !proto.isBlank()) return proto.split(",")[0].strip();
        }
        return req.getScheme();
    }
}
