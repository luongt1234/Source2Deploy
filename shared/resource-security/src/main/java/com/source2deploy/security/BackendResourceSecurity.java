package com.source2deploy.security;

import java.net.URI;
import java.util.Collections;
import java.util.List;

import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration(proxyBeanMethods = false)
public class BackendResourceSecurity {
    public record Routes(List<String> prefixes) {}

    @Bean
    SecurityFilterChain backendFilterChain(HttpSecurity http, Routes routes,
                                           @Value("${security.gateway.key-file}") String keyFile) throws Exception {
        var gateway = GatewayHop.load(keyFile);
        return http.cors(Customizer.withDefaults())
                .csrf(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(requests -> {
                    requests.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll();
                    requests.requestMatchers(HttpMethod.GET, "/actuator/health").permitAll();
                    for (var rule : ApiPermissions.RULES) {
                        if (routes.prefixes().stream().anyMatch(rule.path()::startsWith)) {
                            requests.requestMatchers(HttpMethod.valueOf(rule.method()), rule.path())
                                    .access((authentication, context) -> new AuthorizationDecision(gateway.permits(
                                            Collections.list(context.getRequest().getHeaders(GatewayHop.KEY_HEADER)))));
                        }
                    }
                    requests.anyRequest().denyAll();
                })
                .build();
    }

    @Bean
    UrlBasedCorsConfigurationSource corsConfigurationSource(@Value("${security.gateway.origin}") String origin) {
        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", gatewayCors(origin));
        return source;
    }

    public static CorsConfiguration gatewayCors(String origin) {
        URI uri = URI.create(origin);
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !"".equals(uri.getPath()) || !List.of("http", "https").contains(uri.getScheme())) {
            throw new IllegalArgumentException("Configure one explicit HTTP(S) Gateway origin");
        }
        var cors = new CorsConfiguration();
        cors.setAllowedOrigins(List.of(origin));
        cors.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        cors.setAllowedHeaders(List.of("Content-Type", "X-Correlation-ID"));
        cors.setAllowCredentials(false);
        return cors;
    }
}
