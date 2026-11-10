package com.scigraphrag.core.modules.identity.refresh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.OffsetDateTime;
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
class RefreshSessionServiceIT {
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
    @Autowired private RefreshSessionService sessions;

    @BeforeEach
    void clean() {
        jdbcTemplate.execute("TRUNCATE auth_sessions, users CASCADE");
    }

    @Test
    void replayRevokesTheWholeFamilyEvenThoughRefreshFails() {
        UUID userId = insertActiveUser();
        OffsetDateTime createdAt = OffsetDateTime.parse("2026-10-20T00:00:00Z");
        Instant now = createdAt.toInstant();
        RefreshTokenService.IssuedRefreshToken first = sessions.start(userId, "client", now);
        sessions.rotate(first.rawValue(), "client", now.plusSeconds(1));

        assertThatThrownBy(() -> sessions.rotate(first.rawValue(), "client", now.plusSeconds(2)))
                .isInstanceOf(RefreshSessionService.InvalidRefreshTokenException.class);

        Integer revoked =
                jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM auth_sessions WHERE user_id = ? AND revoked_at IS NOT NULL",
                        Integer.class,
                        userId);
        assertThat(revoked).isEqualTo(2);
    }

    @Test
    void logoutCurrentKeepsOtherSessionUsableAndLogoutAllRevokesEverySession() {
        UUID userId = insertActiveUser();
        Instant now = Instant.parse("2026-10-20T00:00:00Z");
        RefreshTokenService.IssuedRefreshToken first = sessions.start(userId, "first", now);
        RefreshTokenService.IssuedRefreshToken second = sessions.start(userId, "second", now);

        assertThat(sessions.logout(first.rawValue(), now.plusSeconds(1))).isEqualTo(userId);
        RefreshSessionService.Rotation secondRotation =
                sessions.rotate(second.rawValue(), "second", now.plusSeconds(2));
        sessions.revokeAllOwnedBy(
                userId, secondRotation.refreshToken().rawValue(), now.plusSeconds(3));

        Integer revoked =
                jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM auth_sessions WHERE user_id = ? AND revoked_at IS NOT NULL",
                        Integer.class,
                        userId);
        Integer total =
                jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM auth_sessions WHERE user_id = ?",
                        Integer.class,
                        userId);
        assertThat(revoked).isEqualTo(total).isEqualTo(3);
    }

    private UUID insertActiveUser() {
        UUID userId = UUID.randomUUID();
        OffsetDateTime createdAt = OffsetDateTime.parse("2026-10-20T00:00:00Z");
        jdbcTemplate.update(
                "INSERT INTO users (id, normalized_email, display_name, system_role, status, created_at, updated_at) VALUES (?, ?, 'User', 'RESEARCHER', 'ACTIVE', ?, ?)",
                userId,
                userId + "@example.test",
                createdAt,
                createdAt);
        return userId;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestSupportConfiguration {
        @Bean
        JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }
    }
}
