package com.source2deploy.deploymentservice.infrastructure.security;

import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class EnvVarCipherTest {

    @Test
    void encryptsWithFreshIvDecryptsAccuratelyAndRejectsCrossDeploymentTampering() {
        byte[] rawKey = new byte[32];
        new SecureRandom().nextBytes(rawKey);
        var cipher = new EnvVarCipher(Base64.getEncoder().encodeToString(rawKey));

        UUID dep1 = UUID.randomUUID();
        UUID dep2 = UUID.randomUUID();
        String secret = "super-secret-db-password-!@#";

        String enc1 = cipher.encrypt(dep1, "DB_PASSWORD", secret);
        String enc2 = cipher.encrypt(dep1, "DB_PASSWORD", secret);

        assertTrue(enc1.startsWith("v1:"));
        assertNotEquals(enc1, enc2); // fresh random IV every time
        assertFalse(enc1.contains(secret));
        assertEquals(secret, cipher.decrypt(dep1, "DB_PASSWORD", enc1));
        assertEquals(secret, cipher.decrypt(dep1, "DB_PASSWORD", enc2));

        // AAD binds ciphertext to (deploymentId, varKey)
        assertThrows(IllegalArgumentException.class, () -> cipher.decrypt(dep2, "DB_PASSWORD", enc1));
        assertThrows(IllegalArgumentException.class, () -> cipher.decrypt(dep1, "OTHER_KEY", enc1));
        assertThrows(IllegalArgumentException.class, () -> cipher.decrypt(dep1, "DB_PASSWORD", "plaintext-value"));
    }

    @Test
    void rejectsWrongKeyLength() {
        String shortKey = Base64.getEncoder().encodeToString(new byte[16]);
        assertThrows(IllegalArgumentException.class, () -> new EnvVarCipher(shortKey));
    }
}
