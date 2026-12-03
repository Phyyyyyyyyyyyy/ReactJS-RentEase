package com.rentease.http;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

/**
 * The app's rate limits, by name:
 *
 *   loginPerAccount     10 wrong passwords per account per 15 minutes
 *   loginPerAddress     50 wrong passwords per network address per 15 minutes
 *   signupPerAddress    10 sign-ups per network address per hour
 *   badCodesPerAddress  10 wrong referral codes per network address per 15 minutes
 */
@Component
public class RateLimits {
    public static final Map<String, long[]> DEFAULTS = Map.of(
        "loginPerAccount", new long[] {10, 15 * 60_000L},
        "loginPerAddress", new long[] {50, 15 * 60_000L},
        "signupPerAddress", new long[] {10, 60 * 60_000L},
        "badCodesPerAddress", new long[] {10, 15 * 60_000L});

    private final Map<String, RateLimiter> limiters = new ConcurrentHashMap<>();

    public RateLimits() {
        reset();
    }

    public RateLimiter get(String name) {
        RateLimiter limiter = limiters.get(name);
        if (limiter == null) throw new IllegalArgumentException("No rate limit named " + name);
        return limiter;
    }

    /** Use a different limit (tests). */
    public void configure(String name, int limit, long windowMs) {
        limiters.put(name, new RateLimiter(limit, windowMs));
    }

    /** Back to the default limits, with no attempts counted. */
    public void reset() {
        DEFAULTS.forEach((name, d) -> limiters.put(name, new RateLimiter((int) d[0], d[1])));
    }
}
