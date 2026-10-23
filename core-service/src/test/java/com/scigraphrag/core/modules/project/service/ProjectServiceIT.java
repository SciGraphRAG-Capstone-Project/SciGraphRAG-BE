package com.scigraphrag.core.modules.project.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scigraphrag.core.common.exception.ApiException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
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
class ProjectServiceIT {
    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:17.11-alpine3.24");

    @DynamicPropertySource
    static void registerDatasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired private ProjectService service;
    @Autowired private JdbcTemplate jdbc;
    private UUID userId;
    private UUID domainId;

    @BeforeEach
    void setUp() {
        jdbc.execute(
                "TRUNCATE audit_events, project_member_permission_overrides, project_role_permissions, permissions, project_members, project_topic_profiles, projects, research_domains, users CASCADE");
        userId = UUID.randomUUID();
        domainId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now();
        jdbc.update(
                "INSERT INTO users (id, normalized_email, display_name, system_role, status, created_at, updated_at) VALUES (?, ?, 'Owner', 'RESEARCHER', 'ACTIVE', ?, ?)",
                userId,
                userId + "@example.test",
                now,
                now);
        jdbc.update(
                "INSERT INTO research_domains (id, code, name, status, created_at, updated_at) VALUES (?, 'MED', 'Medicine', 'ACTIVE', ?, ?)",
                domainId,
                now,
                now);
    }

    @Test
    void persistsAtomicProjectOwnerProfileAuditAndIdempotentRetry() {
        ProjectService.ProjectDraft draft =
                new ProjectService.ProjectDraft(
                        "Project Alpha",
                        "Description",
                        domainId,
                        "Topic Alpha",
                        "A sufficiently detailed scope",
                        List.of("include"),
                        List.of("exclude"),
                        List.of("keyword"));

        ProjectService.ProjectView first =
                service.createProject(userId, "project-integration-key", draft);
        ProjectService.ProjectView retry =
                service.createProject(userId, "project-integration-key", draft);

        assertThat(retry.id()).isEqualTo(first.id());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM projects", Integer.class))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM project_members WHERE role = 'OWNER'",
                                Integer.class))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM project_topic_profiles", Integer.class))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM audit_events WHERE action = 'PROJECT_CREATED'",
                                Integer.class))
                .isEqualTo(1);

        assertThatThrownBy(() -> service.getProject(UUID.randomUUID(), first.id()))
                .isInstanceOf(ApiException.class)
                .hasMessage("Active Project membership is required");
        service.archiveProject(userId, first.id());
        assertThat(
                        jdbc.queryForObject(
                                "SELECT status FROM projects WHERE id = ?",
                                String.class,
                                first.id()))
                .isEqualTo("ARCHIVED");
    }

    @Test
    void administratorWithoutMembershipHasNoProjectAccessOrImplicitMembership() {
        ProjectService.ProjectView project =
                service.createProject(
                        userId,
                        "admin-boundary-key",
                        new ProjectService.ProjectDraft(
                                "Project Alpha",
                                null,
                                domainId,
                                "Topic Alpha",
                                "A sufficiently detailed scope",
                                List.of("include"),
                                List.of("exclude"),
                                List.of("keyword")));
        UUID adminId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now();
        jdbc.update(
                "INSERT INTO users (id, normalized_email, display_name, system_role, status, created_at, updated_at) VALUES (?, ?, 'Administrator', 'ADMIN', 'ACTIVE', ?, ?)",
                adminId,
                adminId + "@example.test",
                now,
                now);

        assertThatThrownBy(() -> service.getProject(adminId, project.id()))
                .isInstanceOf(ApiException.class)
                .hasMessage("Active Project membership is required");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM project_members WHERE user_id = ?",
                                Integer.class,
                                adminId))
                .isZero();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestSupportConfiguration {
        @Bean
        JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }
    }
}
