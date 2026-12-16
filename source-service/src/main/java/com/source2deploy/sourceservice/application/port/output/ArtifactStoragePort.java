package com.source2deploy.sourceservice.application.port.output;

import com.source2deploy.sourceservice.domain.model.StorageType;

import java.nio.file.Path;
import java.util.UUID;

public interface ArtifactStoragePort {

    StoredArtifact storeArchive(UUID projectId, UUID sourceId, Path sourceDir);

    void deleteArtifact(String storagePath);

    record StoredArtifact(
            StorageType storageType,
            String storagePath,
            String archiveChecksum,
            long sizeBytes
    ) {}
}
