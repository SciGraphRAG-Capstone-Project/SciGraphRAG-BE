package com.scigraphrag.core.modules.identity.security;

import com.scigraphrag.core.config.openapi.LocalDocumentationOrigin;
import com.scigraphrag.core.config.security.AuthPolicyProperties;
import com.scigraphrag.core.config.security.CoreSecurityProperties;
import java.util.Optional;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
@RequiredArgsConstructor
public final class AuthCorsConfiguration implements WebMvcConfigurer {
    private final CoreSecurityProperties securityProperties;
    private final AuthPolicyProperties policyProperties;
    private final Optional<LocalDocumentationOrigin> localDocumentationOrigin;

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        String[] origins =
                Stream.concat(
                                Stream.of(securityProperties.webOrigin()),
                                localDocumentationOrigin.stream()
                                        .flatMap(value -> value.values().stream()))
                        .distinct()
                        .toArray(String[]::new);
        registry.addMapping("/api/v1/**")
                .allowedOrigins(origins)
                .allowedMethods("GET", "POST", "PATCH", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders(
                        "Authorization", "Content-Type", "Idempotency-Key", "X-Correlation-Id")
                .allowCredentials(true)
                .maxAge(policyProperties.corsMaxAgeSeconds());
    }
}
