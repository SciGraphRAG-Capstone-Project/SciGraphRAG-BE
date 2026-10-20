package com.scigraphrag.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Statement;
import java.time.OffsetDateTime;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest
@ActiveProfiles("test")
class PostgreSqlConstraintIT {

    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:17.11-alpine3.24");

    @DynamicPropertySource
    static void registerDatasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanBusinessRows() {
        jdbcTemplate.execute("TRUNCATE audit_events, project_members, projects, users CASCADE");
    }

    @Test
    void enforcesForeignKeyAndExactlyOneActiveOwner() {
        UUID missingUser = UUID.randomUUID();
        assertThatThrownBy(
                        () ->
                                jdbcTemplate.update(
                                        "INSERT INTO projects (id, name, status, created_by_user_id, created_at, updated_at) VALUES (?, ?, 'ACTIVE', ?, ?, ?)",
                                        UUID.randomUUID(),
                                        "invalid",
                                        missingUser,
                                        OffsetDateTime.now(),
                                        OffsetDateTime.now()))
                .isInstanceOf(DataAccessException.class);

        UUID userId = insertUser();
        UUID projectId = insertProject(userId);
        insertMember(projectId, userId, "OWNER", "ACTIVE");
        UUID secondUserId = insertUser();
        assertThatThrownBy(() -> insertMember(projectId, secondUserId, "OWNER", "ACTIVE"))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void enforcesPrimaryUniqueCheckAndPartialUniqueConstraints() {
        UUID userId = insertUser();
        OffsetDateTime now = OffsetDateTime.now();
        assertThatThrownBy(
                        () ->
                                jdbcTemplate.update(
                                        "INSERT INTO users (id, normalized_email, display_name, system_role, status, created_at, updated_at) VALUES (?, ?, 'Duplicate PK', 'RESEARCHER', 'ACTIVE', ?, ?)",
                                        userId,
                                        UUID.randomUUID() + "@example.test",
                                        now,
                                        now))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(
                        () ->
                                jdbcTemplate.update(
                                        "INSERT INTO users (id, normalized_email, display_name, system_role, status, created_at, updated_at) SELECT ?, normalized_email, 'Duplicate email', 'RESEARCHER', 'ACTIVE', ?, ? FROM users WHERE id = ?",
                                        UUID.randomUUID(),
                                        now,
                                        now,
                                        userId))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(
                        () ->
                                jdbcTemplate.update(
                                        "UPDATE users SET token_version = -1 WHERE id = ?", userId))
                .isInstanceOf(DataAccessException.class);

        UUID projectId = insertProject(userId);
        UUID invitee = insertUser();
        insertInvitation(projectId, invitee, "PENDING");
        assertThatThrownBy(() -> insertInvitation(projectId, invitee, "PENDING"))
                .isInstanceOf(DataAccessException.class);
        insertInvitation(projectId, invitee, "EXPIRED");
    }

    @Test
    void enforcesReadyActiveBuildAndImmutableHistory() {
        UUID projectId = UUID.randomUUID();
        UUID firstBuild = UUID.randomUUID();
        UUID secondBuild = UUID.randomUUID();
        insertWithoutForeignKeyChecks(
                "INSERT INTO graph_builds (id, project_id, corpus_snapshot_id, topic_profile_id, ai_job_id, build_number, schema_version, configuration_id, manifest_object_key, manifest_hash, status, active, created_at) VALUES ('"
                        + firstBuild
                        + "', '"
                        + projectId
                        + "', gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), 1, 1, 'test', 'manifest', 'hash', 'READY', false, now())",
                "INSERT INTO graph_builds (id, project_id, corpus_snapshot_id, topic_profile_id, ai_job_id, build_number, schema_version, configuration_id, manifest_object_key, manifest_hash, status, active, created_at) VALUES ('"
                        + secondBuild
                        + "', '"
                        + projectId
                        + "', gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), 2, 1, 'test', 'manifest', 'hash', 'READY', false, now())");
        assertThat(
                        jdbcTemplate.update(
                                "UPDATE graph_builds SET active = true WHERE id = ?", firstBuild))
                .isEqualTo(1);
        assertThatThrownBy(
                        () ->
                                jdbcTemplate.update(
                                        "UPDATE graph_builds SET status = 'RUNNING' WHERE id = ?",
                                        firstBuild))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(
                        () ->
                                jdbcTemplate.update(
                                        "UPDATE graph_builds SET active = true WHERE id = ?",
                                        secondBuild))
                .isInstanceOf(DataAccessException.class);

        UUID profileId = UUID.randomUUID();
        UUID snapshotId = UUID.randomUUID();
        UUID ledgerId = UUID.randomUUID();
        UUID curationId = UUID.randomUUID();
        insertWithoutForeignKeyChecks(
                "INSERT INTO project_topic_profiles (id, project_id, version_number, research_domain_id, domain_path_snapshot_json, topic_name, scope_description, inclusion_criteria, exclusion_criteria, keywords_json, content_hash, status, created_at) VALUES ('"
                        + profileId
                        + "', gen_random_uuid(), 1, gen_random_uuid(), '{}', 'Topic', 'Scope', 'Include', 'Exclude', '[]', 'hash', 'ACTIVE', now())",
                "INSERT INTO corpus_snapshots (id, project_id, corpus_id, topic_profile_id, snapshot_number, content_hash, created_by_member_id, created_at) VALUES ('"
                        + snapshotId
                        + "', gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), 1, 'hash', gen_random_uuid(), now())",
                "INSERT INTO credit_ledger (id, wallet_id, entry_type, amount, available_after, reserved_after, idempotency_key, created_at) VALUES ('"
                        + ledgerId
                        + "', gen_random_uuid(), 'GRANT', 1, 1, 0, 'ledger-key', now())",
                "INSERT INTO curation_actions (id, review_task_id, actor_member_id, action, proposed_value_json, reason, idempotency_key, status, created_at) VALUES ('"
                        + curationId
                        + "', gen_random_uuid(), gen_random_uuid(), 'ACCEPT', '{}', 'reason', 'curation-key', 'RECORDED', now())");

        assertImmutableUpdate("project_topic_profiles", "topic_name = 'Mutated'", profileId);
        assertImmutableUpdate("corpus_snapshots", "content_hash = 'mutated'", snapshotId);
        assertImmutableUpdate("credit_ledger", "amount = 2", ledgerId);
        assertImmutableUpdate("curation_actions", "reason = 'mutated'", curationId);
        assertThat(
                        jdbcTemplate.update(
                                "UPDATE curation_actions SET status = 'APPLYING' WHERE id = ?",
                                curationId))
                .isEqualTo(1);
    }

    @Test
    void immutableAuditEventRejectsUpdateAndDelete() {
        UUID eventId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO audit_events (id, action, created_at) VALUES (?, 'TEST', ?)",
                eventId,
                OffsetDateTime.now());

        assertThatThrownBy(
                        () ->
                                jdbcTemplate.update(
                                        "UPDATE audit_events SET action = 'MUTATED' WHERE id = ?",
                                        eventId))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(
                        () -> jdbcTemplate.update("DELETE FROM audit_events WHERE id = ?", eventId))
                .isInstanceOf(DataAccessException.class);
    }

