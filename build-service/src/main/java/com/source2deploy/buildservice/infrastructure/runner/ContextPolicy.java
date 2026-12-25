package com.source2deploy.buildservice.infrastructure.runner;

import com.source2deploy.buildservice.application.port.output.BuildRunner.Failure;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import java.util.Locale;
import java.util.Set;

/** Apply before materializing files, irrespective of Dockerfile-specific ignore rules. */
final class ContextPolicy {
    private static final Set<String> PRIVATE = Set.of(
            ".git", ".ssh", ".aws", ".gnupg", ".kube", ".docker", ".azure", ".vault-token",
            ".npmrc", ".pypirc", ".netrc", ".git-credentials", ".htpasswd", ".envrc",
            "id_rsa", "id_dsa", "id_ecdsa", "id_ed25519", "credentials.json", "service-account.json",
            "auth-secrets", "gateway-secrets", "secrets", "settings-security.xml");

    private static final Pattern KEY_HEADER = Pattern.compile("-----BEGIN (?:[A-Z0-9]{1,16} ){0,3}PRIVATE KEY-----");

    private ContextPolicy() {}

    // Reject PEM keys even when the repository renamed a credential to a regular source file.
    static void copy(InputStream source, Path target) throws IOException {
        byte[] buffer = new byte[32768];
        String tail = "";
        try (var output = Files.newOutputStream(target, java.nio.file.StandardOpenOption.CREATE_NEW)) {
            for (int n; (n = source.read(buffer)) != -1;) {
                String block = tail + new String(buffer, 0, n, StandardCharsets.ISO_8859_1);
                if (KEY_HEADER.matcher(block).find()) throw new Failure("SENSITIVE_BUILD_INPUT", false);
                tail = block.substring(Math.max(0, block.length() - 96));
                output.write(buffer, 0, n);
            }
        }
    }

    static boolean excluded(Path relative) {
        for (Path part : relative) {
            String name = part.toString().toLowerCase(Locale.ROOT).replaceFirst("[. ]+$", "");
            if (PRIVATE.contains(name) || name.equals(".env") || name.startsWith(".env.")
                    || name.endsWith(".env") || name.matches(".*[.](pem|key|p12|pfx|jks|keystore|pkcs12)"))
                return true;
        }
        return false;
    }
}
