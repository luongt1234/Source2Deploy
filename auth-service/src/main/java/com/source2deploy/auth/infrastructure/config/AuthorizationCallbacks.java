package com.source2deploy.auth.infrastructure.config;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationException;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.web.DefaultRedirectStrategy;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;

/** Formats Spring's validated authorization response with the RFC 9207 issuer. */
final class AuthorizationCallbacks implements AuthenticationSuccessHandler, AuthenticationFailureHandler {
    private final String issuer;
    private final RegisteredClientRepository clients;
    private final DefaultRedirectStrategy redirects = new DefaultRedirectStrategy();

    AuthorizationCallbacks(String issuer, RegisteredClientRepository clients) {
        this.issuer = issuer;
        this.clients = clients;
    }

    @Override
    public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response,
                                        Authentication authentication) throws IOException {
        var result = (OAuth2AuthorizationCodeRequestAuthenticationToken) authentication;
        var uri = callback(result);
        parameter(uri, "code", result.getAuthorizationCode().getTokenValue());
        redirects.sendRedirect(request, response, uri.build(true).toUriString());
    }

    @Override
    public void onAuthenticationFailure(HttpServletRequest request, HttpServletResponse response,
                                        AuthenticationException exception) throws IOException {
        var failure = (OAuth2AuthorizationCodeRequestAuthenticationException) exception;
        var result = failure.getAuthorizationCodeRequestAuthentication();
        if (result == null || result.getRedirectUri() == null) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST);
            return;
        }
        var client = clients.findByClientId(result.getClientId());
        if (client == null || !client.getRedirectUris().contains(result.getRedirectUri())) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST);
            return;
        }
        OAuth2Error error = failure.getError();
        var uri = callback(result);
        parameter(uri, "error", error.getErrorCode());
        parameter(uri, "error_description", error.getDescription());
        parameter(uri, "error_uri", error.getUri());
        redirects.sendRedirect(request, response, uri.build(true).toUriString());
    }

    private UriComponentsBuilder callback(OAuth2AuthorizationCodeRequestAuthenticationToken result) {
        var uri = UriComponentsBuilder.fromUri(URI.create(result.getRedirectUri()));
        parameter(uri, "iss", issuer);
        parameter(uri, "state", result.getState());
        return uri;
    }

    private static void parameter(UriComponentsBuilder uri, String name, String value) {
        if (value != null) {
            uri.queryParam(name, UriUtils.encode(value, StandardCharsets.UTF_8));
        }
    }
}
