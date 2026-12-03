package com.rentease.http;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.core.MethodParameter;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

import com.rentease.auth.Sessions;
import com.rentease.db.Row;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.Part;

/** Fills controller parameters: `@CurrentUser Row user` and `RequestData body`. */
public final class ArgumentResolvers {
    static final long MAX_FILE_BYTES = 10L * 1024 * 1024;
    static final int MAX_FILES = 5;
    static final int MAX_FIELDS = 50;

    private ArgumentResolvers() {}

    public static final class CurrentUserResolver implements HandlerMethodArgumentResolver {
        @Override
        public boolean supportsParameter(MethodParameter parameter) {
            return parameter.hasParameterAnnotation(CurrentUser.class) && parameter.getParameterType() == Row.class;
        }

        @Override
        public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer mav, NativeWebRequest web,
                WebDataBinderFactory binders) {
            return Sessions.currentUser(web.getNativeRequest(HttpServletRequest.class));
        }
    }

    public static final class RequestDataResolver implements HandlerMethodArgumentResolver {
        @Override
        public boolean supportsParameter(MethodParameter parameter) {
            return parameter.getParameterType() == RequestData.class;
        }

        @Override
        @SuppressWarnings("unchecked")
        public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer mav, NativeWebRequest web,
                WebDataBinderFactory binders) throws IOException {
            HttpServletRequest req = web.getNativeRequest(HttpServletRequest.class);
            Endpoint rules = parameter.getMethodAnnotation(Endpoint.class);
            if (rules == null) rules = parameter.getContainingClass().getAnnotation(Endpoint.class);
            boolean uploads = rules != null && rules.uploads();
            if (uploads && Bodies.mimeType(req).equals("multipart/form-data")) return readMultipart(req);
            Object body = req.getAttribute(Bodies.ATTRIBUTE);
            Map<String, Object> data = body instanceof Map<?, ?> map ? (Map<String, Object>) map : new LinkedHashMap<>();
            return new RequestData(data, Map.of());
        }
    }

    /** Text fields and files from multipart/form-data (limits like the Node backend's multer setup). */
    static RequestData readMultipart(HttpServletRequest req) throws IOException {
        Map<String, Object> data = new LinkedHashMap<>();
        Map<String, UploadedFile> files = new LinkedHashMap<>();
        java.util.Collection<Part> parts;
        try {
            parts = req.getParts();
        } catch (ServletException | IllegalStateException e) {
            throw ApiException.fail("The upload could not be read. Please try again.");
        }
        int fileCount = 0;
        int fieldCount = 0;
        for (Part part : parts) {
            String name = part.getName();
            if (part.getSubmittedFileName() != null) {
                if (++fileCount > MAX_FILES) throw ApiException.fail("The upload could not be read. Please try again.");
                if (part.getSize() > MAX_FILE_BYTES) {
                    throw ApiException.formErrors(Map.of(name, List.of("The file must be 10 MB or smaller.")));
                }
                try (InputStream in = part.getInputStream()) {
                    files.put(name, new UploadedFile(name, part.getSubmittedFileName(), in.readAllBytes()));
                }
            } else {
                if (++fieldCount > MAX_FIELDS) throw ApiException.fail("The upload could not be read. Please try again.");
                try (InputStream in = part.getInputStream()) {
                    Bodies.add(data, name, new String(in.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
        }
        return new RequestData(data, files);
    }
}
