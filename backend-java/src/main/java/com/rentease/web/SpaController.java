package com.rentease.web;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.rentease.config.AppConfig;

import jakarta.servlet.http.HttpServletRequest;

/**
 * The built React app (frontend/dist): its files, and index.html for every other URL so
 * React Router can show the right page.
 */
@RestController
public class SpaController {
    private static final Pattern INLINE_SCRIPT = Pattern.compile("<script>([\\s\\S]*?)</script>");
    private static final Map<String, String> TYPES = Map.of(
        "js", "text/javascript; charset=UTF-8", "mjs", "text/javascript; charset=UTF-8",
        "css", "text/css; charset=UTF-8", "html", "text/html; charset=UTF-8",
        "json", "application/json; charset=UTF-8", "webmanifest", "application/manifest+json; charset=UTF-8",
        "svg", "image/svg+xml", "ico", "image/x-icon", "woff2", "font/woff2", "woff", "font/woff");

    private final Path dist;

    public SpaController(AppConfig config) {
        this.dist = config.frontendDist.toAbsolutePath().normalize();
    }

    @GetMapping("/**")
    public ResponseEntity<?> page(HttpServletRequest req) throws IOException {
        Path file = staticFile(req.getRequestURI());
        if (file != null) {
            return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "public, max-age=0")
                .header(HttpHeaders.CONTENT_TYPE, contentType(file)).body(new FileSystemResource(file));
        }
        Path index = dist.resolve("index.html");
        if (!Files.isRegularFile(index)) {
            return ResponseEntity.status(503).contentType(new MediaType("text", "plain", StandardCharsets.UTF_8)).body(
                "The React app has not been built yet. Run \"npm run build\" in frontend/, "
                + "or use the dev server: \"npm run dev\" in frontend/ and open http://localhost:5173/.");
        }
        String html = Files.readString(index, StandardCharsets.UTF_8);
        return ResponseEntity.ok().header("Content-Security-Policy", contentSecurityPolicy(html))
            .contentType(new MediaType("text", "html", StandardCharsets.UTF_8)).body(html);
    }

    /** A file in dist for this URL path (not index.html's fallback), or null. Dotfiles and paths leaving dist don't count. */
    private Path staticFile(String uri) {
        String relative = java.net.URLDecoder.decode(uri.replace("+", "%2B"), StandardCharsets.UTF_8).replaceFirst("^/+", "");
        if (relative.isEmpty()) return null;
        for (String part : relative.split("/")) {
            if (part.startsWith(".")) return null;
        }
        Path target = dist.resolve(relative).normalize();
        return target.startsWith(dist) && Files.isRegularFile(target) ? target : null;
    }

    private static String contentType(Path file) {
        String name = file.getFileName().toString();
        String ext = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1).toLowerCase() : "";
        if (TYPES.containsKey(ext)) return TYPES.get(ext);
        return MediaTypeFactory.getMediaType(name).map(MediaType::toString).orElse("application/octet-stream");
    }

    /**
     * Content-Security-Policy for the React app: the browser may only run scripts from this
     * site (plus the page's own inline theme script, allowed by its hash), so text someone
     * types, like a username, can never run as code.
     *
     * Browsers turn CRLF and CR line endings into LF before hashing a script, so the hash is
     * taken the same way: a Windows checkout writes index.html with CRLF.
     */
    static String contentSecurityPolicy(String html) {
        List<String> inline = new ArrayList<>();
        Matcher m = INLINE_SCRIPT.matcher(html);
        while (m.find()) {
            String script = m.group(1).replace("\r\n", "\n").replace('\r', '\n');
            inline.add("'sha256-" + sha256Base64(script) + "'");
        }
        return String.join("; ",
            "default-src 'self'",
            ("script-src 'self' " + String.join(" ", inline)).strip(),
            "style-src 'self' 'unsafe-inline'",
            "img-src 'self' data: blob:",
            "connect-src 'self'",
            "object-src 'none'",
            "base-uri 'self'",
            "form-action 'self'",
            "frame-ancestors 'none'");
    }

    private static String sha256Base64(String text) {
        try {
            return Base64.getEncoder().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
