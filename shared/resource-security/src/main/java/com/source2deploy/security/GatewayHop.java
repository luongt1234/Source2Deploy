package com.source2deploy.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.List;

public final class GatewayHop {
    public static final String KEY_HEADER = "X-S2D-Gateway-Key";
    public static final String SUBJECT_HEADER = "X-S2D-User-Subject";
    public static final String ROLES_HEADER = "X-S2D-User-Roles";
    public static final String PERMISSIONS_HEADER = "X-S2D-User-Permissions";
    public static final String LEGACY_USER_HEADER = "X-User-Id";

    private final String key;

    private GatewayHop(String key) {
        this.key = key;
    }

    public static GatewayHop load(String keyFile) {
        return new GatewayHop(keyFile.isBlank() ? "" : readKey(keyFile));
    }

    public static String readKey(String keyFile) {
        try {
            String key = Files.readString(Path.of(keyFile)).strip();
            if (!key.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("The Gateway key must contain 64 lowercase hexadecimal characters");
            }
            return key;
        } catch (IOException ex) {
            throw new IllegalStateException("Could not read the internal Gateway key file", ex);
        }
    }

    public boolean permits(List<String> headerValues) {
        return !key.isEmpty() && headerValues.size() == 1
                && MessageDigest.isEqual(key.getBytes(StandardCharsets.US_ASCII),
                        headerValues.getFirst().getBytes(StandardCharsets.UTF_8));
    }
}
