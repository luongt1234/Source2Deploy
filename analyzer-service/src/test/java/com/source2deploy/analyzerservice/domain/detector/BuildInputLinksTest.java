package com.source2deploy.analyzerservice.domain.detector;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BuildInputLinksTest {
    @Test
    void blocksLinksInContextOrOnPathToDockerfileWithoutBlockingSiblingContexts() {
        var index = new RepositoryIndex(Path.of("."), List.of(), 1024, List.of("api/link", "recipes"));
        assertTrue(index.hasLink(".", null));
        assertTrue(index.hasLink("api", null));
        assertTrue(index.hasLink("api/link/app", null));
        assertTrue(index.hasLink("app", "recipes/Dockerfile"));
        assertFalse(index.hasLink("app", "app/Dockerfile"));
    }
}
