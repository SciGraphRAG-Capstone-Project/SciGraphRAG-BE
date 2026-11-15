package com.scigraphrag.core.config.workflow;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class WorkflowSeedPropertiesTest {
    @Test
    void disabledSeedDoesNotRequireCredentials() {
        assertThatCode(
                        () ->
                                new WorkflowSeedProperties(
                                                false, null, null, null, null, null, null, null,
                                                null, null)
                                        .validateEnabled())
                .doesNotThrowAnyException();
    }

    @Test
    void enabledSeedRequiresAllDistinctAccounts() {
        WorkflowSeedProperties valid =
                new WorkflowSeedProperties(
                        true,
                        "owner@example.test",
                        "owner-password",
                        "Owner",
                        "researcher@example.test",
                        "researcher-password",
                        "Researcher",
                        "curator@example.test",
                        "curator-password",
                        "Curator");
        assertThatCode(valid::validateEnabled).doesNotThrowAnyException();

        assertThatThrownBy(
                        () ->
                                new WorkflowSeedProperties(
                                                true,
                                                "owner@example.test",
                                                "owner-password",
                                                "Owner",
                                                "owner@example.test",
                                                "researcher-password",
                                                "Researcher",
                                                "curator@example.test",
                                                "curator-password",
                                                "Curator")
                                        .validateEnabled())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("unique");
    }

    @Test
    void enabledSeedRejectsMissingEmailShortPasswordAndBlankDisplayName() {
        assertThatThrownBy(
                        () ->
                                new WorkflowSeedProperties(
                                                true,
                                                null,
                                                "owner-password",
                                                "Owner",
                                                "researcher@example.test",
                                                "researcher-password",
                                                "Researcher",
                                                "curator@example.test",
                                                "curator-password",
                                                "Curator")
                                        .validateEnabled())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("EMAIL");
        assertThatThrownBy(
                        () ->
                                new WorkflowSeedProperties(
                                                true,
                                                "owner@example.test",
                                                "short",
                                                "Owner",
                                                "researcher@example.test",
                                                "researcher-password",
                                                "Researcher",
                                                "curator@example.test",
                                                "curator-password",
                                                "Curator")
                                        .validateEnabled())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PASSWORD");
        assertThatThrownBy(
                        () ->
                                new WorkflowSeedProperties(
                                                true,
                                                "owner@example.test",
                                                "owner-password",
                                                " ",
                                                "researcher@example.test",
                                                "researcher-password",
                                                "Researcher",
                                                "curator@example.test",
                                                "curator-password",
                                                "Curator")
                                        .validateEnabled())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DISPLAY_NAME");
    }
}
