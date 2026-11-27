package com.scigraphrag.core.config.paper;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "core.paper.processing")
public record PaperProcessingProperties(
        @NotBlank String configurationId,
        @Min(1) long maxFileSizeBytes,
        @Min(1) int maxPages,
        @Min(1) double timeoutSeconds,
        @Min(1) int chunkMaxCharacters,
        @NotBlank @Size(max = 35) String sourceLanguage) {}
