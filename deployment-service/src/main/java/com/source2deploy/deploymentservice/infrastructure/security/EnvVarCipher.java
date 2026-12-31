package com.source2deploy.deploymentservice.infrastructure.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

/**
 * Envelope AES-256-GCM cipher for legacy single-app deployment environment variables so
 * plaintext secret values are never persisted in deployment_env_vars.
 * Each encryption uses a fresh 96-bit IV and binds AAD to (deploymentId, varKey).
 */
@Component
public class EnvVarCipher {

    public static final String ALGORITHM = "AES-256-GCM";
    private static final String PREFIX = "v1:";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKey secretKey;
    private final SecureRandom random = new SecureRandom();

    public EnvVarCipher(@Value("${deployment.secrets.encryption-key:}") String configuredBase64Key) {
        if (configuredBase64Key != null && !configuredBase64Key.isBlank()) {
            byte[] decoded = Base64.getDecoder().decode(configuredBase64Key.trim());
            if (decoded.length != 32) {
                throw new IllegalArgumentException("deployment.secrets.encryption-key must decode to 32 bytes (AES-256)");
            }
            this.secretKey = new SecretKeySpec(decoded, "AES");
        } else {
            this.secretKey = generateEphemeralKey();
        }
    }

    public String encrypt(UUID deploymentId, String varKey, String plaintext) {
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(aad(deploymentId, varKey));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + ciphertext.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(ciphertext, 0, combined, iv.length, ciphertext.length);
            return PREFIX + Base64.getEncoder().encodeToString(combined);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to encrypt deployment environment variable", ex);
        }
    }

    public String decrypt(UUID deploymentId, String varKey, String encoded) {
        if (encoded == null || !encoded.startsWith(PREFIX)) {
            throw new IllegalArgumentException("Unsupported encrypted env var payload format");
        }
        try {
            byte[] combined = Base64.getDecoder().decode(encoded.substring(PREFIX.length()));
            if (combined.length <= IV_BYTES) {
                throw new IllegalArgumentException("Corrupted encrypted env var payload");
            }
            byte[] iv = new byte[IV_BYTES];
            byte[] ciphertext = new byte[combined.length - IV_BYTES];
            System.arraycopy(combined, 0, iv, 0, IV_BYTES);
            System.arraycopy(combined, IV_BYTES, ciphertext, 0, ciphertext.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, secretKey, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(aad(deploymentId, varKey));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException ex) {
            throw new IllegalArgumentException("Failed to decrypt deployment environment variable", ex);
        }
    }

    private static byte[] aad(UUID deploymentId, String varKey) {
        return (deploymentId + ":" + varKey).getBytes(StandardCharsets.UTF_8);
    }

    private static SecretKey generateEphemeralKey() {
        try {
            KeyGenerator gen = KeyGenerator.getInstance("AES");
            gen.init(256);
            return gen.generateKey();
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("AES-256 unavailable in JVM", ex);
        }
    }
}
