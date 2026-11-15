package com.scigraphrag.core.config.workflow;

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
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Profile("local")
@RequiredArgsConstructor
public class WorkflowSeedRunner implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(WorkflowSeedRunner.class);

    private final WorkflowSeedProperties properties;
    private final UserJpaRepository users;
    private final AuthIdentityJpaRepository identities;
    private final PasswordCredentialService passwords;
    private final AuditService audit;
    private final Clock clock;

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (!properties.enabled()) return;
        properties.validateEnabled();
        Instant now = clock.instant();
        List<SeedAccount> accounts =
                List.of(
                        new SeedAccount(
                                "OWNER",
                                properties.ownerEmail(),
                                properties.ownerPassword(),
                                properties.ownerDisplayName()),
                        new SeedAccount(
                                "RESEARCHER",
                                properties.researcherEmail(),
                                properties.researcherPassword(),
                                properties.researcherDisplayName()),
                        new SeedAccount(
                                "CURATOR",
                                properties.curatorEmail(),
                                properties.curatorPassword(),
                                properties.curatorDisplayName()));
        accounts.forEach(account -> seed(account, now));
    }

    private void seed(SeedAccount account, Instant now) {
        String email = account.email().trim().toLowerCase(Locale.ROOT);
        UserEntity existing = users.findByNormalizedEmail(email).orElse(null);
        if (existing != null) {
            ensureExistingSeed(existing, email);
            log.info("Workflow seed account is already present for role label {}", account.label());
            return;
        }

        UserEntity user =
                users.save(
                        UserEntity.create(
                                UUID.randomUUID(),
                                email,
                                account.displayName().trim(),
                                UserSystemRole.RESEARCHER,
                                UserStatus.ACTIVE,
                                now));
        identities.save(
                new AuthIdentityEntity(
                        UUID.randomUUID(),
                        user,
                        AuthProvider.LOCAL,
                        email,
                        passwords.encode(account.password()),
                        now));
        audit.record(null, null, null, "WORKFLOW_SEED_ACCOUNT_CREATED", "USER", user.getId(), null);
        log.info(
                "Created the explicitly enabled local workflow seed account for role label {}",
                account.label());
    }

    private void ensureExistingSeed(UserEntity user, String email) {
        if (user.getSystemRole() != UserSystemRole.RESEARCHER
                || user.getStatus() != UserStatus.ACTIVE
                || user.getSoftDeletedAt() != null
                || identities
                        .findByProviderAndProviderSubject(AuthProvider.LOCAL, email)
                        .isEmpty()) {
            throw new IllegalStateException(
                    "Configured workflow seed email already belongs to an incompatible account");
        }
    }

    private record SeedAccount(String label, String email, String password, String displayName) {}
}
