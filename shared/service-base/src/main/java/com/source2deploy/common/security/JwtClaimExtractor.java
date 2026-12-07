package com.source2deploy.common.security;

import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Tiện ích bóc claims (subject, username, roles, permissions, scopes) từ Spring Security OAuth2 {@link Jwt}.
 */
public final class JwtClaimExtractor {

    private JwtClaimExtractor() {}

    public static UserPrincipal fromJwtAuthentication(JwtAuthenticationToken token) {
        if (token == null || token.getToken() == null || !token.isAuthenticated()) {
            return UserPrincipal.anonymous();
        }
        return fromJwt(token.getToken());
    }

    public static UserPrincipal fromJwt(Jwt jwt) {
        if (jwt == null) {
            return UserPrincipal.anonymous();
        }
        String sub = jwt.getSubject();
        if (sub == null || sub.isBlank()) {
            return UserPrincipal.anonymous();
        }
        String username = firstNonBlank(
                jwt.getClaimAsString("preferred_username"),
                jwt.getClaimAsString("username"),
                sub
        );
        Set<String> roles = extractStringSet(jwt.getClaims().get("roles"));
        Set<String> permissions = extractStringSet(jwt.getClaims().get("permissions"));
        Set<String> scopes = extractScopes(jwt);
        String tokenUse = firstNonBlank(jwt.getClaimAsString("token_use"), "access");

        return new UserPrincipal(
                sub,
                username,
                Collections.unmodifiableSet(roles),
                Collections.unmodifiableSet(permissions),
                Collections.unmodifiableSet(scopes),
                tokenUse,
                true
        );
    }

    private static Set<String> extractScopes(Jwt jwt) {
        Set<String> result = new LinkedHashSet<>();
        Object scopeClaim = jwt.getClaims().get("scope");
        if (scopeClaim instanceof String s && !s.isBlank()) {
            for (String part : s.split("\\s+")) {
                if (!part.isBlank()) result.add(part.trim());
            }
        } else {
            result.addAll(extractStringSet(scopeClaim));
        }
        result.addAll(extractStringSet(jwt.getClaims().get("scp")));
        return result;
    }

    private static Set<String> extractStringSet(Object raw) {
        Set<String> result = new LinkedHashSet<>();
        if (raw instanceof Collection<?> col) {
            for (Object item : col) {
                if (item instanceof String s && !s.isBlank()) {
                    result.add(s.trim());
                }
            }
        }
        return result;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return null;
    }
}
