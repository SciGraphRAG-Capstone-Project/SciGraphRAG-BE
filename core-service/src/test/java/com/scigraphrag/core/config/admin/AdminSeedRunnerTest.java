package com.scigraphrag.core.config.admin;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.identity.entity.UserEntity;
import com.scigraphrag.core.modules.identity.enums.AuthProvider;
import com.scigraphrag.core.modules.identity.enums.UserStatus;
import com.scigraphrag.core.modules.identity.enums.UserSystemRole;
import com.scigraphrag.core.modules.identity.repository.AuthIdentityJpaRepository;
import com.scigraphrag.core.modules.identity.repository.UserJpaRepository;
import com.scigraphrag.core.modules.identity.security.PasswordCredentialService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AdminSeedRunnerTest {
    private UserJpaRepository users;
    private AuthIdentityJpaRepository identities;
    private PasswordCredentialService passwords;
    private AuditService audit;
    private AdminSeedRunner runner;

    @BeforeEach
    void setUp() {
        users = mock(UserJpaRepository.class);
        identities = mock(AuthIdentityJpaRepository.class);
        passwords = mock(PasswordCredentialService.class);
        audit = mock(AuditService.class);
        runner =
                new AdminSeedRunner(
                        new AdminSeedProperties(
                                true, " Admin@Example.Test ", "xxxxxxxxxxxx", " Local Admin "),
                        users,
                        identities,
                        passwords,
                        audit,
                        Clock.fixed(Instant.parse("2026-11-09T00:00:00Z"), ZoneOffset.UTC));
        when(users.findByNormalizedEmail("admin@example.test")).thenReturn(Optional.empty());
        when(users.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(passwords.encode(any())).thenReturn("argon2-test-hash");
    }

    @Test
    void createsActiveAdminAndLocalIdentityWithoutLoggingCredential() throws Exception {
        runner.run(null);

        verify(users).save(any(UserEntity.class));
        verify(identities)
                .save(
                        argThat(
                                identity ->
                                        identity.getProvider() == AuthProvider.LOCAL
                                                && identity.getProviderSubject()
                                                        .equals("admin@example.test")));
        verify(passwords).encode("xxxxxxxxxxxx");
        verify(audit)
                .record(
                        isNull(),
                        isNull(),
                        isNull(),
                        eq("ADMIN_SEED_ACCOUNT_CREATED"),
                        eq("USER"),
                        any(UUID.class),
                        isNull());
    }

    @Test
    void refusesToReuseAnIncompatibleExistingAccount() {
        UserEntity existing =
                UserEntity.create(
                        UUID.randomUUID(),
                        "admin@example.test",
                        "Researcher",
                        UserSystemRole.RESEARCHER,
                        UserStatus.ACTIVE,
                        Instant.parse("2026-11-08T00:00:00Z"));
        when(users.findByNormalizedEmail("admin@example.test")).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> runner.run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("incompatible");
        verifyNoInteractions(passwords, audit);
    }
}
