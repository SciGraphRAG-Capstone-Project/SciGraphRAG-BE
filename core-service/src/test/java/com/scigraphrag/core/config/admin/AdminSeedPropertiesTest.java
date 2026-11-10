package com.scigraphrag.core.config.admin;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class AdminSeedPropertiesTest {

    @Test
    void disabledSeedDoesNotRequireCredentials() {
        assertThatCode(() -> new AdminSeedProperties(false, null, null, null).validateEnabled())
                .doesNotThrowAnyException();
    }

    @Test
    void enabledSeedRequiresEmailPasswordAndDisplayName() {
        assertThatThrownBy(() -> new AdminSeedProperties(true, null, null, null).validateEnabled())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("EMAIL");
        assertThatThrownBy(
                        () ->
                                new AdminSeedProperties(
                                                true, "admin@example.test", "short", "Admin")
                                        .validateEnabled())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PASSWORD");
        assertThatThrownBy(
                        () ->
                                new AdminSeedProperties(
                                                true, "admin@example.test", "xxxxxxxxxxxx", " ")
                                        .validateEnabled())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DISPLAY_NAME");
    }
}
