package com.scigraphrag.core;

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
        assertThatThrownBy(() -> insertMember(projectId, userId, "OWNER", "ACTIVE"))
                .isInstanceOf(DataAccessException.class);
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

    @TestConfiguration(proxyBeanMethods = false)
    static class TestSupportConfiguration {
        @Bean
        JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }
    }
}
