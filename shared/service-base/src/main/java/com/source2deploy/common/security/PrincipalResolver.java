package com.source2deploy.common.security;

import com.source2deploy.security.GatewayHop;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Giải mã {@link UserPrincipal} thống nhất từ JWT token (khi gọi trực tiếp Resource Server)
 * hoặc từ Gateway hop headers ({@code X-S2D-User-Subject}) khi đi qua API Gateway.
 */
public class PrincipalResolver {

    public static final String ROLES_HEADER = "X-S2D-User-Roles";
    public static final String PERMISSIONS_HEADER = "X-S2D-User-Permissions";
    public static final String LEGACY_USER_HEADER = "X-User-Id";

    public UserPrincipal resolve(HttpServletRequest request) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof JwtAuthenticationToken jwtAuth && jwtAuth.isAuthenticated()) {
            return JwtClaimExtractor.fromJwtAuthentication(jwtAuth);
        }

        if (request != null) {
            String subject = firstNonBlank(
                    request.getHeader(GatewayHop.SUBJECT_HEADER),
                    request.getHeader(LEGACY_USER_HEADER)
            );
            if (subject != null) {
                Set<String> roles = parseCsvHeader(request.getHeader(ROLES_HEADER));
                Set<String> permissions = parseCsvHeader(request.getHeader(PERMISSIONS_HEADER));
                return new UserPrincipal(
                        subject,
                        subject,
                        Collections.unmodifiableSet(roles),
                        Collections.unmodifiableSet(permissions),
                        Set.of(),
                        "GATEWAY_HOP",
                        true
                );
            }
        }

        if (auth != null && auth.isAuthenticated() && !"anonymousUser".equals(auth.getName())) {
            Set<String> roles = new LinkedHashSet<>();
            Set<String> permissions = new LinkedHashSet<>();
            for (GrantedAuthority authority : auth.getAuthorities()) {
                String val = authority.getAuthority();
                if (val.startsWith("ROLE_")) {
                    roles.add(val.substring(5));
                } else if (val.startsWith("PERM_")) {
                    permissions.add(val.substring(5));
                }
            }
            return new UserPrincipal(
                    auth.getName(),
                    auth.getName(),
                    Collections.unmodifiableSet(roles),
                    Collections.unmodifiableSet(permissions),
                    Set.of(),
                    "SECURITY_CONTEXT",
                    true
            );
        }

        return UserPrincipal.anonymous();
    }

    private Set<String> parseCsvHeader(String header) {
        if (header == null || header.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(header.split(","))
                .map(String::trim)
                .filter(s -> !s.isBlank())
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return null;
    }
}
