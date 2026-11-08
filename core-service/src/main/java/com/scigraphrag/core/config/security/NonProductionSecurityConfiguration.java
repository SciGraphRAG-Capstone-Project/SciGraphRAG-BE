package com.scigraphrag.core.config.security;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.scigraphrag.core.config.email.CoreEmailProperties;
import com.scigraphrag.core.modules.identity.google.GoogleIdentityVerifier;
import com.scigraphrag.core.modules.identity.jwt.AccessTokenAccountValidator;
import com.scigraphrag.core.modules.identity.jwt.AccessTokenIssuer;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

@Configuration(proxyBeanMethods = false)
@Profile("!prod")
@EnableConfigurationProperties({
    CoreSecurityProperties.class,
    AuthPolicyProperties.class,
    CoreEmailProperties.class
})
public class NonProductionSecurityConfiguration {

    @Bean
    KeyPair localEphemeralJwtKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    @Bean
    JwtEncoder jwtEncoder(KeyPair keyPair) {
        RSAKey key =
                new RSAKey.Builder((RSAPublicKey) keyPair.getPublic())
                        .privateKey((RSAPrivateKey) keyPair.getPrivate())
                        .build();
        return new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(key)));
    }

    @Bean("accessJwtDecoder")
    JwtDecoder accessJwtDecoder(
            KeyPair keyPair,
            CoreSecurityProperties properties,
            AccessTokenAccountValidator accountValidator) {
        NimbusJwtDecoder decoder =
                NimbusJwtDecoder.withPublicKey((RSAPublicKey) keyPair.getPublic())
                        .signatureAlgorithm(SignatureAlgorithm.RS256)
                        .build();
        var issuer = JwtValidators.createDefaultWithIssuer(properties.jwtIssuer());
        var audience =
                (org.springframework.security.oauth2.core.OAuth2TokenValidator<
                                org.springframework.security.oauth2.jwt.Jwt>)
                        token ->
                                token.getAudience().contains(properties.jwtAudience())
                                        ? OAuth2TokenValidatorResult.success()
                                        : OAuth2TokenValidatorResult.failure(
                                                new OAuth2Error(
                                                        "invalid_token", "Invalid audience", null));
        decoder.setJwtValidator(
                new DelegatingOAuth2TokenValidator<>(issuer, audience, accountValidator));
        return decoder;
    }

    @Bean
    AccessTokenIssuer accessTokenIssuer(
            JwtEncoder encoder,
            CoreSecurityProperties properties,
            AuthPolicyProperties policyProperties,
            Clock clock) {
        return new AccessTokenIssuer(encoder, properties, policyProperties, clock);
    }

    @Bean("googleJwtDecoder")
    JwtDecoder googleJwtDecoder(CoreSecurityProperties properties) {
        return NimbusJwtDecoder.withJwkSetUri(properties.googleJwksUri()).build();
    }

    @Bean
    GoogleIdentityVerifier googleIdentityVerifier(
            @Qualifier("googleJwtDecoder") JwtDecoder decoder,
            CoreSecurityProperties properties,
            AuthPolicyProperties policyProperties,
            Clock clock) {
        return new GoogleIdentityVerifier(
                decoder,
                new GoogleIdentityVerifier.GoogleIdentityProperties(properties.googleClientId()),
                clock,
                policyProperties);
    }
}
