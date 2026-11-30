package com.scigraphrag.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class PostgreSqlUpgradeMigrationIT {

    private static final String LEGACY_VERSION = "202610220115";
    private static final String LATEST_VERSION = "202611301000";
    private static final String SCHEMA = "core_upgrade";

    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:17.11-alpine3.24");

    private static JdbcTemplate jdbcTemplate;
    private static Flyway flyway;

    @BeforeAll
    static void prepareLegacySchema() {
        DataSource adminDataSource = dataSource(POSTGRES.getJdbcUrl());
        new JdbcTemplate(adminDataSource).execute("CREATE SCHEMA " + SCHEMA);

        String separator = POSTGRES.getJdbcUrl().contains("?") ? "&" : "?";
        DataSource schemaDataSource =
                dataSource(POSTGRES.getJdbcUrl() + separator + "currentSchema=" + SCHEMA);
        jdbcTemplate = new JdbcTemplate(schemaDataSource);

        flyway =
                Flyway.configure()
                        .dataSource(schemaDataSource)
                        .defaultSchema(SCHEMA)
                        .schemas(SCHEMA)
                        .target(MigrationVersion.fromVersion(LEGACY_VERSION))
                        .load();
        flyway.migrate();
        seedLegacyData();

        flyway =
                Flyway.configure()
                        .dataSource(schemaDataSource)
                        .defaultSchema(SCHEMA)
                        .schemas(SCHEMA)
                        .load();
        flyway.migrate();
    }

    @Test
    void upgradesLegacySchemaAndRemovesExcludedLegacyTables() {
        assertThat(
                        jdbcTemplate.queryForObject(
                                "SELECT status FROM users WHERE normalized_email = 'locked@example.test'",
                                String.class))
                .isEqualTo("SUSPENDED");
        assertThat(
                        jdbcTemplate.queryForObject(
                                "SELECT status FROM users WHERE normalized_email = 'disabled@example.test'",
                                String.class))
                .isEqualTo("SUSPENDED");

        Map<String, Object> project =
                jdbcTemplate.queryForMap(
                        "SELECT status, research_domain_id FROM projects WHERE id = ?",
                        UUID.fromString("30000000-0000-0000-0000-000000000001"));
        assertThat(project.get("status")).isEqualTo("ACTIVE");
        assertThat(project.get("research_domain_id").toString())
                .isEqualTo("20000000-0000-0000-0000-000000000001");

        assertThat(tableExists("project_topic_profiles")).isFalse();
        assertThat(tableExists("plans")).isFalse();
        assertThat(columnExists("projects", "active_topic_profile_id")).isFalse();
        assertThat(tableExists("project_ownership_transfers")).isTrue();
        assertThat(tableExists("ownership_recovery_cases")).isTrue();
        assertThat(tableExists("domain_entity_types")).isTrue();
        assertThat(tableExists("domain_relation_types")).isTrue();
        assertThat(tableExists("domain_ontology_releases")).isTrue();
        assertThat(tableExists("admin_idempotency_records")).isTrue();
        assertThat(tableExists("papers")).isTrue();
        assertThat(tableExists("paper_sources")).isTrue();
        assertThat(tableExists("project_papers")).isTrue();
        assertThat(tableExists("paper_ingestion_runs")).isTrue();
        assertThat(
                        jdbcTemplate.queryForList(
                                "SELECT status FROM project_invitations ORDER BY status",
                                String.class))
                .containsExactly("DECLINED", "REVOKED");

        Map<String, Object> latest =
                jdbcTemplate.queryForMap(
                        "SELECT version, success FROM flyway_schema_history WHERE success = true ORDER BY installed_rank DESC LIMIT 1");
        assertThat(latest.get("version")).isEqualTo(LATEST_VERSION);
        assertThat(latest.get("success")).isEqualTo(true);
    }

    private static void seedLegacyData() {
        jdbcTemplate.update(
                """
                INSERT INTO users (id, normalized_email, display_name, system_role, status, created_at, updated_at)
                VALUES
                  ('10000000-0000-0000-0000-000000000001', 'locked@example.test', 'Locked', 'RESEARCHER', 'LOCKED', now(), now()),
                  ('10000000-0000-0000-0000-000000000002', 'disabled@example.test', 'Disabled', 'RESEARCHER', 'DISABLED', now(), now()),
                  ('10000000-0000-0000-0000-000000000003', 'active@example.test', 'Active', 'RESEARCHER', 'ACTIVE', now(), now())
                """);
        jdbcTemplate.update(
                """
                INSERT INTO research_domains (id, code, name, status, created_at, updated_at)
                VALUES ('20000000-0000-0000-0000-000000000001', 'legacy-domain', 'Legacy Domain', 'ACTIVE', now(), now())
                """);
        jdbcTemplate.update(
                """
                INSERT INTO projects (id, name, status, created_by_user_id, created_at, updated_at)
                VALUES ('30000000-0000-0000-0000-000000000001', 'Legacy Project', 'ACTIVE',
                        '10000000-0000-0000-0000-000000000003', now(), now())
                """);
        jdbcTemplate.update(
                """
                INSERT INTO project_topic_profiles
                    (id, project_id, version_number, research_domain_id, domain_path_snapshot_json,
                     topic_name, scope_description, inclusion_criteria, exclusion_criteria,
                     keywords_json, content_hash, status, created_at)
                VALUES
                    ('40000000-0000-0000-0000-000000000001',
                     '30000000-0000-0000-0000-000000000001', 1,
                     '20000000-0000-0000-0000-000000000001', '{}'::jsonb,
                     'Legacy Topic', 'Legacy scope', 'Legacy inclusion', 'Legacy exclusion',
                     '[]'::jsonb, 'legacy-content-hash', 'ACTIVE', now())
                """);
        jdbcTemplate.update(
                """
                UPDATE projects
                SET active_topic_profile_id = '40000000-0000-0000-0000-000000000001'
                WHERE id = '30000000-0000-0000-0000-000000000001'
                """);
        jdbcTemplate.update(
                """
                INSERT INTO project_invitations
                    (id, project_id, invitee_user_id, invitee_email_snapshot, role,
                     invitation_token_hash, status, expires_at, created_at)
                VALUES
                    ('50000000-0000-0000-0000-000000000001',
                     '30000000-0000-0000-0000-000000000001',
                     '10000000-0000-0000-0000-000000000001', 'locked@example.test', 'RESEARCHER',
                     'legacy-rejected-token', 'REJECTED', now() + interval '1 day', now()),
                    ('50000000-0000-0000-0000-000000000002',
                     '30000000-0000-0000-0000-000000000001',
                     '10000000-0000-0000-0000-000000000002', 'disabled@example.test', 'CURATOR',
                     'legacy-withdrawn-token', 'WITHDRAWN', now() + interval '2 days', now())
                """);
    }

    private static boolean tableExists(String tableName) {
        return Boolean.TRUE.equals(
                jdbcTemplate.queryForObject(
                        "SELECT to_regclass(?) IS NOT NULL",
                        Boolean.class,
                        SCHEMA + "." + tableName));
    }

    private static boolean columnExists(String tableName, String columnName) {
        return Boolean.TRUE.equals(
                jdbcTemplate.queryForObject(
                        """
                        SELECT EXISTS (
                            SELECT 1 FROM information_schema.columns
                            WHERE table_schema = ? AND table_name = ? AND column_name = ?
                        )
                        """,
                        Boolean.class,
                        SCHEMA,
                        tableName,
                        columnName));
    }

    private static DataSource dataSource(String url) {
        return new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword());
    }
}
