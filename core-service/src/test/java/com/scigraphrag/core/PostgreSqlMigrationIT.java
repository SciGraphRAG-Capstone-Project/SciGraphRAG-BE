package com.scigraphrag.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest
@ActiveProfiles("test")
class PostgreSqlMigrationIT {

    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:17.11-alpine3.24");

    @DynamicPropertySource
    static void registerDatasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    }

    @Autowired private JdbcTemplate jdbcTemplate;

    @Test
    void migratesFromZeroAndReconcilesImplementedAuthProjectMembershipSchema() {
        Integer activeTopicPointerCount =
                jdbcTemplate.queryForObject(
                        """
                        SELECT count(*)
                        FROM information_schema.columns
                        WHERE table_schema = 'public'
                          AND table_name = 'projects'
                          AND column_name = 'active_topic_profile_id'
                        """,
                        Integer.class);
        Integer canonicalPermissionCount =
                jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM permissions WHERE active = true", Integer.class);
        Boolean pendingEmailIndexIsUnique =
                jdbcTemplate.queryForObject(
                        """
                        SELECT indisunique
                        FROM pg_index
                        WHERE indexrelid = 'uq_project_invitations_pending_email'::regclass
                        """,
                        Boolean.class);
        Integer excludedLegacyTableCount =
                jdbcTemplate.queryForObject(
                        """
                        SELECT count(*)
                        FROM information_schema.tables
                        WHERE table_schema = 'public'
                          AND table_name IN (
                              'corpora', 'corpus_papers', 'corpus_snapshot_papers',
                              'corpus_snapshots', 'credit_ledger', 'credit_wallets',
                              'entitlement_features',
                              'graph_exports', 'paper_inclusion_decisions',
                              'paper_processing_versions', 'paper_validation_runs',
                              'payment_transactions', 'plan_features', 'plans',
                              'project_topic_profiles', 'review_tasks', 'subscriptions',
                              'usage_events', 'webhook_events'
                          )
                        """,
                        Integer.class);
        Set<String> currentCoreTables =
                new TreeSet<>(
                        jdbcTemplate.queryForList(
                                """
                                SELECT table_name
                                FROM information_schema.tables
                                WHERE table_schema = 'public'
                                  AND table_name <> 'flyway_schema_history'
                                ORDER BY table_name
                                """,
                                String.class));

        assertThat(activeTopicPointerCount).isZero();
        assertThat(canonicalPermissionCount).isEqualTo(22);
        assertThat(pendingEmailIndexIsUnique).isTrue();
        assertThat(excludedLegacyTableCount).isZero();
        assertThat(currentCoreTables)
                .containsExactlyInAnyOrder(
                        "ai_jobs",
                        "audit_events",
                        "admin_idempotency_records",
                        "auth_identities",
                        "auth_sessions",
                        "domain_entity_types",
                        "domain_relation_types",
                        "domain_ontology_releases",
                        "email_verification_otps",
                        "graph_build_status_history",
                        "graph_builds",
                        "curation_actions",
                        "inbox_events",
                        "llm_chat_messages",
                        "llm_chat_sessions",
                        "outbox_events",
                        "paper_ingestion_batch_items",
                        "paper_ingestion_batches",
                        "paper_ingestion_object_intents",
                        "paper_ingestion_runs",
                        "paper_processing_runs",
                        "paper_sources",
                        "papers",
                        "ownership_recovery_cases",
                        "permissions",
                        "project_invitations",
                        "project_member_permission_overrides",
                        "project_members",
                        "project_papers",
                        "project_ownership_transfers",
                        "project_role_permissions",
                        "projects",
                        "research_domains",
                        "research_findings",
                        "research_result_snapshots",
                        "users");
        Map<String, Object> flywayRow =
                jdbcTemplate.queryForMap(
                        "SELECT version, success FROM flyway_schema_history WHERE success = true ORDER BY installed_rank DESC LIMIT 1");
        assertThat(flywayRow.get("version")).isEqualTo("202612011500");
        assertThat(flywayRow.get("success")).isEqualTo(true);
    }

    @Test
    void seedsExactMemPerm01CatalogAndRoleDefaults() {
        Map<String, PermissionPolicy> catalog = new HashMap<>();
        jdbcTemplate.query(
                """
                SELECT code, protected_permission, customizable
                FROM permissions
                WHERE active = true
                ORDER BY code
                """,
                (RowCallbackHandler)
                        resultSet ->
                                catalog.put(
                                        resultSet.getString("code"),
                                        new PermissionPolicy(
                                                resultSet.getBoolean("protected_permission"),
                                                resultSet.getBoolean("customizable"))));

        PermissionPolicy protectedPolicy = new PermissionPolicy(true, false);
        PermissionPolicy customizablePolicy = new PermissionPolicy(false, true);
        assertThat(catalog)
                .containsExactlyInAnyOrderEntriesOf(
                        Map.ofEntries(
                                Map.entry("PROJECT_VIEW", protectedPolicy),
                                Map.entry("PROJECT_METADATA_EDIT", customizablePolicy),
                                Map.entry("PROJECT_LIFECYCLE_MANAGE", protectedPolicy),
                                Map.entry("MEMBER_MANAGE", protectedPolicy),
                                Map.entry("OWNERSHIP_TRANSFER", protectedPolicy),
                                Map.entry("PAPER_SEARCH", customizablePolicy),
                                Map.entry("PAPER_INGEST", customizablePolicy),
                                Map.entry("PAPER_REPROCESS", customizablePolicy),
                                Map.entry("PAPER_INGEST_CANCEL", customizablePolicy),
                                Map.entry("PAPER_UNLINK", protectedPolicy),
                                Map.entry("PAPER_CONTENT_VIEW", customizablePolicy),
                                Map.entry("PAPER_CONTENT_DOWNLOAD", protectedPolicy),
                                Map.entry("GRAPH_BUILD_INITIATE", protectedPolicy),
                                Map.entry("GRAPH_VIEW", customizablePolicy),
                                Map.entry("GRAPH_EVIDENCE_VIEW", customizablePolicy),
                                Map.entry("GRAPH_QA", customizablePolicy),
                                Map.entry("GRAPH_HIDDEN_PATH_DISCOVER", customizablePolicy),
                                Map.entry("GRAPH_REVIEW", customizablePolicy),
                                Map.entry("GRAPH_CURATION_REQUEST", customizablePolicy),
                                Map.entry("GRAPH_CURATE", customizablePolicy),
                                Map.entry("FINDING_VIEW", customizablePolicy),
                                Map.entry("FINDING_MANAGE", customizablePolicy)));

        assertThat(catalog.keySet())
                .containsExactlyInAnyOrder(
                        java.util.Arrays.stream(ProjectPermissionCode.values())
                                .map(ProjectPermissionCode::code)
                                .toArray(String[]::new));

        Map<String, Set<String>> allowedByRole = new HashMap<>();
        jdbcTemplate.query(
                """
                SELECT role, p.code
                FROM project_role_permissions rp
                JOIN permissions p ON p.id = rp.permission_id
                WHERE rp.effect = 'ALLOW' AND p.active = true
                ORDER BY role, p.code
                """,
                (RowCallbackHandler)
                        resultSet ->
                                allowedByRole
                                        .computeIfAbsent(
                                                resultSet.getString("role"),
                                                ignored -> new java.util.HashSet<>())
                                        .add(resultSet.getString("code")));

        assertThat(allowedByRole.get("OWNER"))
                .containsExactlyInAnyOrderElementsOf(catalog.keySet());
        assertThat(allowedByRole.get("RESEARCHER"))
                .containsExactlyInAnyOrder(
                        "PROJECT_VIEW",
                        "PAPER_SEARCH",
                        "PAPER_INGEST",
                        "PAPER_REPROCESS",
                        "PAPER_INGEST_CANCEL",
                        "PAPER_CONTENT_VIEW",
                        "PAPER_CONTENT_DOWNLOAD",
                        "GRAPH_VIEW",
                        "GRAPH_EVIDENCE_VIEW",
                        "GRAPH_QA",
                        "GRAPH_HIDDEN_PATH_DISCOVER",
                        "GRAPH_REVIEW",
                        "GRAPH_CURATION_REQUEST",
                        "FINDING_VIEW",
                        "FINDING_MANAGE");
        assertThat(allowedByRole.get("CURATOR"))
                .containsExactlyInAnyOrder(
                        "PROJECT_VIEW",
                        "PAPER_CONTENT_VIEW",
                        "PAPER_CONTENT_DOWNLOAD",
                        "GRAPH_VIEW",
                        "GRAPH_EVIDENCE_VIEW",
                        "GRAPH_REVIEW",
                        "GRAPH_CURATION_REQUEST",
                        "GRAPH_CURATE",
                        "FINDING_VIEW");
        assertThat(
                        jdbcTemplate.queryForObject(
                                "SELECT count(*) FROM project_role_permissions", Integer.class))
                .isEqualTo(66);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestSupportConfiguration {

        @Bean
        JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }
    }

    private record PermissionPolicy(boolean protectedPermission, boolean customizable) {}
}
