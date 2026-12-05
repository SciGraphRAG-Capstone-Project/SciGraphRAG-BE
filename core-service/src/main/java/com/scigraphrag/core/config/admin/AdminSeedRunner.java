package com.scigraphrag.core.config.admin;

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
import java.util.Locale;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Profile({"local", "prod"})
@ConditionalOnProperty(prefix = "core.admin.seed", name = "enabled", havingValue = "true")
@RequiredArgsConstructor
public class AdminSeedRunner implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(AdminSeedRunner.class);

    private final AdminSeedProperties properties;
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

        String email = properties.email().trim().toLowerCase(Locale.ROOT);
        Instant now = clock.instant();
        UserEntity user = users.findByNormalizedEmail(email).orElse(null);
        if (user != null) {
            ensureExistingAdmin(user, email);
            log.info("Admin seed is already present for the configured account");
            return;
        }

        user =
                users.save(
                        UserEntity.create(
                                UUID.randomUUID(),
                                email,
                                properties.displayName().trim(),
                                UserSystemRole.ADMIN,
                                UserStatus.ACTIVE,
                                now));
        identities.save(
                new AuthIdentityEntity(
                        UUID.randomUUID(),
                        user,
                        AuthProvider.LOCAL,
                        email,
                        passwords.encode(properties.password()),
                        now));
        audit.record(null, null, null, "ADMIN_SEED_ACCOUNT_CREATED", "USER", user.getId(), null);
        log.info("Created the explicitly enabled admin seed account");
    }

    private void ensureExistingAdmin(UserEntity user, String email) {
        if (user.getSystemRole() != UserSystemRole.ADMIN
                || user.getStatus() != UserStatus.ACTIVE
                || user.getSoftDeletedAt() != null
                || identities
                        .findByProviderAndProviderSubject(AuthProvider.LOCAL, email)
                        .isEmpty()) {
            throw new IllegalStateException(
                    "Configured admin seed email already belongs to an incompatible account");
        }
    }
}
