package com.scigraphrag.core.integration.ai.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("core.ai")
public record AiApiProperties(
        @NotBlank String baseUrl,
        @NotBlank String serviceToken,
        @Min(100) @Max(30_000) int connectTimeoutMillis,
        @Min(100) @Max(120_000) int readTimeoutMillis) {}
