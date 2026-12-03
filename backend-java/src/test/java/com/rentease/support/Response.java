package com.rentease.support;

import java.net.http.HttpHeaders;
import java.util.ArrayList;
import java.util.List;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.MissingNode;

/** An API response: status, parsed JSON (when it is JSON), raw text and headers. */
public record Response(int status, JsonNode json, String text, HttpHeaders headers, byte[] bytes) {

    /** The JSON value at a dotted path like "errors.username" or "codes.0.code" (MissingNode if absent). */
    public JsonNode at(String path) {
        JsonNode node = json == null ? MissingNode.getInstance() : json;
        if (path.isEmpty()) return node;
        for (String part : path.split("\\.")) {
            node = part.matches("\\d+") && node.isArray() ? node.path(Integer.parseInt(part)) : node.path(part);
        }
        return node;
    }

    public boolean has(String path) {
        return !at(path).isMissingNode();
    }

    /** Text at `path`; null for JSON null or a missing value. */
    public String str(String path) {
        JsonNode node = at(path);
        return node.isMissingNode() || node.isNull() ? null : node.asString();
    }

    public long num(String path) {
        return at(path).asLong();
    }

    public boolean bool(String path) {
        return at(path).asBoolean();
    }

    public boolean isNull(String path) {
        return at(path).isNull();
    }

    /** An array of strings at `path` (empty if missing). */
    public List<String> list(String path) {
        List<String> out = new ArrayList<>();
        for (JsonNode n : at(path)) out.add(n.asString());
        return out;
    }

    public int size(String path) {
        return at(path).size();
    }

    public String header(String name) {
        return headers.firstValue(name).orElse(null);
    }

    @Override
    public String toString() {
        return status + " " + text;
    }
}
