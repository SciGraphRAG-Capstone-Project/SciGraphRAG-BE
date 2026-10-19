package com.scigraphrag.core.config.security;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.scigraphrag.core.modules.identity.google.GoogleIdentityVerifier;
import com.scigraphrag.core.modules.identity.jwt.AccessTokenIssuer;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

@Configuration(proxyBeanMethods = false)
@Profile("prod")
public class JwtKeyConfiguration {
    @Bean
    AccessTokenIssuer accessTokenIssuer(JwtEncoder encoder, CoreSecurityProperties properties) {
        return new AccessTokenIssuer(
                encoder,
                new AccessTokenIssuer.AccessTokenProperties(
                        properties.jwtIssuer(), properties.jwtAudience()));
    }

    @Bean
    JwtEncoder jwtEncoder(CoreSecurityProperties properties) {
        RSAPrivateKey privateKey = privateKey(properties.jwtPrivateKey());
        RSAPublicKey publicKey = publicKey(properties.jwtPublicKey());
        RSAKey key =
                new RSAKey.Builder(publicKey)
                        .privateKey(privateKey)
                        .algorithm(com.nimbusds.jose.JWSAlgorithm.RS256)
                        .build();
        return new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(key)));
    }

    @Bean
    JwtDecoder jwtDecoder(CoreSecurityProperties properties) {
        return NimbusJwtDecoder.withPublicKey(publicKey(properties.jwtPublicKey()))
                .signatureAlgorithm(SignatureAlgorithm.RS256)
                .build();
    }

    @Bean("googleJwtDecoder")
    JwtDecoder googleJwtDecoder() {
        return NimbusJwtDecoder.withJwkSetUri("https://www.googleapis.com/oauth2/v3/certs").build();
    }

    @Bean
    GoogleIdentityVerifier googleIdentityVerifier(
            @org.springframework.beans.factory.annotation.Qualifier("googleJwtDecoder") JwtDecoder decoder,
            @Value("${CORE_GOOGLE_CLIENT_ID:}") String clientId) {
        return new GoogleIdentityVerifier(
                decoder, new GoogleIdentityVerifier.GoogleIdentityProperties(clientId));
    }

    private static RSAPublicKey publicKey(String pem) {
        try {
            byte[] der = decodePem(pem, "PUBLIC KEY");
            return (RSAPublicKey)
                    KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
        } catch (Exception exception) {
            throw new IllegalStateException("Invalid RSA public key configuration", exception);
        }
    }

    private static RSAPrivateKey privateKey(String pem) {
        try {
            byte[] der = decodePem(pem, "PRIVATE KEY");
            return (RSAPrivateKey)
                    KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (Exception exception) {
            throw new IllegalStateException("Invalid RSA private key configuration", exception);
        }
    }

    private static byte[] decodePem(String value, String type) {
        String normalized =
                value.replace("\\n", "\n")
                        .replace("-----BEGIN " + type + "-----", "")
                        .replace("-----END " + type + "-----", "")
                        .replaceAll("\\s", "");
        if (normalized.isBlank()) throw new IllegalArgumentException("Missing RSA key");
        return Base64.getDecoder().decode(normalized.getBytes(StandardCharsets.US_ASCII));
    }
}
