package com.scigraphrag.core.config.graph;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("core.graph.research")
public record GraphResearchProperties(
        @NotNull Duration resultRetention,
        @NotNull @Min(2) @Max(12) Integer hiddenMaxHops,
        @NotNull @Min(1) @Max(100) Integer hiddenMaxPaths,
        @NotNull @Min(1) @Max(100) Integer hiddenOverviewMaxPaths) {}
