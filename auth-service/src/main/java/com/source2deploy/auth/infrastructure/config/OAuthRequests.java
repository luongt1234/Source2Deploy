package com.source2deploy.auth.infrastructure.config;

import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.oidc.OidcScopes;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationContext;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationException;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationValidator;

final class OAuthRequests {
    private static final Pattern VERIFIER = Pattern.compile("[A-Za-z0-9._~-]{43,128}");
    private static final Pattern CHALLENGE = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final List<String> TOKEN_PARAMETERS = List.of("grant_type", "code", "code_verifier",
            "redirect_uri", "client_id", "client_secret", "refresh_token", "scope");

    private OAuthRequests() {}

    static Authentication validateTokenForm(HttpServletRequest request) {
        String contentType = request.getContentType();
        if (request.getQueryString() != null || contentType == null || !MediaType.APPLICATION_FORM_URLENCODED_VALUE
                .equalsIgnoreCase(contentType.split(";", 2)[0].trim())) {
            throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_REQUEST);
        }
        if (request.getParameter("client_secret") != null && request.getHeader("Authorization") != null) {
            throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_REQUEST);
        }
        if (!request.getRequestURI().equals(request.getContextPath() + "/oauth2/token")) {
            return null;
        }
        for (String name : TOKEN_PARAMETERS) {
            String[] values = request.getParameterValues(name);
            if (values != null && values.length != 1) {
                throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_REQUEST);
            }
        }
        String verifier = request.getParameter("code_verifier");
        if ("authorization_code".equals(request.getParameter("grant_type"))
                && (verifier == null || !VERIFIER.matcher(verifier).matches())) {
            throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_GRANT);
        }
        if (request.getHeader("DPoP") != null) {
            throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_REQUEST);
        }
        return null; // Continue with Spring's client authentication converters.
    }

    static void validateAuthorization(OAuth2AuthorizationCodeRequestAuthenticationContext context) {
        OAuth2AuthorizationCodeRequestAuthenticationToken request = context.getAuthentication();
        if (request.getRedirectUri() != null && !context.getRegisteredClient()
                .getRedirectUris().contains(request.getRedirectUri())) {
            throw new OAuth2AuthorizationCodeRequestAuthenticationException(
                    new OAuth2Error(OAuth2ErrorCodes.INVALID_REQUEST, "Invalid redirect_uri", null), null);
        }
        OAuth2AuthorizationCodeRequestAuthenticationValidator.DEFAULT_REDIRECT_URI_VALIDATOR.accept(context);
        OAuth2AuthorizationCodeRequestAuthenticationValidator.DEFAULT_SCOPE_VALIDATOR.accept(context);
        var parameters = request.getAdditionalParameters();
        if (parameters.containsKey("response_mode") && !"query".equals(parameters.get("response_mode"))) {
            throw new OAuth2AuthorizationCodeRequestAuthenticationException(
                    new OAuth2Error(OAuth2ErrorCodes.INVALID_REQUEST, "Unsupported response_mode", null), null);
        }
        Object challenge = parameters.get("code_challenge");
        if (!(challenge instanceof String digest) || !CHALLENGE.matcher(digest).matches()
                || !"S256".equals(parameters.get("code_challenge_method"))) {
            reject(context, OAuth2ErrorCodes.INVALID_REQUEST, "A valid S256 challenge is required");
        }
        if (parameters.containsKey("dpop_jkt")) {
            reject(context, OAuth2ErrorCodes.INVALID_REQUEST, "Only bearer access tokens are supported");
        }
        if (request.getScopes().contains(OidcScopes.OPENID)) {
            if (parameters.containsKey("nonce") && !(parameters.get("nonce") instanceof String)) {
                reject(context, OAuth2ErrorCodes.INVALID_REQUEST, "A single nonce is required when supplied");
            }
            if (parameters.containsKey("request")) {
                reject(context, "request_not_supported", "Signed authorization requests are unsupported");
            }
            if (parameters.containsKey("max_age") || parameters.containsKey("id_token_hint")) {
                reject(context, OAuth2ErrorCodes.INVALID_REQUEST, "Unsupported authentication constraint");
            }
            Object prompt = parameters.get("prompt");
            if (prompt != null && !"none".equals(prompt)) {
                var values = Arrays.asList(prompt.toString().split(" "));
                String error = OAuth2ErrorCodes.INVALID_REQUEST;
                if (!values.contains("none")) {
                    if (values.contains("login")) {
                        error = "login_required";
                    } else if (values.contains("consent")) {
                        error = "consent_required";
                    } else if (values.contains("select_account")) {
                        error = "account_selection_required";
                    }
                }
                reject(context, error, "The requested interaction is unsupported");
            }
        }
    }

    private static void reject(OAuth2AuthorizationCodeRequestAuthenticationContext context, String code, String message) {
        OAuth2AuthorizationCodeRequestAuthenticationToken request = context.getAuthentication();
        String redirect = request.getRedirectUri();
        if (redirect == null) {
            redirect = context.getRegisteredClient().getRedirectUris().iterator().next();
        }
        var validated = new OAuth2AuthorizationCodeRequestAuthenticationToken(request.getAuthorizationUri(),
                request.getClientId(), (Authentication) request.getPrincipal(), redirect, request.getState(),
                request.getScopes(), request.getAdditionalParameters());
        throw new OAuth2AuthorizationCodeRequestAuthenticationException(new OAuth2Error(code, message, null), validated);
    }
}
