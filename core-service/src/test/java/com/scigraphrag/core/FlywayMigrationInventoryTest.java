package com.scigraphrag.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class FlywayMigrationInventoryTest {

    private static final Set<String> EXPECTED_TABLES =
            Set.of(
                    "users",
                    "auth_identities",
                    "auth_sessions",
                    "email_verification_otps",
                    "project_invitations",
                    "project_members",
                    "permissions",
                    "project_role_permissions",
                    "project_member_permission_overrides",
                    "research_domains",
                    "projects",
                    "project_topic_profiles",
                    "corpora",
                    "papers",
                    "corpus_papers",
                    "paper_validation_runs",
                    "paper_inclusion_decisions",
                    "paper_processing_versions",
                    "corpus_snapshots",
                    "corpus_snapshot_papers",
                    "ai_jobs",
                    "graph_builds",
                    "graph_exports",
                    "review_tasks",
                    "curation_actions",
                    "audit_events",
                    "entitlement_features",
                    "plans",
                    "plan_features",
                    "subscriptions",
                    "payment_transactions",
                    "webhook_events",
                    "credit_wallets",
                    "credit_ledger",
                    "usage_events",
                    "outbox_events",
                    "inbox_events");

    @Test
    void migrationContainsExactlyTheApprovedThirtySevenBusinessTables() throws IOException {
        Path migration =
                Path.of(
                        "src/main/resources/db/migration/V202610181900__create_core_relational_baseline.sql");
        String sql = Files.readString(migration, StandardCharsets.UTF_8);
        Matcher matcher = Pattern.compile("(?m)^CREATE TABLE ([a-z_]+) \\(").matcher(sql);
        Set<String> actualTables = new LinkedHashSet<>();
        while (matcher.find()) {
            actualTables.add(matcher.group(1));
        }

        assertThat(actualTables).containsExactlyInAnyOrderElementsOf(EXPECTED_TABLES);
        assertThat(actualTables).hasSize(37);
        assertThat(sql).contains("CREATE UNIQUE INDEX uq_project_members_active_owner");
        assertThat(sql).contains("CREATE UNIQUE INDEX uq_graph_builds_active_project");
        assertThat(sql).contains("CREATE OR REPLACE FUNCTION prevent_immutable_row_mutation");
    }
}
