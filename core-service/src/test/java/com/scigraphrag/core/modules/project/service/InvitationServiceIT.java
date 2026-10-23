package com.scigraphrag.core.modules.project.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.authorization.enums.PermissionEffect;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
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
class InvitationServiceIT {
    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:17.11-alpine3.24");

    @DynamicPropertySource
    static void registerDatasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired private InvitationService service;
    @Autowired private MemberService memberService;
    @Autowired private JdbcTemplate jdbc;
    private UUID ownerUserId;
    private UUID inviteeUserId;
    private UUID otherUserId;
    private UUID projectId;
    private UUID ownerMemberId;

    @BeforeEach
    void setUp() {
        jdbc.execute(
                "TRUNCATE outbox_events, audit_events, project_member_permission_overrides, project_role_permissions, permissions, project_members, project_invitations, project_topic_profiles, projects, research_domains, users CASCADE");
        ownerUserId = UUID.randomUUID();
        inviteeUserId = UUID.randomUUID();
        otherUserId = UUID.randomUUID();
        projectId = UUID.randomUUID();
        ownerMemberId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now();
        insertUser(ownerUserId, "owner@gmail.com", now);
        insertUser(inviteeUserId, "invitee@gmail.com", now);
        insertUser(otherUserId, "other@gmail.com", now);
        jdbc.update(
                "INSERT INTO projects (id, name, status, created_by_user_id, created_at, updated_at) VALUES (?, 'Project', 'ACTIVE', ?, ?, ?)",
                projectId,
                ownerUserId,
                now,
                now);
        jdbc.update(
                "INSERT INTO project_members (id, project_id, user_id, role, status, joined_at) VALUES (?, ?, ?, 'OWNER', 'ACTIVE', ?)",
                ownerMemberId,
                projectId,
                ownerUserId,
                now);
        UUID permissionId = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO permissions (id, code, name, resource_scope, active, created_at) VALUES (?, 'PAPER_VIEW', 'View papers', 'PROJECT', true, ?)",
                permissionId,
                now);
    }

    @Test
    void persistsOnlyTokenDigestAndClaimsInvitationExactlyOnceUnderConcurrency() throws Exception {
        InvitationService.IssuedInvitation issued = create("concurrent-accept");

        String storedHash =
                jdbc.queryForObject(
                        "SELECT invitation_token_hash FROM project_invitations WHERE id = ?",
                        String.class,
                        issued.invitation().id());
        String payload =
                jdbc.queryForObject(
                        "SELECT payload_json::text FROM outbox_events WHERE aggregate_id = ? AND event_type = 'project.invitation.created'",
                        String.class,
                        issued.invitation().id());
        assertThat(storedHash).hasSize(64).isNotEqualTo(issued.rawToken());
        assertThat(payload).doesNotContain(issued.rawToken()).doesNotContain("invitee@gmail.com");

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Callable<Boolean> claim =
                    () -> {
                        start.await();
                        try {
                            service.accept(inviteeUserId, issued.rawToken());
                            return true;
                        } catch (ApiException expectedConflict) {
                            return false;
                        }
                    };
            Future<Boolean> first = executor.submit(claim);
            Future<Boolean> second = executor.submit(claim);
            start.countDown();
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        } finally {
            executor.shutdownNow();
        }

        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM project_members WHERE project_id = ? AND user_id = ? AND status = 'ACTIVE'",
                                Integer.class,
                                projectId,
                                inviteeUserId))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM project_member_permission_overrides",
                                Integer.class))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM audit_events WHERE action = 'PROJECT_INVITATION_ACCEPTED'",
                                Integer.class))
                .isEqualTo(1);
    }

    @Test
    void bindsTokenToInviteeAndEnforcesTerminalWithdrawState() {
        InvitationService.IssuedInvitation issued = create("binding-check");

        assertThatThrownBy(() -> service.accept(otherUserId, issued.rawToken()))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("does not belong");
        assertThat(
                        service.withdraw(ownerUserId, projectId, issued.invitation().id())
                                .status()
                                .name())
                .isEqualTo("WITHDRAWN");
        assertThatThrownBy(() -> service.accept(inviteeUserId, issued.rawToken()))
                .isInstanceOf(ApiException.class)
                .hasMessage("Invitation is not claimable");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM project_members WHERE user_id = ?",
                                Integer.class,
                                inviteeUserId))
                .isZero();
    }

    @Test
    void managesRoleOverridesAndRemovalWhilePreservingSingleOwnerAndAuditHistory() {
        InvitationService.IssuedInvitation issued = create("member-management");
        ProjectService.MembershipView accepted = service.accept(inviteeUserId, issued.rawToken());

        assertThat(
                        memberService
                                .changeRole(
                                        ownerUserId, projectId, accepted.id(), ProjectRole.CURATOR)
                                .role())
                .isEqualTo(ProjectRole.CURATOR);
        MemberService.MemberView overridden =
                memberService.replaceOverrides(
                        ownerUserId,
                        projectId,
                        accepted.id(),
                        List.of(
                                new com.scigraphrag.core.modules.authorization.service
                                        .ProjectPermissionService.OverrideDraft(
                                        "PAPER_VIEW", PermissionEffect.DENY, "Restricted")));
        assertThat(overridden.effectivePermissions()).doesNotContain("PAPER_VIEW");
        assertThat(overridden.permissionOverrides()).hasSize(1);
        assertThat(memberService.permissionCatalog(ownerUserId, projectId))
                .singleElement()
                .satisfies(
                        permission -> {
                            assertThat(permission.ownerDefault()).isEqualTo(PermissionEffect.ALLOW);
                            assertThat(permission.researcherDefault())
                                    .isEqualTo(PermissionEffect.DENY);
                        });

        assertThatThrownBy(() -> memberService.remove(ownerUserId, projectId, ownerMemberId))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("Owner membership cannot be changed");
        memberService.remove(ownerUserId, projectId, accepted.id());

        assertThatThrownBy(() -> memberService.list(inviteeUserId, projectId, 0, 20))
                .isInstanceOf(ApiException.class)
                .hasMessage("Active Project membership is required");

        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM project_members WHERE project_id = ? AND role = 'OWNER' AND status = 'ACTIVE'",
                                Integer.class,
                                projectId))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT status FROM project_members WHERE id = ?",
                                String.class,
                                accepted.id()))
                .isEqualTo("REMOVED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM audit_events WHERE action IN ('PROJECT_MEMBER_ROLE_CHANGED', 'PROJECT_MEMBER_PERMISSION_OVERRIDES_REPLACED', 'PROJECT_MEMBER_REMOVED')",
                                Integer.class))
                .isEqualTo(3);
    }

    private InvitationService.IssuedInvitation create(String key) {
        return service.create(
                ownerUserId,
                projectId,
                key,
                new InvitationService.InvitationDraft(
                        "invitee@gmail.com",
                        ProjectRole.RESEARCHER,
                        List.of(
                                new InvitationService.OverrideDraft(
                                        "PAPER_VIEW", PermissionEffect.ALLOW, "Initial access"))));
    }

    private void insertUser(UUID id, String email, OffsetDateTime now) {
        jdbc.update(
                "INSERT INTO users (id, normalized_email, display_name, system_role, status, created_at, updated_at) VALUES (?, ?, 'User', 'RESEARCHER', 'ACTIVE', ?, ?)",
                id,
                email,
                now,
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
