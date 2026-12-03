package com.rentease.http;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.server.PathContainer;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.condition.PathPatternsRequestCondition;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.util.ServletRequestPathUtils;

import com.rentease.auth.Sessions;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Every /api request that no handler takes: an unknown URL (404), or a known URL with a
 * method it doesn't support. For the latter the Node backend still checked sign-in (401)
 * and role (403) before answering 405, so this does too.
 */
@RestController
public class ApiFallbackController {
    private static final java.util.List<RequestMethod> ORDER = java.util.List.of(
        RequestMethod.GET, RequestMethod.POST, RequestMethod.PUT, RequestMethod.PATCH, RequestMethod.DELETE,
        RequestMethod.HEAD, RequestMethod.OPTIONS, RequestMethod.TRACE);

    private final ApplicationContext context;

    public ApiFallbackController(ApplicationContext context) {
        this.context = context;
    }

    @RequestMapping("/api/**")
    public ResponseEntity<Map<String, Object>> fallback(HttpServletRequest req) {
        PathContainer path = ServletRequestPathUtils.hasParsedRequestPath(req)
            ? ServletRequestPathUtils.getParsedRequestPath(req).pathWithinApplication()
            : PathContainer.parsePath(req.getRequestURI());
        RequestMappingHandlerMapping mapping = context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);

        boolean known = false;
        Endpoint rules = null;
        Set<RequestMethod> methods = EnumSet.noneOf(RequestMethod.class);
        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry : mapping.getHandlerMethods().entrySet()) {
            if (entry.getValue().getBeanType() == ApiFallbackController.class) continue;
            PathPatternsRequestCondition patterns = entry.getKey().getPathPatternsCondition();
            if (patterns == null || patterns.getPatterns().stream()
                .noneMatch(p -> p.getPatternString().startsWith("/api/") && p.matches(path))) continue;
            known = true;
            if (rules == null) rules = Access.rules(entry.getValue());
            methods.addAll(entry.getKey().getMethodsCondition().getMethods());
        }
        if (!known) throw ApiException.notFound();
        if (rules != null) Access.check(rules, Sessions.currentUser(req));
        String allow = ORDER.stream().filter(methods::contains).map(Enum::name).collect(Collectors.joining(", "));
        return ResponseEntity.status(405).header(HttpHeaders.ALLOW, allow)
            .body(Json.obj("message", "Method \"" + req.getMethod() + "\" not allowed."));
    }
}
