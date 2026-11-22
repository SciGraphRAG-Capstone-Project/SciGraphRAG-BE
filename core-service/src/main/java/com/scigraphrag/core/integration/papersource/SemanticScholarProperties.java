package com.scigraphrag.core.integration.papersource;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "core.paper.semantic-scholar")
public record SemanticScholarProperties(@NotBlank String baseUrl, String apiKey) {}
