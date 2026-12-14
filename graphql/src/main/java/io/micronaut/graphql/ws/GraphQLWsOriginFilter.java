/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.graphql.ws;

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.order.Ordered;
import io.micronaut.core.util.StringUtils;
import io.micronaut.graphql.GraphQLConfiguration;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.RequestFilter;
import io.micronaut.http.annotation.ServerFilter;
import io.micronaut.http.filter.ServerFilterPhase;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Refuses a WebSocket upgrade request of the graphql-ws endpoint from an origin that
 * {@link GraphQLWsConfiguration#getAllowedOrigins()} does not allow, so that a page of another
 * site cannot open a connection with the cookies of the user.
 *
 * @since 6.0.0
 */
@Internal
@ServerFilter("${" + GraphQLConfiguration.PREFIX + "." + GraphQLWsConfiguration.PATH_CONFIG + ":" + GraphQLWsConfiguration.DEFAULT_PATH + "}")
@Requires(property = GraphQLWsConfiguration.ENABLED_CONFIG, value = StringUtils.TRUE, defaultValue = StringUtils.FALSE)
final class GraphQLWsOriginFilter implements Ordered {

    private static final Logger LOG = LoggerFactory.getLogger(GraphQLWsOriginFilter.class);

    private static final int HTTP_PORT = 80;

    private static final int HTTPS_PORT = 443;

    private final boolean anyOrigin;

    private final Set<String> allowedOrigins;

    /**
     * @param configuration the configuration of the graphql-ws support
     */
    GraphQLWsOriginFilter(GraphQLWsConfiguration configuration) {
        Set<String> origins = new HashSet<>();
        boolean any = false;
        for (String origin : configuration.getAllowedOrigins()) {
            String normalized = normalize(origin);
            if (GraphQLWsConfiguration.ANY_ORIGIN.equals(normalized)) {
                any = true;
            }
            origins.add(normalized);
        }
        this.anyOrigin = any;
        this.allowedOrigins = Set.copyOf(origins);
    }

    /**
     * Refuses a WebSocket upgrade request from an origin that is not allowed. Any other request,
     * such as one of the HTTP endpoint when it shares the path, is passed on.
     *
     * @param request the request
     * @return {@code 403 Forbidden} if the request is refused, otherwise {@code null}
     */
    @RequestFilter
    @Nullable HttpResponse<?> checkOrigin(HttpRequest<?> request) {
        if (anyOrigin || !"websocket".equalsIgnoreCase(request.getHeaders().get(HttpHeaders.UPGRADE))) {
            return null;
        }
        String origin = request.getHeaders().get(HttpHeaders.ORIGIN);
        if (origin == null || allowedOrigins.contains(normalize(origin))
                || sameOrigin(origin, request.getHeaders().get(HttpHeaders.HOST))) {
            return null;
        }
        if (LOG.isDebugEnabled()) {
            LOG.debug("Refused a graphql-ws connection from origin {}", origin);
        }
        return HttpResponse.status(HttpStatus.FORBIDDEN);
    }

    @Override
    public int getOrder() {
        // before authentication, which a refused request does not need
        return ServerFilterPhase.SECURITY.before();
    }

    /**
     * Whether an origin is that of the server: its host and port are those of the {@code Host}
     * header. A {@code Host} header without a port names the default port of the origin's
     * scheme, as a request through a proxy that ends TLS does.
     *
     * @param origin the {@code Origin} header
     * @param host   the {@code Host} header
     * @return whether the origin is that of the server
     */
    static boolean sameOrigin(String origin, @Nullable String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        try {
            URI originUri = new URI(origin.trim());
            String scheme = originUri.getScheme();
            if (scheme == null || originUri.getHost() == null) {
                return false;
            }
            int defaultPort = switch (scheme.toLowerCase(Locale.ROOT)) {
                case "http", "ws" -> HTTP_PORT;
                case "https", "wss" -> HTTPS_PORT;
                default -> -1;
            };
            if (defaultPort < 0) {
                return false;
            }
            URI hostUri = new URI(scheme, host.trim(), null, null, null);
            if (hostUri.getHost() == null || hostUri.getRawUserInfo() != null) {
                return false;
            }
            int originPort = originUri.getPort() < 0 ? defaultPort : originUri.getPort();
            int hostPort = hostUri.getPort() < 0 ? defaultPort : hostUri.getPort();
            return originPort == hostPort && originUri.getHost().equalsIgnoreCase(hostUri.getHost());
        } catch (URISyntaxException | IllegalArgumentException e) {
            return false;
        }
    }

    private static String normalize(String origin) {
        String trimmed = origin.trim();
        if (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed.toLowerCase(Locale.ROOT);
    }
}
