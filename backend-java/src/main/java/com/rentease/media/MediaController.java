package com.rentease.media;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.rentease.config.AppConfig;

import jakarta.servlet.http.HttpServletRequest;
import tools.jackson.databind.json.JsonMapper;

/** Serves uploaded images at /media/<folder>/<name>.<type>. */
@RestController
public class MediaController {
    private final MediaStorage media;

    public MediaController(MediaStorage media) {
        this.media = media;
    }

    @GetMapping("/media/**")
    public ResponseEntity<?> serve(HttpServletRequest req) {
        String relative;
        try {
            relative = URLDecoder.decode(req.getRequestURI().substring("/media".length()).replaceFirst("^/+", "")
                .replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return notFound();
        }
        MediaStorage.Stored file = relative.isEmpty() ? null : media.load(relative);
        if (file == null) return notFound();
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, file.cacheControl())
            .contentType(MediaType.parseMediaType(file.contentType())).body(file.bytes());
    }

    private static ResponseEntity<String> notFound() {
        return ResponseEntity.status(404).contentType(MediaType.TEXT_PLAIN).body("Not found");
    }

    @Configuration
    public static class Setup {
        /** Supabase Storage when it's configured, otherwise the media folder. */
        @Bean
        public MediaStorage mediaStorage(AppConfig config, JsonMapper mapper) {
            if (!config.supabaseUrl.isEmpty() && !config.supabaseServiceKey.isEmpty()) {
                return new SupabaseStorage(config.supabaseUrl, config.supabaseServiceKey, config.supabaseBucket, mapper);
            }
            return new DiskStorage(config.mediaDir);
        }
    }
}
