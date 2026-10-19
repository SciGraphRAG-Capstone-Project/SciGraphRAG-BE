package com.scigraphrag.core.modules.identity.security;

import java.util.List;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
public final class AuthCorsConfiguration implements WebMvcConfigurer {
    private final List<String> allowedOrigins;

    public AuthCorsConfiguration() {
        this(List.of(System.getenv().getOrDefault("CORE_WEB_ORIGIN", "http://localhost:5173")));
    }

    AuthCorsConfiguration(List<String> allowedOrigins) {
        if (allowedOrigins.isEmpty() || allowedOrigins.stream().anyMatch("*"::equals))
            throw new IllegalArgumentException("Credentialed CORS requires explicit origins");
        this.allowedOrigins = List.copyOf(allowedOrigins);
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/v1/**")
                .allowedOrigins(allowedOrigins.toArray(String[]::new))
                .allowedMethods("GET", "POST", "PATCH", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("Authorization", "Content-Type", "X-Correlation-Id")
                .allowCredentials(true)
                .maxAge(3600);
    }
}
