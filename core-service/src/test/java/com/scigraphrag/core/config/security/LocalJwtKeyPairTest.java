package com.scigraphrag.core.config.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalJwtKeyPairTest {
    @TempDir Path directory;

    @Test
    void createsAndReusesKeyPairForLocalGateway() throws Exception {
        Path keyDirectory = directory.resolve("jwt");
        NonProductionSecurityConfiguration configuration = new NonProductionSecurityConfiguration();

        KeyPair initial = configuration.localEphemeralJwtKeyPair(keyDirectory.toString());
        KeyPair restarted = configuration.localEphemeralJwtKeyPair(keyDirectory.toString());

        assertThat(Files.readString(keyDirectory.resolve("public_key.pem")))
                .contains("-----BEGIN PUBLIC KEY-----");
        assertThat(Files.readString(keyDirectory.resolve("private_key.pem")))
                .contains("-----BEGIN PRIVATE KEY-----");
        assertThat(restarted.getPublic().getEncoded()).isEqualTo(initial.getPublic().getEncoded());
        assertThat(restarted.getPrivate().getEncoded())
                .isEqualTo(initial.getPrivate().getEncoded());
    }
}
