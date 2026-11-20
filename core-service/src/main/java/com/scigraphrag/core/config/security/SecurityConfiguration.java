package com.scigraphrag.core.config.security;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.modules.identity.security.TrustedOriginFilter;
import com.scigraphrag.core.modules.identity.security.TrustedOriginValidator;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;

@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
public class SecurityConfiguration {

    @Bean
    PasswordEncoder passwordEncoder() {
        return Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    }

    @Bean
    TrustedOriginFilter trustedOriginFilter(
            TrustedOriginValidator origins, SecurityErrorWriter errors) {
        return new TrustedOriginFilter(origins, errors);
    }

    @Bean
    FilterRegistrationBean<TrustedOriginFilter> trustedOriginFilterRegistration(
            TrustedOriginFilter filter) {
        FilterRegistrationBean<TrustedOriginFilter> registration =
                new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    @Bean
    SecurityFilterChain apiSecurityFilterChain(
            HttpSecurity http,
            @Qualifier("accessJwtDecoder") JwtDecoder accessJwtDecoder,
            TrustedOriginFilter trustedOriginFilter,
            SecurityErrorWriter errors)
            throws Exception {
        return http.csrf(csrf -> csrf.disable())
                .addFilterBefore(trustedOriginFilter, AuthorizationFilter.class)
                .cors(cors -> {})
                .requestCache(cache -> cache.disable())
                .sessionManagement(
                        session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(
                        authorize ->
                                authorize
                                        .requestMatchers(HttpMethod.OPTIONS, "/**")
                                        .permitAll()
                                        .requestMatchers("/actuator/health/**")
                                        .permitAll()
                                        .requestMatchers(
                                                "/v3/api-docs/**",
                                                "/swagger-ui/**",
                                                "/swagger-ui.html")
                                        .permitAll()
                                        .requestMatchers(
                                                "/api/v1/auth/register",
                                                "/api/v1/auth/email-verifications/confirm",
                                                "/api/v1/auth/email-verifications/resend",
                                                "/api/v1/auth/login",
                                                "/api/v1/auth/password-reset/request",
                                                "/api/v1/auth/password-reset/confirm",
                                                "/api/v1/auth/google",
                                                "/api/v1/auth/token/refresh",
                                                "/api/v1/auth/logout")
                                        .permitAll()
                                        .anyRequest()
                                        .authenticated())
                .oauth2ResourceServer(
                        oauth ->
                                oauth.jwt(jwt -> jwt.decoder(accessJwtDecoder))
                                        .authenticationEntryPoint(
                                                (request, response, exception) ->
                                                        errors.write(
                                                                request,
                                                                response,
                                                                401,
                                                                ErrorCode.AUTHENTICATION_REQUIRED,
                                                                "Authentication is required")))
                .exceptionHandling(
                        handling ->
                                handling.authenticationEntryPoint(
                                                (request, response, exception) ->
                                                        errors.write(
                                                                request,
                                                                response,
                                                                401,
                                                                ErrorCode.AUTHENTICATION_REQUIRED,
                                                                "Authentication is required"))
                                        .accessDeniedHandler(
                                                (request, response, exception) ->
                                                        errors.write(
                                                                request,
                                                                response,
                                                                403,
                                                                ErrorCode.ACCESS_DENIED,
                                                                "Access is denied")))
                .build();
    }
}
