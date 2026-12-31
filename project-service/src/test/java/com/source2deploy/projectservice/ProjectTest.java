package com.source2deploy.projectservice;

import com.source2deploy.projectservice.domain.model.Project;
import com.source2deploy.projectservice.domain.model.ProjectStatus;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pure domain unit test - executes without Spring context.
 */
class ProjectTest {

    @Test
    void shouldCreateValidProjectWithOwnerAndDescription() {
        Project project = Project.create(
                "user-123",
                "My Service",
                "Core order processing service",
                "https://github.com/myorg/myservice.git",
                "develop",
                null
        );

        assertNotNull(project.getId());
        assertEquals("user-123", project.getOwnerSubject());
        assertEquals("My Service", project.getName());
        assertEquals("Core order processing service", project.getDescription());
        assertEquals(ProjectStatus.ACTIVE, project.getStatus());
        assertEquals("develop", project.getDefaultBranch());
        assertTrue(project.isOwnedBy("user-123"));
        assertFalse(project.isOwnedBy("other-user"));
    }

    @Test
    void shouldUpdateDetailsAndArchiveIdempotently() {
        Project project = Project.create(
                "owner-1",
                "Initial Name",
                "Initial desc",
                "https://github.com/myorg/app.git",
                null,
                null
        );
        assertEquals("main", project.getDefaultBranch());

        project.updateDetails("Renamed App", "Updated desc", "release/v2");
        assertEquals("Renamed App", project.getName());
        assertEquals("Updated desc", project.getDescription());
        assertEquals("release/v2", project.getDefaultBranch());

        assertTrue(project.archive());
        assertTrue(project.isArchived());
        assertEquals(ProjectStatus.ARCHIVED, project.getStatus());
        // Archiving twice is idempotent and reports no state transition
        assertFalse(project.archive());
    }

    @Test
    void shouldRejectInvalidOwnerNameUrlOrBranch() {
        assertThrows(IllegalArgumentException.class, () ->
                Project.create(" ", "Valid", null, "https://github.com/org/repo.git", "main", null));
        assertThrows(IllegalArgumentException.class, () ->
                Project.create("owner", "a", null, "https://github.com/org/repo.git", "main", null));
        assertThrows(IllegalArgumentException.class, () ->
                Project.create("owner", "Invalid", null, "http://invalidsite.com/repo", "main", null));
        assertThrows(IllegalArgumentException.class, () ->
                Project.create("owner", "BadBranch", null, "https://github.com/org/repo.git", "--exec", null));
    }
}