    private UUID insertUser() {
        UUID id = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now();
        jdbcTemplate.update(
                "INSERT INTO users (id, normalized_email, display_name, system_role, status, created_at, updated_at) VALUES (?, ?, 'Test', 'RESEARCHER', 'ACTIVE', ?, ?)",
                id,
                id + "@example.test",
                now,
                now);
        return id;
    }

    private UUID insertProject(UUID userId) {
        UUID id = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now();
        jdbcTemplate.update(
                "INSERT INTO projects (id, name, status, created_by_user_id, created_at, updated_at) VALUES (?, 'Project', 'ACTIVE', ?, ?, ?)",
                id,
                userId,
                now,
                now);
        return id;
    }

    private void insertMember(UUID projectId, UUID userId, String role, String status) {
        jdbcTemplate.update(
                "INSERT INTO project_members (id, project_id, user_id, role, status, joined_at) VALUES (?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(),
                projectId,
                userId,
                role,
                status,
                OffsetDateTime.now());
    }

    private void insertInvitation(UUID projectId, UUID invitee, String status) {
        OffsetDateTime now = OffsetDateTime.now();
        jdbcTemplate.update(
                "INSERT INTO project_invitations (id, project_id, invitee_user_id, invitee_email_snapshot, role, invitation_token_hash, status, expires_at, created_at) VALUES (?, ?, ?, ?, 'RESEARCHER', ?, ?, ?, ?)",
                UUID.randomUUID(),
                projectId,
                invitee,
                invitee + "@example.test",
                UUID.randomUUID().toString(),
                status,
                now.plusHours(1),
                now);
    }

    private void assertImmutableUpdate(String table, String assignment, UUID id) {
        assertThatThrownBy(
                        () ->
                                jdbcTemplate.update(
                                        "UPDATE " + table + " SET " + assignment + " WHERE id = ?",
                                        id))
                .isInstanceOf(DataAccessException.class);
    }

    private void insertWithoutForeignKeyChecks(String... statements) {
        jdbcTemplate.execute(
                (ConnectionCallback<Void>)
                        connection -> {
                            try (Statement statement = connection.createStatement()) {
                                statement.execute("SET session_replication_role = replica");
                                try {
                                    for (String sql : statements) statement.executeUpdate(sql);
                                } finally {
                                    statement.execute("SET session_replication_role = origin");
                                }
                            }
                            return null;
                        });
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestSupportConfiguration {
        @Bean
        JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }
    }
}
