package com.source2deploy.auth.domain.model;

import java.util.Objects;
import java.util.Set;

public final class Role {
    private final long id;
    private final String name;
    private final String description;
    private final Set<Permission> permissions;

    public Role(long id, String name, String description, Set<Permission> permissions) {
        this.id = id;
        this.name = name;
        this.description = description;
        this.permissions = Set.copyOf(permissions);
    }

    public long id() {
        return id;
    }

    public String name() {
        return name;
    }

    public String description() {
        return description;
    }

    public Set<Permission> permissions() {
        return permissions;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof Role role)) {
            return false;
        }
        return id == role.id
                && Objects.equals(name, role.name)
                && Objects.equals(description, role.description)
                && Objects.equals(permissions, role.permissions);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, name, description, permissions);
    }

    @Override
    public String toString() {
        return "Role[id=" + id + ", name=" + name + ", description=" + description + ", permissions=" + permissions + "]";
    }
}
