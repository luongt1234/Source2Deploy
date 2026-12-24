package com.source2deploy.event.build;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.manifest.ManifestSource;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;

/** A detached Ed25519 signature covers exact statement bytes, including the OCI subject and CycloneDX hash. */
public record ImageEvidence(byte[] statement, byte[] signature) {
    public static final String SCANNER = "aquasec/trivy@sha256:6c905f47039ccead7e05e9c452b9a880e02d5a410d7eb6b70fa71fd9f7f54a36";
    public static final String POLICY = "isolated-trivy-high-critical-unknown-v1";

    public record Bundle(ImageEvidence evidence, byte[] sbom) {}
    public record Origin(UUID buildJobId, BuildGroupRef group, ManifestSource source) {}
    public record Statement(Origin origin, String image, String builder, String scanner, String policy,
                            long scannedAt, long databaseUpdatedAt, String sbomSha256) {}

    public static String hash(byte[] bytes) throws GeneralSecurityException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    public static ImageEvidence sign(ObjectMapper mapper, Statement value, PrivateKey key)
            throws IOException, GeneralSecurityException {
        var bytes = mapper.writeValueAsBytes(value);
        var signer = Signature.getInstance("Ed25519");
        signer.initSign(key);
        signer.update(bytes);
        return new ImageEvidence(bytes, signer.sign());
    }

    public Statement verify(ObjectMapper mapper, Origin expected, String image, byte[] sbom, PublicKey key, Instant now)
            throws IOException, GeneralSecurityException {
        var verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(key);
        verifier.update(statement);
        if (!verifier.verify(signature)) throw new GeneralSecurityException("Invalid signature");
        var value = mapper.readValue(statement, Statement.class);
        long time = now.getEpochSecond();
        if (!expected.equals(value.origin()) || !image.equals(value.image()) || !"isolated".equals(value.builder())
                || !SCANNER.equals(value.scanner()) || !POLICY.equals(value.policy())
                || value.scannedAt() > time + 60 || value.scannedAt() < time - 86400
                || value.databaseUpdatedAt() > value.scannedAt() + 60 || value.databaseUpdatedAt() < time - 172800
                || !hash(sbom).equals(value.sbomSha256()))
            throw new GeneralSecurityException("Invalid image evidence");
        requireInventory(mapper, sbom);
        return value;
    }

    public static void requireInventory(ObjectMapper mapper, byte[] sbom) throws IOException, GeneralSecurityException {
        var report = mapper.readTree(sbom);
        var components = report.path("components");
        if (!"CycloneDX".equals(report.path("bomFormat").asText()) || !components.isArray() || components.isEmpty()
                || !report.path("vulnerabilities").isEmpty())
            throw new GeneralSecurityException("Invalid or rejected inventory");
        for (var item : components) {
            if (item.path("name").asText().isBlank()) throw new GeneralSecurityException("Invalid component");
        }
    }
}
