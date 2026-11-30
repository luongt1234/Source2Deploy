package com.source2deploy.auth.domain.model;

import java.util.Objects;

public final class Permission {
    private final long id;
    private final String name;
    private final String description;

    public Permission(long id, String name, String description) {
        this.id = id;
        this.name = name;
        this.description = description;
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

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof Permission permission)) {
            return false;
        }
        return id == permission.id
                && Objects.equals(name, permission.name)
                && Objects.equals(description, permission.description);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, name, description);
    }

    @Override
    public String toString() {
        return "Permission[id=" + id + ", name=" + name + ", description=" + description + "]";
    }
}
