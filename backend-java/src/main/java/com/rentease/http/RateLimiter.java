package com.rentease.http;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Limits how often something can happen, to stop password guessing and mass sign-ups.
 * Counts are kept in memory (they reset when the server restarts).
 *
 *   if (limiter.retryAfter(key) > 0) -> refuse;  limiter.hit(key) after a failure;  limiter.reset(key) after success.
 */
public class RateLimiter {
    private final int limit;
    private final long windowMs;
    private final LongSupplier clock;
    private final Map<String, Deque<Long>> hits = new HashMap<>();

    public RateLimiter(int limit, long windowMs) {
        this(limit, windowMs, System::currentTimeMillis);
    }

    public RateLimiter(int limit, long windowMs, LongSupplier clock) {
        this.limit = limit;
        this.windowMs = windowMs;
        this.clock = clock;
    }

    private Deque<Long> recent(String key, long now) {
        Deque<Long> times = hits.get(key);
        if (times == null) return new ArrayDeque<>();
        while (!times.isEmpty() && now - times.peekFirst() >= windowMs) times.pollFirst();
        if (times.isEmpty()) hits.remove(key);
        return times;
    }

    /** Seconds until `key` may try again, or 0 if it isn't blocked. */
    public synchronized long retryAfter(String key) {
        long now = clock.getAsLong();
        Deque<Long> times = recent(key, now);
        if (times.size() < limit) return 0;
        // The hit that has to expire before another try is allowed.
        Iterator<Long> it = times.iterator();
        for (int i = 0; i < times.size() - limit; i++) it.next();
        long blocking = it.next();
        return (long) Math.ceil((blocking + windowMs - now) / 1000.0);
    }

    public synchronized void hit(String key) {
        long now = clock.getAsLong();
        Deque<Long> times = recent(key, now);
        times.addLast(now);
        hits.put(key, times);
        if (hits.size() > 10_000) prune(now);
    }

    public synchronized void reset(String key) {
        hits.remove(key);
    }

    private void prune(long now) {
        for (String key : new java.util.ArrayList<>(hits.keySet())) recent(key, now);
    }

    /** "1 minute", "15 minutes": how long to wait, rounded up to whole minutes. */
    public static String minutes(long seconds) {
        long m = Math.max(1, (long) Math.ceil(seconds / 60.0));
        return m + " minute" + (m == 1 ? "" : "s");
    }
}
