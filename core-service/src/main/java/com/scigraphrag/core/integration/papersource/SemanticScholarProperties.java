package com.scigraphrag.core.integration.papersource;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "core.paper.semantic-scholar")
public record SemanticScholarProperties(
        @NotBlank String baseUrl, String apiKey, @NotNull Duration minRequestInterval) {
    public SemanticScholarProperties {
        if (minRequestInterval != null && minRequestInterval.compareTo(Duration.ofSeconds(1)) <= 0)
            throw new IllegalArgumentException("Semantic Scholar interval must exceed one second");
    }
}
