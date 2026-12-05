package com.scigraphrag.core.config.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scigraphrag.core.integration.email.ResendEmailClient;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.ConfigurationPropertiesBindException;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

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
                new SpringApplicationBuilder(
                                ProductionSecurityConfiguration.class,
                                ResendEmailClient.class,
                                TestRestClientBuilder.class)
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
                                "--core.security.refresh-token-pepper=test-refresh-pepper",
                                "--core.security.otp-pepper=test-otp-pepper",
                                "--core.security.google-client-id=test-client.apps.googleusercontent.com",
                                "--core.security.google-jwks-uri=https://google.example/jwks",
                                "--core.security.web-origin=https://app.example.test",
                                "--core.email.transport=resend",
                                "--core.email.resend-api-key=test-resend-key",
                                "--core.email.from=no-reply@example.test")) {
            assertThat(context.getBean(CoreSecurityProperties.class).jwtAudience())
                    .isEqualTo("scigraphrag");
            assertThat(context.getBean(ResendEmailClient.class)).isNotNull();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class TestRestClientBuilder {
        @Bean
        RestClient.Builder restClientBuilder() {
            return RestClient.builder();
        }
    }
}
