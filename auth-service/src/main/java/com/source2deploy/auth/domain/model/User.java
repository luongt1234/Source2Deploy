package com.source2deploy.auth.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public final class User {
    private final UUID id;
    private final String username;
    private final String email;
    private final String passwordHash;
    private final UUID credentialVersion;
    private final boolean enabled;
    private final boolean emailVerified;
    private final Instant createdAt;
    private final Instant updatedAt;
    private final Set<Role> roles;

    public User(
            UUID id,
            String username,
            String email,
            String passwordHash,
            UUID credentialVersion,
            boolean enabled,
            boolean emailVerified,
            Instant createdAt,
            Instant updatedAt,
            Set<Role> roles) {
        this.id = id;
        this.username = username;
        this.email = email;
        this.passwordHash = passwordHash;
        this.credentialVersion = credentialVersion;
        this.enabled = enabled;
        this.emailVerified = emailVerified;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
        this.roles = Set.copyOf(roles);
    }

    public UUID id() {
        return id;
    }

    public String username() {
        return username;
    }

    public String email() {
        return email;
    }

    public String passwordHash() {
        return passwordHash;
    }

    public UUID credentialVersion() {
        return credentialVersion;
    }

    public boolean enabled() {
        return enabled;
    }

    public boolean emailVerified() {
        return emailVerified;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public Instant updatedAt() {
        return updatedAt;
    }

    public Set<Role> roles() {
        return roles;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof User user)) {
            return false;
        }
        return Objects.equals(id, user.id)
                && Objects.equals(username, user.username)
                && Objects.equals(email, user.email)
                && Objects.equals(passwordHash, user.passwordHash)
                && Objects.equals(credentialVersion, user.credentialVersion)
                && enabled == user.enabled
                && emailVerified == user.emailVerified
                && Objects.equals(createdAt, user.createdAt)
                && Objects.equals(updatedAt, user.updatedAt)
                && Objects.equals(roles, user.roles);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, username, email, passwordHash, credentialVersion,
                enabled, emailVerified, createdAt, updatedAt, roles);
    }

    @Override
    public String toString() {
        return "User[id=" + id + "]";
    }
}
