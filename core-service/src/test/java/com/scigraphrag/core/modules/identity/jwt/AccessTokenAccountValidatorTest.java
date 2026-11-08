package com.scigraphrag.core.modules.identity.jwt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.scigraphrag.core.modules.identity.entity.UserEntity;
import com.scigraphrag.core.modules.identity.enums.UserStatus;
import com.scigraphrag.core.modules.identity.enums.UserSystemRole;
import com.scigraphrag.core.modules.identity.repository.UserJpaRepository;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

class AccessTokenAccountValidatorTest {
    @Test
    void acceptsOnlyCurrentTokenVersionForActiveAccount() {
        UUID userId = UUID.randomUUID();
        UserJpaRepository users = mock(UserJpaRepository.class);
        UserEntity user =
                UserEntity.create(
                        userId,
                        "user@example.org",
                        "User",
                        UserSystemRole.RESEARCHER,
                        UserStatus.ACTIVE,
                        Instant.parse("2026-11-08T00:00:00Z"));
        when(users.findById(userId)).thenReturn(Optional.of(user));
        AccessTokenAccountValidator validator = new AccessTokenAccountValidator(users);

        assertThat(validator.validate(token(userId, 0)).hasErrors()).isFalse();
        assertThat(validator.validate(token(userId, 1)).hasErrors()).isTrue();
    }

    private Jwt token(UUID userId, int version) {
        Instant now = Instant.parse("2026-11-08T00:00:00Z");
        return new Jwt(
                "token",
                now,
                now.plusSeconds(60),
                Map.of("alg", "RS256"),
                Map.of("sub", userId.toString(), "ver", version));
    }
}
