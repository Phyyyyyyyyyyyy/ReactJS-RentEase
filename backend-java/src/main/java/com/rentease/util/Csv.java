package com.rentease.util;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.http.ResponseEntity;

/** CSV downloads (they open in Excel or Google Sheets). */
public final class Csv {
    private Csv() {}

    private static final Pattern FORMULA_START = Pattern.compile("^[=+\\-@\\t\\r]");
    private static final Pattern NEEDS_QUOTES = Pattern.compile("[\",\\n\\r]");

    /** One cell. Text starting with = + - @ is prefixed so spreadsheet apps don't run it as a formula. */
    public static String cell(Object value) {
        String text = value == null ? "" : String.valueOf(value);
        if (FORMULA_START.matcher(text).find()) text = "'" + text;
        return NEEDS_QUOTES.matcher(text).find() ? "\"" + text.replace("\"", "\"\"") + "\"" : text;
    }

    /** A UTF-8 CSV file (with a byte order mark, so Excel reads ₱ and ñ correctly) sent as a download. */
    public static ResponseEntity<byte[]> download(List<List<Object>> lines, String filename) {
        String csv = "﻿" + lines.stream()
            .map(line -> line.stream().map(Csv::cell).collect(Collectors.joining(",")))
            .collect(Collectors.joining("\r\n")) + "\r\n";
        return ResponseEntity.ok()
            .header("Content-Type", "text/csv; charset=utf-8")
            .header("Content-Disposition", "attachment; filename=\"" + filename + "\"")
            .body(csv.getBytes(StandardCharsets.UTF_8));
    }

    /** A row whose cells may be null (List.of can't hold nulls). */
    public static List<Object> row(Object... cells) {
        return java.util.Arrays.asList(cells);
    }
}
