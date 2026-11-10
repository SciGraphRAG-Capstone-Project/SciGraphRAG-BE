package com.scigraphrag.core.modules.identity.security;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.config.security.SecurityErrorWriter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpMethod;
import org.springframework.web.filter.OncePerRequestFilter;

/** Enforces browser-origin checks before cookie-authenticated operations reach a controller. */
@RequiredArgsConstructor
public final class TrustedOriginFilter extends OncePerRequestFilter {
    private static final Set<String> PROTECTED_PATHS =
            Set.of("/api/v1/auth/token/refresh", "/api/v1/auth/logout", "/api/v1/auth/logout-all");

    private final TrustedOriginValidator origins;
    private final SecurityErrorWriter errors;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !HttpMethod.POST.matches(request.getMethod())
                || !PROTECTED_PATHS.contains(applicationPath(request));
    }

    private static String applicationPath(HttpServletRequest request) {
        String requestUri = request.getRequestURI();
        String contextPath = request.getContextPath();
        return contextPath.isEmpty() ? requestUri : requestUri.substring(contextPath.length());
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        if (!origins.isTrusted(request.getHeader("Origin"), request.getHeader("Referer"))) {
            errors.write(
                    request,
                    response,
                    HttpServletResponse.SC_FORBIDDEN,
                    ErrorCode.CSRF_VALIDATION_FAILED,
                    "Request origin is not trusted");
            return;
        }
        filterChain.doFilter(request, response);
    }
}
