package com.source2deploy.common.security;

import java.util.Set;

/**
 * Đại diện chuẩn cho danh tính người dùng đang gọi API (bóc từ JWT hoặc Gateway hop headers).
 */
public record UserPrincipal(
        String subject,
        String username,
        Set<String> roles,
        Set<String> permissions,
        Set<String> scopes,
        String tokenType,
        boolean authenticated
) {
    public static UserPrincipal anonymous() {
        return new UserPrincipal("anonymous", "anonymous", Set.of(), Set.of(), Set.of(), "NONE", false);
    }

    public boolean hasRole(String role) {
        if (role == null || role.isBlank()) return false;
        String normalized = role.startsWith("ROLE_") ? role.substring(5) : role;
        return roles.contains(normalized) || roles.contains("ROLE_" + normalized);
    }

    public boolean hasPermission(String permission) {
        return permission != null && (permissions.contains(permission) || scopes.contains(permission));
    }

    public boolean isAdmin() {
        return hasRole("ADMIN");
    }
}
