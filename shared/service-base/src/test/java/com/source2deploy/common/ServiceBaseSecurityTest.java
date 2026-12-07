package com.source2deploy.common;

import com.source2deploy.common.exception.UnauthorizedException;
import com.source2deploy.common.security.CurrentUser;
import com.source2deploy.common.security.CurrentUserArgumentResolver;
import com.source2deploy.common.security.JwtClaimExtractor;
import com.source2deploy.common.security.PrincipalResolver;
import com.source2deploy.common.security.UserPrincipal;
import com.source2deploy.security.GatewayHop;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.context.request.ServletWebRequest;

import java.lang.reflect.Method;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ServiceBaseSecurityTest {

    @AfterEach
    void cleanup() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void shouldExtractPrincipalFromJwtToken() {
        Jwt jwt = new Jwt(
                "token-value",
                Instant.now(),
                Instant.now().plusSeconds(300),
                Map.of("alg", "RS256"),
                Map.of(
                        "sub", "user-123",
                        "preferred_username", "luongt",
                        "roles", List.of("ADMIN", "USER"),
                        "permissions", List.of("deployment:create", "source:read"),
                        "scope", "deployment:create source:read",
                        "token_use", "access"
                )
        );
        JwtAuthenticationToken auth = new JwtAuthenticationToken(
                jwt, List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        SecurityContextHolder.getContext().setAuthentication(auth);

        PrincipalResolver resolver = new PrincipalResolver();
        UserPrincipal principal = resolver.resolve(new MockHttpServletRequest());

        assertTrue(principal.authenticated());
        assertEquals("user-123", principal.subject());
        assertEquals("luongt", principal.username());
        assertTrue(principal.isAdmin());
        assertTrue(principal.hasPermission("deployment:create"));
        assertFalse(principal.hasPermission("unknown:perm"));
        assertEquals("user-123", JwtClaimExtractor.fromJwt(jwt).subject());
    }

    @Test
    void shouldResolvePrincipalFromGatewayHopHeaders() {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader(GatewayHop.SUBJECT_HEADER, "gw-user-42");
        req.addHeader(PrincipalResolver.ROLES_HEADER, "USER");
        req.addHeader(PrincipalResolver.PERMISSIONS_HEADER, "project:read, deployment:create");

        PrincipalResolver resolver = new PrincipalResolver();
        UserPrincipal principal = resolver.resolve(req);

        assertTrue(principal.authenticated());
        assertEquals("gw-user-42", principal.subject());
        assertEquals("GATEWAY_HOP", principal.tokenType());
        assertTrue(principal.hasRole("USER"));
        assertTrue(principal.hasPermission("deployment:create"));
    }

    @Test
    void shouldRejectAnonymousWhenCurrentUserRequiredIsTrue() throws Exception {
        CurrentUserArgumentResolver argResolver = new CurrentUserArgumentResolver(new PrincipalResolver());
        Method method = DummyController.class.getDeclaredMethod("protectedEndpoint", UserPrincipal.class);
        MethodParameter param = new MethodParameter(method, 0);

        assertTrue(argResolver.supportsParameter(param));
        ServletWebRequest webRequest = new ServletWebRequest(new MockHttpServletRequest());

        assertThrows(UnauthorizedException.class,
                () -> argResolver.resolveArgument(param, null, webRequest, null));
    }

    static class DummyController {
        void protectedEndpoint(@CurrentUser(required = true) UserPrincipal user) {}
    }
}
