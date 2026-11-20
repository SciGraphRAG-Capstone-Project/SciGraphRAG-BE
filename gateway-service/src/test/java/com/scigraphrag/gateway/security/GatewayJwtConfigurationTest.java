package com.scigraphrag.gateway.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.FileSystemResource;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;

class GatewayJwtConfigurationTest {
    @TempDir Path directory;

    @Test
    void validatesSignatureIssuerAudienceAndExpiry() throws Exception {
        KeyPair trusted = keyPair();
        Path publicKeyFile = directory.resolve("public_key.pem");
        Files.writeString(publicKeyFile, pem(trusted), StandardCharsets.US_ASCII);
        ReactiveJwtDecoder decoder = new GatewayJwtConfiguration()
                .gatewayJwtDecoder(new FileSystemResource(publicKeyFile), "local-issuer", "local-audience");

        assertThat(decoder.decode(token(trusted, "local-issuer", "local-audience", Instant.now().plusSeconds(60))).block())
                .isNotNull();
        assertThatThrownBy(() -> decoder.decode(token(trusted, "wrong-issuer", "local-audience", Instant.now().plusSeconds(60))).block())
                .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> decoder.decode(token(trusted, "local-issuer", "wrong-audience", Instant.now().plusSeconds(60))).block())
                .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> decoder.decode(token(trusted, "local-issuer", "local-audience", Instant.now().minusSeconds(60))).block())
                .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> decoder.decode(token(keyPair(), "local-issuer", "local-audience", Instant.now().plusSeconds(60))).block())
                .isInstanceOf(RuntimeException.class);
    }

    private static KeyPair keyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private static String pem(KeyPair pair) {
        return "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(pair.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----\n";
    }

    private static String token(KeyPair pair, String issuer, String audience, Instant expiry) throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .audience(List.of(audience))
                .issueTime(new Date())
                .expirationTime(Date.from(expiry))
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims);
        jwt.sign(new RSASSASigner((RSAPrivateKey) pair.getPrivate()));
        return jwt.serialize();
    }
}
