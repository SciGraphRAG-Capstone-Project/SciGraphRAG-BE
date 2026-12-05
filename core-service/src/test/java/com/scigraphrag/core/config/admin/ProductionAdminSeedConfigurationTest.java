package com.scigraphrag.core.config.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.identity.repository.AuthIdentityJpaRepository;
import com.scigraphrag.core.modules.identity.repository.UserJpaRepository;
import com.scigraphrag.core.modules.identity.security.PasswordCredentialService;
import java.time.Clock;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ProductionAdminSeedConfigurationTest {
    private final ApplicationContextRunner production =
            new ApplicationContextRunner()
                    .withInitializer(context -> context.getEnvironment().setActiveProfiles("prod"))
                    .withUserConfiguration(AdminSeedConfiguration.class, AdminSeedRunner.class)
                    .withBean(UserJpaRepository.class, () -> mock(UserJpaRepository.class))
                    .withBean(
                            AuthIdentityJpaRepository.class,
                            () -> mock(AuthIdentityJpaRepository.class))
                    .withBean(
                            PasswordCredentialService.class,
                            () -> mock(PasswordCredentialService.class))
                    .withBean(AuditService.class, () -> mock(AuditService.class))
                    .withBean(Clock.class, Clock::systemUTC);

    @Test
    void productionDoesNotCreateSeedRunnerByDefault() {
        production.run(context -> assertThat(context).doesNotHaveBean(AdminSeedRunner.class));
    }

    @Test
    void explicitlyEnabledProductionSeedBindsCredentialsAndCreatesAdmin() {
        production
                .withPropertyValues(
                        "core.admin.seed.enabled=true",
                        "core.admin.seed.email=admin@example.test",
                        "core.admin.seed.password=strong-test-password",
                        "core.admin.seed.display-name=Production Admin")
                .run(
                        context -> {
                            assertThat(context).hasSingleBean(AdminSeedRunner.class);
                            assertThat(context.getBean(AdminSeedProperties.class).email())
                                    .isEqualTo("admin@example.test");
                            UserJpaRepository users = context.getBean(UserJpaRepository.class);
                            when(users.findByNormalizedEmail("admin@example.test"))
                                    .thenReturn(Optional.empty());
                            when(users.save(any()))
                                    .thenAnswer(invocation -> invocation.getArgument(0));
                            context.getBean(AdminSeedRunner.class).run(null);
                            verify(context.getBean(PasswordCredentialService.class))
                                    .encode("strong-test-password");
                            verify(context.getBean(AuthIdentityJpaRepository.class)).save(any());
                        });
    }
}
