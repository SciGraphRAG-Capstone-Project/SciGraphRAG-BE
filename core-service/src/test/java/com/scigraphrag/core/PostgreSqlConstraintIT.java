package com.scigraphrag.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
    void enforcesIdentityAndSinglePendingInvitationConstraints() {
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

        assertThat(
                        jdbcTemplate.queryForObject(
                                "SELECT count(*) FROM project_invitations WHERE project_id = ? AND status = 'PENDING'",
                                Integer.class,
                                projectId))
                .isEqualTo(1);
    }

    @Test
    void enforcesSinglePendingTransferProjectScopeAndTwoAdministratorRecovery() {
        UUID ownerUserId = insertUser();
        UUID targetUserId = insertUser();
        UUID projectId = insertProject(ownerUserId);
        UUID ownerMemberId = insertMember(projectId, ownerUserId, "OWNER", "ACTIVE");
        UUID targetMemberId = insertMember(projectId, targetUserId, "RESEARCHER", "ACTIVE");
        OffsetDateTime now = OffsetDateTime.now();

        jdbcTemplate.update(
                "INSERT INTO project_ownership_transfers (id, project_id, current_owner_member_id, target_member_id, status, created_at) VALUES (?, ?, ?, ?, 'PENDING_ACCEPTANCE', ?)",
                UUID.randomUUID(),
                projectId,
                ownerMemberId,
                targetMemberId,
                now);
        assertThatThrownBy(
                        () ->
                                jdbcTemplate.update(
                                        "INSERT INTO project_ownership_transfers (id, project_id, current_owner_member_id, target_member_id, status, created_at) VALUES (?, ?, ?, ?, 'PENDING_ACCEPTANCE', ?)",
                                        UUID.randomUUID(),
                                        projectId,
                                        ownerMemberId,
                                        targetMemberId,
                                        now))
                .isInstanceOf(DataAccessException.class);

        UUID otherProjectId = insertProject(ownerUserId);
        assertThatThrownBy(
                        () ->
                                jdbcTemplate.update(
                                        "INSERT INTO project_ownership_transfers (id, project_id, current_owner_member_id, target_member_id, status, created_at) VALUES (?, ?, ?, ?, 'ACCEPTED', ?, ?)",
                                        UUID.randomUUID(),
                                        otherProjectId,
                                        ownerMemberId,
                                        targetMemberId,
                                        now,
                                        now))
                .isInstanceOf(DataAccessException.class);

        UUID approvingAdminId = insertUser();
        UUID recoveryCaseId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO ownership_recovery_cases (id, project_id, unavailable_owner_member_id, requested_by_member_id, evidence_reference, status, approved_by_admin_user_id, created_at, expires_at, approved_at) VALUES (?, ?, ?, ?, 'ticket/123', 'APPROVED', ?, ?, ?, ?)",
                recoveryCaseId,
                projectId,
                ownerMemberId,
                targetMemberId,
                approvingAdminId,
                now,
                now.plusDays(7),
                now);
        assertThatThrownBy(
                        () ->
                                jdbcTemplate.update(
                                        "UPDATE ownership_recovery_cases SET status = 'APPLIED', applied_by_admin_user_id = ?, applied_at = ? WHERE id = ?",
                                        approvingAdminId,
                                        now,
                                        recoveryCaseId))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void enforcesProjectDomainLockArchivedReadOnlyAndRecycleWindow() {
        UUID userId = insertUser();
        UUID projectId = UUID.randomUUID();
        UUID firstDomainId = insertDomain();
        UUID secondDomainId = insertDomain();
        OffsetDateTime now = OffsetDateTime.now();
        jdbcTemplate.update(
                "INSERT INTO projects (id, name, status, created_by_user_id, created_at, updated_at) VALUES (?, 'Draft', 'DRAFT', ?, ?, ?)",
                projectId,
                userId,
                now,
                now);

        assertThat(
                        jdbcTemplate.update(
                                "UPDATE projects SET research_domain_id = ? WHERE id = ?",
                                firstDomainId,
                                projectId))
                .isEqualTo(1);
        jdbcTemplate.update("UPDATE projects SET status = 'ACTIVE' WHERE id = ?", projectId);
        assertThatThrownBy(
                        () ->
                                jdbcTemplate.update(
                                        "UPDATE projects SET research_domain_id = ? WHERE id = ?",
                                        secondDomainId,
                                        projectId))
                .isInstanceOf(DataAccessException.class);

        jdbcTemplate.update("UPDATE projects SET status = 'ARCHIVED' WHERE id = ?", projectId);
        assertThatThrownBy(
                        () ->
                                jdbcTemplate.update(
                                        "UPDATE projects SET name = 'Mutated' WHERE id = ?",
                                        projectId))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(
                        () ->
                                jdbcTemplate.update(
                                        "UPDATE projects SET status = 'RECYCLE_BIN', deleted_at = ?, purge_after = ?, pre_delete_status = 'ARCHIVED' WHERE id = ?",
                                        now,
                                        now.plusDays(29),
                                        projectId))
                .isInstanceOf(DataAccessException.class);
        assertThat(
                        jdbcTemplate.update(
                                "UPDATE projects SET status = 'RECYCLE_BIN', deleted_at = ?, purge_after = ?, pre_delete_status = 'ARCHIVED' WHERE id = ?",
                                now,
                                now.plusDays(30),
                                projectId))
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

    @Test
    void paperIdentityAndIngestionRunEnforceProjectScope() {
        UUID userId = insertUser();
        UUID projectId = insertProject(userId);
        UUID memberId = insertMember(projectId, userId, "OWNER", "ACTIVE");
        UUID otherUserId = insertUser();
        UUID otherProjectId = insertProject(otherUserId);
        UUID otherMemberId = insertMember(otherProjectId, otherUserId, "OWNER", "ACTIVE");
        String hash = "a".repeat(64);

        assertThatThrownBy(() -> insertPaper(projectId, " ", hash, "10.1000/example"))
                .isInstanceOf(DataAccessException.class);
        insertPaper(projectId, "Canonical title", hash, "10.1000/example");
        assertThatThrownBy(
                        () ->
                                insertPaper(
                                        projectId,
                                        "Another title",
                                        "b".repeat(64),
                                        "10.1000/example"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(
                        () ->
                                jdbcTemplate.update(
                                        "INSERT INTO paper_ingestion_runs (id, project_id, requested_by_member_id, method, source_reference, idempotency_key, request_hash, status, created_at, updated_at) VALUES (?, ?, ?, 'UPLOAD_PDF', 'upload', ?, ?, 'STAGED', now(), now())",
                                        UUID.randomUUID(),
                                        projectId,
                                        otherMemberId,
                                        UUID.randomUUID().toString(),
                                        "a".repeat(64)))
                .isInstanceOf(DataAccessException.class);
        jdbcTemplate.update(
                "INSERT INTO paper_ingestion_runs (id, project_id, requested_by_member_id, method, source_reference, idempotency_key, request_hash, status, created_at, updated_at) VALUES (?, ?, ?, 'UPLOAD_PDF', 'upload', ?, ?, 'STAGED', now(), now())",
                UUID.randomUUID(),
                projectId,
                memberId,
                UUID.randomUUID().toString(),
                "a".repeat(64));
    }

    private void insertPaper(UUID projectId, String title, String hash, String doi) {
        jdbcTemplate.update(
                "INSERT INTO papers (id, project_id, canonical_title, content_sha256, normalized_doi, created_at) VALUES (?, ?, ?, ?, ?, now())",
                UUID.randomUUID(),
                projectId,
                title,
                hash,
                doi);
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
        UUID domainId = insertDomain();
        OffsetDateTime now = OffsetDateTime.now();
        jdbcTemplate.update(
                "INSERT INTO projects (id, name, research_domain_id, status, created_by_user_id, created_at, updated_at) VALUES (?, 'Project', ?, 'ACTIVE', ?, ?, ?)",
                id,
                domainId,
                userId,
                now,
                now);
        return id;
    }

    private UUID insertDomain() {
        UUID id = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now();
        jdbcTemplate.update(
                "INSERT INTO research_domains (id, code, name, status, created_at, updated_at) VALUES (?, ?, 'Domain', 'ACTIVE', ?, ?)",
                id,
                "domain-" + id,
                now,
                now);
        return id;
    }

    private UUID insertMember(UUID projectId, UUID userId, String role, String status) {
        UUID memberId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO project_members (id, project_id, user_id, role, status, joined_at) VALUES (?, ?, ?, ?, ?, ?)",
                memberId,
                projectId,
                userId,
                role,
                status,
                OffsetDateTime.now());
        return memberId;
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
                now.plusDays(7),
                now);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestSupportConfiguration {
        @Bean
        JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }
    }
}
