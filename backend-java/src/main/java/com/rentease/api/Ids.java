package com.rentease.api;

import com.rentease.http.ApiException;

/** Ids from URLs like /api/browse/12/. Anything that isn't a positive whole number is a 404. */
final class Ids {
    private Ids() {}

    static long parse(String raw) {
        // Like Node's Number(): digits with optional surrounding spaces; too big or not positive is "not found".
        String text = raw == null ? "" : raw.strip();
        if (!text.matches("\\d{1,15}")) throw ApiException.notFound();
        long id = Long.parseLong(text);
        if (id <= 0 || id > 9_007_199_254_740_991L) throw ApiException.notFound();
        return id;
    }
}
