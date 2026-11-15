package com.scigraphrag.core.config.workflow;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.identity.entity.AuthIdentityEntity;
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

class WorkflowSeedRunnerTest {
    private UserJpaRepository users;
    private AuthIdentityJpaRepository identities;
    private PasswordCredentialService passwords;
    private AuditService audit;
    private WorkflowSeedRunner runner;

    @BeforeEach
    void setUp() {
        users = mock(UserJpaRepository.class);
        identities = mock(AuthIdentityJpaRepository.class);
        passwords = mock(PasswordCredentialService.class);
        audit = mock(AuditService.class);
        runner =
                new WorkflowSeedRunner(
                        new WorkflowSeedProperties(
                                true,
                                "owner@example.test",
                                "owner-password",
                                "Owner",
                                "researcher@example.test",
                                "researcher-password",
                                "Researcher",
                                "curator@example.test",
                                "curator-password",
                                "Curator"),
                        users,
                        identities,
                        passwords,
                        audit,
                        Clock.fixed(Instant.parse("2026-11-09T00:00:00Z"), ZoneOffset.UTC));
        when(users.findByNormalizedEmail(any())).thenReturn(Optional.empty());
        when(users.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(passwords.encode(any())).thenReturn("argon2-test-hash");
    }

    @Test
    void createsThreeActiveLocalAccountsWithoutLoggingCredentials() throws Exception {
        runner.run(null);

        verify(users, times(3)).save(any(UserEntity.class));
        verify(identities, times(3)).save(any());
        verify(passwords).encode("owner-password");
        verify(passwords).encode("researcher-password");
        verify(passwords).encode("curator-password");
        verify(audit, times(3))
                .record(
                        isNull(),
                        isNull(),
                        isNull(),
                        eq("WORKFLOW_SEED_ACCOUNT_CREATED"),
                        eq("USER"),
                        any(UUID.class),
                        isNull());
    }

    @Test
    void refusesToReuseAnIncompatibleExistingAccount() {
        UserEntity existing =
                UserEntity.create(
                        UUID.randomUUID(),
                        "owner@example.test",
                        "Owner",
                        UserSystemRole.ADMIN,
                        UserStatus.ACTIVE,
                        Instant.parse("2026-11-08T00:00:00Z"));
        when(users.findByNormalizedEmail("owner@example.test")).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> runner.run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("incompatible");
        verifyNoInteractions(passwords, audit);
    }

    @Test
    void disabledSeedDoesNothing() throws Exception {
        runner =
                new WorkflowSeedRunner(
                        new WorkflowSeedProperties(
                                false, null, null, null, null, null, null, null, null, null),
                        users,
                        identities,
                        passwords,
                        audit,
                        Clock.systemUTC());

        runner.run(null);

        verifyNoInteractions(users, identities, passwords, audit);
    }

    @Test
    void acceptsCompatibleExistingAccountsWithoutCreatingDuplicates() throws Exception {
        UserEntity existing =
                UserEntity.create(
                        UUID.randomUUID(),
                        "owner@example.test",
                        "Owner",
                        UserSystemRole.RESEARCHER,
                        UserStatus.ACTIVE,
                        Instant.parse("2026-11-08T00:00:00Z"));
        when(users.findByNormalizedEmail(any())).thenReturn(Optional.of(existing));
        when(identities.findByProviderAndProviderSubject(eq(AuthProvider.LOCAL), any()))
                .thenReturn(Optional.of(mock(AuthIdentityEntity.class)));

        runner.run(null);

        verify(users, never()).save(any());
        verify(identities, never()).save(any());
        verifyNoInteractions(passwords, audit);
    }
}
