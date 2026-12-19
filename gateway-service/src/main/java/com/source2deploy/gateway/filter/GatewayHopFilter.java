package com.source2deploy.gateway.filter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Collectors;

import com.source2deploy.security.GatewayHop;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR;

@Component
class GatewayHopFilter implements GlobalFilter, Ordered {
    private final Map<String, String> keys;

    GatewayHopFilter(@Value("${security.gateway.key-directory}") String keyDirectory) throws IOException {
        if (keyDirectory.isBlank()) {
            throw new IllegalArgumentException("Configure GATEWAY_KEY_DIRECTORY for the Gateway");
        }
        try (var paths = Files.list(Path.of(keyDirectory))) {
            keys = paths.filter(Files::isDirectory).collect(Collectors.toUnmodifiableMap(
                    path -> path.getFileName().toString(),
                    path -> GatewayHop.readKey(path.resolve("key").toString())));
        }
        if (keys.isEmpty()) {
            throw new IllegalArgumentException("The Gateway key directory contains no service keys");
        }
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        Route route = exchange.getRequiredAttribute(GATEWAY_ROUTE_ATTR);
        String routeId = route.getId();
        String serviceKeyName = routeId.replaceFirst("-(ws|webhooks)$", "");
        String key = keys.get(serviceKeyName);
        if (key == null) {
            return Mono.error(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE));
        }

        if ("source-service-webhooks".equals(routeId)) {
            var request = exchange.getRequest().mutate().headers(headers -> {
                headers.remove(HttpHeaders.AUTHORIZATION);
                headers.remove(HttpHeaders.COOKIE);
                headers.remove(HttpHeaders.ORIGIN);
                headers.remove(GatewayHop.SUBJECT_HEADER);
                headers.set(GatewayHop.KEY_HEADER, key);
            }).build();
            return chain.filter(exchange.mutate().request(request).build());
        }

        return exchange.getPrincipal()
                .ofType(JwtAuthenticationToken.class)
                .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.UNAUTHORIZED)))
                .flatMap(token -> {
                    var request = exchange.getRequest().mutate().headers(headers -> {
                        headers.remove(HttpHeaders.AUTHORIZATION);
                        headers.remove(HttpHeaders.COOKIE);
                        headers.remove(HttpHeaders.ORIGIN);
                        headers.remove(GatewayHop.SUBJECT_HEADER);
                        headers.set(GatewayHop.KEY_HEADER, key);
                        headers.set(GatewayHop.SUBJECT_HEADER, token.getToken().getSubject());
                    }).build();
                    return chain.filter(exchange.mutate().request(request).build());
                });
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 1;
    }
}
