package com.source2deploy.auth.infrastructure.config;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import com.source2deploy.auth.application.service.Accounts;
import com.source2deploy.security.AccessTokens;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.oidc.OidcScopes;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.oauth2.server.authorization.authentication.ClientSecretAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.config.annotation.web.configuration.OAuth2AuthorizationServerConfiguration;
import org.springframework.security.oauth2.server.authorization.config.annotation.web.configurers.OAuth2AuthorizationServerConfigurer;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.authentication.DelegatingAuthenticationEntryPoint;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.util.matcher.AndRequestMatcher;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.security.web.util.matcher.MediaTypeRequestMatcher;
import org.springframework.security.web.util.matcher.NegatedRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

@Configuration(proxyBeanMethods = false)
class AuthorizationServerConfig {
    @Bean
    @Order(1)
    SecurityFilterChain authorizationEndpoints(HttpSecurity http, TokenTransactions tokens, AttemptLimits limits,
            AuthSettings settings, RegisteredClientRepository clients)
            throws Exception {
        var server = OAuth2AuthorizationServerConfigurer.authorizationServer();
        var callbacks = new AuthorizationCallbacks(settings.issuer(), clients);
        var bearer = new DefaultBearerTokenResolver();
        var userInfo = new AntPathRequestMatcher("/userinfo");
        var unsupported = new OrRequestMatcher(new AntPathRequestMatcher("/oauth2/device_authorization"),
                new AntPathRequestMatcher("/oauth2/device_verification"));
        var endpoints = new AndRequestMatcher(server.getEndpointsMatcher(), new NegatedRequestMatcher(unsupported));
        return http.securityMatcher(endpoints)
                .with(server, oauth -> oauth
                        .clientAuthentication(client -> client.authenticationConverter(OAuthRequests::validateTokenForm)
                                .authenticationProviders(providers ->
                                providers.forEach(provider -> {
                                    if (provider instanceof ClientSecretAuthenticationProvider secrets) {
                                        secrets.setPasswordEncoder(new DelegatingPasswordEncoder("bcrypt",
                                                Map.of("bcrypt", new BCryptPasswordEncoder(12))));
                                    }
                                })))
                        .authorizationEndpoint(endpoint -> endpoint.authorizationResponseHandler(callbacks)
                                .errorResponseHandler(callbacks).authenticationProviders(providers ->
                                providers.forEach(provider -> {
                                    if (provider instanceof OAuth2AuthorizationCodeRequestAuthenticationProvider code) {
                                        code.setAuthenticationValidator(OAuthRequests::validateAuthorization);
                                    }
                                })))
                        .authorizationServerMetadataEndpoint(metadata -> metadata
                                .authorizationServerMetadataCustomizer(builder -> builder.claims(this::metadata)))
                        .tokenEndpoint(endpoint -> endpoint.authenticationProviders(tokens::wrap))
                        .tokenRevocationEndpoint(endpoint -> endpoint.authenticationProviders(tokens::wrap))
                        .tokenIntrospectionEndpoint(endpoint -> endpoint.authenticationProvider(tokens.introspectionPolicy()))
                        .oidc(oidc -> oidc.providerConfigurationEndpoint(endpoint -> endpoint
                                .providerConfigurationCustomizer(builder -> builder.claims(claims -> {
                                    metadata(claims);
                                    claims.put("request_uri_parameter_supported", false);
                                    claims.put("request_parameter_supported", false);
                                })))))
                .authorizeHttpRequests(authorize -> authorize.anyRequest().authenticated())
                .cors(Customizer.withDefaults())
                .addFilterAfter(limits.forOAuth(), CsrfFilter.class)
                .exceptionHandling(errors -> errors.authenticationEntryPoint(browserLoginEntryPoint()))
                .oauth2ResourceServer(resource -> resource.bearerTokenResolver(request ->
                        userInfo.matches(request) ? bearer.resolve(request) : null).jwt(Customizer.withDefaults()))
                .build();
    }

    private void metadata(Map<String, Object> claims) {
        claims.remove("device_authorization_endpoint");
        claims.remove("dpop_signing_alg_values_supported");
        claims.put("tls_client_certificate_bound_access_tokens", false);
        claims.put("authorization_response_iss_parameter_supported", true);
        claims.put("response_modes_supported", List.of("query"));
        claims.put("grant_types_supported", List.of("authorization_code", "refresh_token"));
        claims.put("token_endpoint_auth_methods_supported", List.of("none", "client_secret_post", "client_secret_basic"));
        var confidentialMethods = List.of("client_secret_post", "client_secret_basic");
        claims.put("introspection_endpoint_auth_methods_supported", confidentialMethods);
        claims.put("revocation_endpoint_auth_methods_supported", confidentialMethods);
        claims.put("scopes_supported", OAuthPersistence.SCOPES.stream().sorted().toList());
    }

