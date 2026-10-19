package com.scigraphrag.core.config.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.ConfigurationPropertiesBindException;
import org.springframework.context.ConfigurableApplicationContext;

class ProductionSecurityConfigurationTest {

    @Test
    void rejectsProductionStartupWhenSecurityConfigurationIsMissing() {
        assertThatThrownBy(
                        () ->
                                new SpringApplicationBuilder(ProductionSecurityConfiguration.class)
                                        .profiles("prod")
                                        .web(WebApplicationType.NONE)
                                        .properties(
                                                "spring.autoconfigure.exclude="
                                                        + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
                                                        + "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,"
                                                        + "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration")
                                        .run())
                .isInstanceOf(ConfigurationPropertiesBindException.class);
    }

    @Test
    void acceptsProductionStartupWhenSecurityConfigurationIsPresent() {
        try (ConfigurableApplicationContext context =
                new SpringApplicationBuilder(ProductionSecurityConfiguration.class)
                        .profiles("prod")
                        .web(WebApplicationType.NONE)
                        .properties(
                                "spring.autoconfigure.exclude="
                                        + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
                                        + "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,"
                                        + "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration")
                        .run(
                                "--core.security.jwt-issuer=https://issuer.example",
                                "--core.security.jwt-audience=scigraphrag",
                                "--core.security.jwt-public-key=test-public-key",
                                "--core.security.jwt-private-key=test-private-key",
                                "--core.security.refresh-token-pepper=test-refresh-pepper")) {
            assertThat(context.getBean(CoreSecurityProperties.class).jwtAudience())
                    .isEqualTo("scigraphrag");
        }
    }
}
