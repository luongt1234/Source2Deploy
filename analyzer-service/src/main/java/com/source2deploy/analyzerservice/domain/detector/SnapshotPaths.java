package com.source2deploy.analyzerservice.domain.detector;

import com.source2deploy.analyzerservice.domain.model.PlanningException;

import java.util.ArrayDeque;

final class SnapshotPaths {
    private SnapshotPaths() {}

    static String parent(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "." : path.substring(0, slash);
    }

    static String name(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    static boolean contains(String dir, String file) {
        return dir.equals(".") || file.equals(dir) || file.startsWith(dir + "/");
    }

    static String resolve(String base, String relative) {
        if (relative == null || relative.isBlank() || relative.startsWith("/") || relative.contains("\\")
                || relative.chars().anyMatch(Character::isISOControl)) {
            throw new PlanningException("BUILD_PATH_INVALID", "Expected a relative snapshot path");
        }
        if (relative.contains("$")) {
            throw new PlanningException("BUILD_CONTEXT_AMBIGUOUS", "Confirm unresolved build variables");
        }
        if (relative.contains(":"))
            throw new PlanningException("BUILD_PATH_INVALID", "Expected a relative snapshot path");
        var parts = new ArrayDeque<String>();
        for (String part : (base + "/" + relative).split("/")) {
            if (part.isEmpty() || part.equals(".")) continue;
            if (part.equals("..")) {
                if (parts.isEmpty()) throw new PlanningException("BUILD_PATH_INVALID", "Path escapes snapshot");
                parts.removeLast();
            } else {
                parts.addLast(part);
            }
        }
        return parts.isEmpty() ? "." : String.join("/", parts);
    }
}
