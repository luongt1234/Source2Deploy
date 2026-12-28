package com.source2deploy.infrastructureservice.sandbox;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.common.registry.RegistryAccess;
import com.source2deploy.event.build.BuildGroupRef;
import com.source2deploy.event.build.ImageEvidence;
import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent;
import com.source2deploy.event.manifest.ManifestSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;

@Component
@ConditionalOnProperty(name = "release.sandbox.enabled", havingValue = "true")
class SandboxImages {
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final ObjectMapper json;
    private final JdbcTemplate db;
    private final URI registry;
    private final Path evidence;
    private final Path trust;

    SandboxImages(JdbcTemplate db, ObjectMapper mapper,
                  @Value("${release.sandbox.registry:localhost:5000/source2deploy}") String repository,
                  @Value("${release.sandbox.registry-scheme:https}") String scheme,
                  @Value("${release.sandbox.evidence-dir:}") String evidence,
                  @Value("${release.sandbox.trust-dir:}") String trust) {
        this.db = db;
        this.json = mapper.copy().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.registry = URI.create(scheme + "://" + repository);
        if (registry.getHost() == null || registry.getUserInfo() != null || registry.getQuery() != null
                || registry.getFragment() != null || !registry.getPath().matches("/[a-z0-9]+([._-][a-z0-9]+)*"))
            throw new IllegalArgumentException("Invalid sandbox registry");
        this.evidence = Path.of(evidence).normalize();
        this.trust = Path.of(trust).normalize();
    }

    void verify(GroupInfrastructureRequestedEvent cmd) {
        if (!evidence.isAbsolute() || !trust.isAbsolute() || evidence.startsWith(trust) || trust.startsWith(evidence))
            throw rejected();
        var seenSnapshots = new java.util.HashMap<java.util.UUID, ManifestSource>();
        for (var entry : cmd.workloads().entrySet()) {
            var origin = entry.getValue().origin();
            if (origin == null || origin.buildJobId() == null || origin.source() == null
                    || !cmd.projectId().equals(origin.source().projectId())) throw rejected();
            var existing = seenSnapshots.putIfAbsent(origin.source().sourceSnapshotId(), origin.source());
            if (existing != null && !existing.equals(origin.source())) throw rejected();
            var group = new BuildGroupRef(cmd.releaseGroupId(), entry.getKey(), cmd.manifestVersion(), origin.source().sourceSnapshotId());
            if (!group.equals(origin.group())) throw rejected();
            verifyImage(cmd, entry.getKey(), origin);
        }
    }

    private void verifyImage(GroupInfrastructureRequestedEvent cmd, String service, ImageEvidence.Origin origin) {
        String image = cmd.images().get(service);
        var repository = origin.group().repository(registry.getPath().substring(1), cmd.projectId());
        if (!image.startsWith(registry.getAuthority() + "/" + repository + "@")) throw rejected();
        var digest = image.substring(image.indexOf('@') + 1);
        var tag = BuildGroupRef.tag(origin.source().commitHash(), origin.buildJobId());
        ImageEvidence.Statement statement;
        String fingerprint;
        try {
            var file = evidence.resolve(cmd.projectId().toString()).resolve(origin.buildJobId() + ".json");
            if (Files.size(file) > 24 * 1024 * 1024) throw rejected();
            var bundle = json.readValue(file.toFile(), ImageEvidence.Bundle.class);
            var key = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(
                    Files.readAllBytes(trust.resolve(cmd.projectId() + ".pub"))));
            fingerprint = ImageEvidence.hash(bundle.evidence().statement());
            // Do not evict an already prepared workload just because its original scan has aged.
            var previous = db.queryForList("""
                    select h.verified_at from sandbox_image_holds h join sandbox_commands c using (command_id)
                    where h.command_id=? and h.service_key=? and h.statement_sha256=? and c.status='PREPARED'
                    """, java.sql.Timestamp.class, cmd.commandId(), service, fingerprint);
            var asOf = previous.isEmpty() ? Instant.now() : previous.getFirst().toInstant();
            statement = bundle.evidence().verify(json, origin, image, bundle.sbom(), key, asOf);
        } catch (IOException | GeneralSecurityException | IllegalArgumentException | NullPointerException invalid) {
            throw rejected();
        }
        String token;
        try {
            token = RegistryAccess.credentials(registry, trust.resolve(cmd.projectId() + ".basic"));
        } catch (IOException invalid) {
            throw new SandboxPolicy.Denied("REGISTRY_DENIED");
        }
        try {
            if (!RegistryAccess.matches(client, registry, repository, digest, digest, token)
                    || !RegistryAccess.matches(client, registry, repository, tag, digest, token))
                throw new SandboxPolicy.Denied("REGISTRY_DENIED");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new SandboxUnavailable();
        } catch (IOException unavailable) {
            throw new SandboxUnavailable();
        }

        db.update("""
                insert into sandbox_image_holds(command_id,service_key,image_ref,build_job_id,registry_tag,
                    statement_sha256,sbom_sha256) values (?,?,?,?,?,?,?)
                on conflict (command_id, service_key) do update set statement_sha256=excluded.statement_sha256,
                    sbom_sha256=excluded.sbom_sha256,verified_at=now()
                where sandbox_image_holds.statement_sha256<>excluded.statement_sha256
                """,cmd.commandId(),service,image,origin.buildJobId(),tag,fingerprint,statement.sbomSha256());
    }

    private SandboxPolicy.Denied rejected() {
        return new SandboxPolicy.Denied("IMAGE_REJECTED");
    }
}