    private AuthenticationEntryPoint browserLoginEntryPoint() {
        var html = new MediaTypeRequestMatcher(MediaType.TEXT_HTML);
        var login = new AndRequestMatcher(new AntPathRequestMatcher("/oauth2/authorize"), html);
        var entryPoints = new LinkedHashMap<RequestMatcher, AuthenticationEntryPoint>();
        entryPoints.put(login, new LoginUrlAuthenticationEntryPoint("/login"));
        var entryPoint = new DelegatingAuthenticationEntryPoint(entryPoints);
        entryPoint.setDefaultEntryPoint(new BearerTokenAuthenticationEntryPoint());
        return entryPoint;
    }

    @Bean
    AuthorizationServerSettings authorizationServerSettings(AuthSettings settings, Environment environment) {
        if (environment.acceptsProfiles(Profiles.of("dev & prod"))) {
            throw new IllegalStateException("The dev and prod profiles are mutually exclusive");
        }
        URI issuer = URI.create(settings.issuer());
        boolean development = environment.acceptsProfiles(Profiles.of("dev & !prod"));
        if (issuer.getHost() == null || issuer.getUserInfo() != null || issuer.getQuery() != null
                || issuer.getFragment() != null || issuer.getPath() == null || !issuer.getPath().isEmpty()
                || !("https".equals(issuer.getScheme()) || development && "http".equals(issuer.getScheme())
                    && List.of("localhost", "127.0.0.1", "[::1]").contains(issuer.getHost()))) {
            throw new IllegalArgumentException("Configure an HTTPS issuer origin without a trailing slash");
        }
        if (settings.audience() == null || settings.audience().isBlank()) {
            throw new IllegalArgumentException("Configure an access token audience");
        }
        return AuthorizationServerSettings.builder().issuer(settings.issuer()).build();
    }

    @Bean
    JwtDecoder jwtDecoder(JWKSource<SecurityContext> keys, AuthSettings settings) {
        var decoder = (NimbusJwtDecoder) OAuth2AuthorizationServerConfiguration.jwtDecoder(keys);
        decoder.setJwtValidator(AccessTokens.validator(settings.issuer(), settings.audience()));
        return decoder;
    }

    @Bean
    OAuth2TokenCustomizer<JwtEncodingContext> tokenClaims(RSAKey key, AuthSettings settings, Accounts accounts) {
        return context -> {
            context.getJwsHeader().keyId(key.getKeyID());
            String subject = context.getPrincipal().getName();
            try {
                var account = accounts.forSession(subject, context.getPrincipal().getAuthorities().stream()
                        .map(org.springframework.security.core.GrantedAuthority::getAuthority)
                        .collect(Collectors.toSet()));
                if (OAuth2TokenType.ACCESS_TOKEN.equals(context.getTokenType())) {
                    var authorities = Accounts.authorities(account);
                    context.getClaims().audience(new ArrayList<>(List.of(settings.audience())))
                            .claim("token_use", "access")
                            .claim("scope", String.join(" ", context.getAuthorizedScopes()))
                            .claim("roles", new ArrayList<>(authorities.roles()))
                            .claim("permissions", new ArrayList<>(authorities.permissions()));
                } else if (org.springframework.security.oauth2.core.oidc.endpoint.OidcParameterNames.ID_TOKEN
                        .equals(context.getTokenType().getValue())) {
                    // Spring's session registry records the first OIDC authorization, which can
                    // occur later than password authentication. auth_time is optional in this profile.
                    context.getClaims().claims(claims -> claims.remove("auth_time"));
                    if (context.getAuthorizedScopes().contains(OidcScopes.PROFILE)) {
                        context.getClaims().claim("preferred_username", account.username());
                    }
                    if (context.getAuthorizedScopes().contains(OidcScopes.EMAIL)) {
                        context.getClaims().claim("email", account.email()).claim("email_verified", account.emailVerified());
                    }
                }
            } catch (Accounts.InactiveAccount ex) {
                throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_GRANT);
            }
        };
    }
}
