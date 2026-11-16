package com.scigraphrag.core.modules.identity.security;

import com.scigraphrag.core.config.security.AuthPolicyProperties;
import com.scigraphrag.core.config.security.CoreSecurityProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
@RequiredArgsConstructor
public final class AuthCorsConfiguration implements WebMvcConfigurer {
    private final CoreSecurityProperties securityProperties;
    private final AuthPolicyProperties policyProperties;

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/v1/**")
                .allowedOrigins(securityProperties.webOrigin())
                .allowedMethods("GET", "POST", "PATCH", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders(
                        "Authorization", "Content-Type", "Idempotency-Key", "X-Correlation-Id")
                .allowCredentials(true)
                .maxAge(policyProperties.corsMaxAgeSeconds());
    }
}
