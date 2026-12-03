package com.rentease.http;

import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.rentease.config.AppConfig;

import jakarta.servlet.http.HttpServletRequest;

/** Turns errors into the JSON answers the React app expects (like the Node backend's apiErrorHandler). */
@RestControllerAdvice
public class ApiErrors {
    private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);

    private final AppConfig config;

    public ApiErrors(AppConfig config) {
        this.config = config;
    }

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Map<String, Object>> apiError(ApiException error) {
        ResponseEntity.BodyBuilder response = ResponseEntity.status(error.status()).contentType(MediaType.APPLICATION_JSON);
        error.headers().forEach((name, value) -> response.header(name, value));
        return response.body(error.body());
    }

    /**
     * Anything else is a 500. Spring's own errors outside the API (like a POST to a page URL)
     * get a plain "Not found", as Express sent.
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<?> unexpected(Exception error, HttpServletRequest req) {
        if (error instanceof ErrorResponse && !ApiFilter.isApi(req.getRequestURI())) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).contentType(MediaType.TEXT_PLAIN).body("Not found");
        }
        log.error("Unexpected error", error);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", "Something went wrong on the server. Please try again.");
        // Details only with DEBUG=true in .env; the stack trace is never sent.
        if (config.debug) body.put("debug", error.getMessage() != null ? error.getMessage() : error.toString());
        return ResponseEntity.status(500).contentType(MediaType.APPLICATION_JSON).body(body);
    }
}
