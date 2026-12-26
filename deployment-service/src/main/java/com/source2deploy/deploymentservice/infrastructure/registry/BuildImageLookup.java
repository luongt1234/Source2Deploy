package com.source2deploy.deploymentservice.infrastructure.registry;

import com.source2deploy.common.registry.RegistryAccess;
import com.source2deploy.deploymentservice.domain.model.ReleaseGroup;
import com.source2deploy.event.build.BuildGroupRef;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;

/** Read-only checks against the configured registry. Never follow links or contact a host from a build result. */
@Component
public class BuildImageLookup {
    private final URI endpoint;
    private final String prefix;
    private final String trusted;
    private final Path trust;
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    public BuildImageLookup(String registry, String prefix, String trusted) {
        this(registry, prefix, trusted, "");
    }

    @Autowired
    public BuildImageLookup(@Value("${BUILD_REGISTRY:}") String registry,
                            @Value("${BUILD_REPOSITORY_PREFIX:source2deploy}") String prefix,
                            @Value("${RELEASE_BUILD_TRUSTED_SOURCE:}") String trusted,
                            @Value("${BUILD_REGISTRY_TRUST_DIR:}") String trustDir) {
        this.endpoint = URI.create(registry);
        this.prefix = prefix;
        this.trusted = trusted;
        this.trust = trustDir == null || trustDir.isBlank() ? null : Path.of(trustDir).normalize();
    }

    public boolean trusted(ReleaseGroup group) {
        return BuildGroupRef.trusted(trusted,group.projectId(),group.commitHash());
    }

    public boolean available(ReleaseGroup group, ReleaseGroup.Child image) {
        if (group == null || image == null || group.projectId() == null) return false;
        if (endpoint.getHost()==null || endpoint.getUserInfo()!=null || endpoint.getQuery()!=null
                || endpoint.getFragment()!=null || !Set.of("","/").contains(endpoint.getPath())
                || !("https".equals(endpoint.getScheme()) || "http".equals(endpoint.getScheme())
                    && Set.of("localhost","127.0.0.1","[::1]").contains(endpoint.getHost()))) return false;
        try {
            var ref = new BuildGroupRef(group.id(),image.serviceKey(),group.manifestVersion(),group.fetchCommandId());
            var path = ref.repository(prefix,group.projectId());
            var digest = image.imageDigest();
            if (!(endpoint.getAuthority()+"/"+path).equals(image.imageRepository())
                    || digest==null || !digest.matches("sha256:[a-f0-9]{64}")) return false;
            if (trust != null) {
                if (!trust.isAbsolute()) return false;
                var token = RegistryAccess.credentials(endpoint, trust.resolve(group.projectId() + ".basic"));
                return RegistryAccess.matches(client, endpoint, path, digest, digest, token, Duration.ofSeconds(2));
            }
            var request = HttpRequest.newBuilder(endpoint.resolve("/v2/"+path+"/manifests/"+digest))
                    .timeout(Duration.ofSeconds(2)).method("HEAD",HttpRequest.BodyPublishers.noBody())
                    .header("Accept","application/vnd.oci.image.manifest.v1+json, application/vnd.docker.distribution.manifest.v2+json")
                    .build();
            var response = client.send(request,HttpResponse.BodyHandlers.discarding());
            return response.statusCode()==200 && digest.equals(response.headers().firstValue("Docker-Content-Digest").orElse(null));
        } catch (IOException | IllegalArgumentException ex) {
            return false;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
