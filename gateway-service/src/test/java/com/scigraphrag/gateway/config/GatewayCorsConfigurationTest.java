package com.scigraphrag.gateway.config;

import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class GatewayCorsConfigurationTest {
    private final GatewayCorsConfiguration configuration = new GatewayCorsConfiguration();

    @Test
    void acceptsExactOriginsAndRejectsWildcardOrPathOrigins() {
        assertThatNoException()
                .isThrownBy(() -> configuration.gatewayCorsWebFilter("http://localhost:5173,https://app.example.org"));
        assertThatThrownBy(() -> configuration.gatewayCorsWebFilter("*"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> configuration.gatewayCorsWebFilter("https://app.example.org/path"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
