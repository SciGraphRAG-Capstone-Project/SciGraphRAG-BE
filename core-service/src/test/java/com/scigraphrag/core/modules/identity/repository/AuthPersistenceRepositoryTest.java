package com.scigraphrag.core.modules.identity.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.modules.identity.entity.AuthIdentityEntity;
import com.scigraphrag.core.modules.identity.entity.UserEntity;
import com.scigraphrag.core.modules.identity.enums.AuthProvider;
import com.scigraphrag.core.modules.identity.enums.UserStatus;
import com.scigraphrag.core.modules.identity.enums.UserSystemRole;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AuthPersistenceRepositoryTest {
    private UserJpaRepository users;
    private AuthIdentityJpaRepository identities;
    private AuthSessionJpaRepository sessions;
    private AuthPersistenceRepository repository;
    private UserEntity user;

    @BeforeEach
    void setUp() {
        users = mock(UserJpaRepository.class);
        identities = mock(AuthIdentityJpaRepository.class);
        sessions = mock(AuthSessionJpaRepository.class);
        repository = new AuthPersistenceRepository(users, identities, sessions);
        user =
                new UserEntity(
                        UUID.randomUUID(),
                        "a@example.com",
                        "A",
                        UserSystemRole.RESEARCHER,
                        UserStatus.ACTIVE,
                        Instant.now());
    }

    @Test
    void readsUsersAndPassword() {
        when(users.findByNormalizedEmail("a@example.com")).thenReturn(Optional.of(user));
        assertThat(repository.findByEmail("a@example.com").id()).isEqualTo(user.getId());

        AuthIdentityEntity google =
                new AuthIdentityEntity(
                        UUID.randomUUID(), user, AuthProvider.GOOGLE, "sub", null, Instant.now());
        when(identities.findByProviderAndProviderSubject(AuthProvider.GOOGLE, "sub"))
                .thenReturn(Optional.of(google));
        assertThat(repository.findByGoogleSubject("sub").email()).isEqualTo("a@example.com");

        AuthIdentityEntity local =
                new AuthIdentityEntity(
                        UUID.randomUUID(),
                        user,
                        AuthProvider.LOCAL,
                        "a@example.com",
                        "hash",
                        Instant.now());
        when(identities.findByProviderAndProviderSubject(AuthProvider.LOCAL, "a@example.com"))
                .thenReturn(Optional.of(local));
        assertThat(repository.findLocalPassword("a@example.com")).isEqualTo("hash");

        when(users.findById(user.getId())).thenReturn(Optional.of(user));
        assertThat(repository.findById(user.getId()).role()).isEqualTo("RESEARCHER");
    }

    @Test
    void writesAndUpdatesAuthState() {
        when(users.save(any(UserEntity.class))).thenReturn(user);
        when(users.getReferenceById(user.getId())).thenReturn(user);
        Instant now = Instant.now();
        repository.createLocal("a@example.com", "A", "hash", now);
        repository.createGoogle("b@example.com", "B", "sub", now);
        when(users.findById(user.getId())).thenReturn(Optional.of(user));
        repository.activate(user.getId(), now);
        repository.saveSession(user.getId(), "digest", now.plusSeconds(60), now);
        repository.revokeSession("digest", now);
        verify(sessions).revokeByDigest("digest", now);
        verify(identities, times(2)).save(any(AuthIdentityEntity.class));
    }
}
