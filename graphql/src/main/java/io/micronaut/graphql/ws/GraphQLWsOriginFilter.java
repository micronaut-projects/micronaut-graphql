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

import io.micronaut.context.annotation.Context;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.exceptions.ConfigurationException;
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
import java.util.regex.Pattern;

/**
 * Refuses a WebSocket upgrade request of the graphql-ws endpoint from an origin that
 * {@link GraphQLWsConfiguration#getAllowedOrigins()} does not allow, so that a page of another
 * site cannot open a connection with the cookies of the user.
 *
 * @since 6.0.0
 */
@Internal
@Context // so that a path it cannot check fails the start of the application
// the route of the endpoint has a leading slash even if the configured path has none, and is under
// the context path even if the configured path starts with it: "//path" matches "/path" in both cases
@ServerFilter("/${" + GraphQLConfiguration.PREFIX + "." + GraphQLWsConfiguration.PATH_CONFIG + ":" + GraphQLWsConfiguration.DEFAULT_PATH + "}")
@Requires(property = GraphQLWsConfiguration.ENABLED_CONFIG, value = StringUtils.TRUE, defaultValue = StringUtils.FALSE)
final class GraphQLWsOriginFilter implements Ordered {

    private static final Logger LOG = LoggerFactory.getLogger(GraphQLWsOriginFilter.class);

    private static final int HTTP_PORT = 80;

    private static final int HTTPS_PORT = 443;

    private static final String X_FORWARDED_PROTO = "X-Forwarded-Proto";

    private static final Pattern LOOPBACK_IPV4 = Pattern.compile("127(\\.((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d))){3}");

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
        if (!any && configuration.getPath().indexOf('{') >= 0) {
            throw new ConfigurationException(GraphQLConfiguration.PREFIX + "." + GraphQLWsConfiguration.PATH_CONFIG
                    + " is a URI template, " + configuration.getPath() + ", for which the origin of a connection cannot be checked."
                    + " Use a path without variables, or allow every origin with graphql.graphql-ws.allowed-origins: '*'");
        }
    }

    /**
     * Refuses a WebSocket upgrade request from an origin that is not allowed. Any other request,
     * such as one of the HTTP endpoint when it shares the path, is passed on.
     *
     * @param request the request
     * @return {@code 403 Forbidden} if the request is refused, otherwise {@code null}
     */
    @RequestFilter
    @SuppressWarnings("java:S1452") // a filter's response has any body
    @Nullable HttpResponse<?> checkOrigin(HttpRequest<?> request) {
        if (anyOrigin || !isWebSocketUpgrade(request.getHeaders().get(HttpHeaders.UPGRADE))) {
            return null;
        }
        String origin = request.getHeaders().get(HttpHeaders.ORIGIN);
        if (origin == null || allowedOrigins.contains(normalize(origin))
                || sameOrigin(origin, request.getHeaders().get(HttpHeaders.HOST), isSecure(request))) {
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
     * Whether the request reached the application over TLS: the connection is secure, or a proxy
     * that ends TLS says so in a {@code Forwarded} or {@code X-Forwarded-Proto} header, which a
     * page cannot set on a WebSocket upgrade request.
     *
     * @param request the request
     * @return whether the request is known to have been sent over TLS
     */
    static boolean isSecure(HttpRequest<?> request) {
        if (request.isSecure()) {
            return true;
        }
        String forwardedProto = request.getHeaders().get(X_FORWARDED_PROTO);
        if (forwardedProto != null) {
            return isSecureScheme(firstValue(forwardedProto));
        }
        String forwarded = request.getHeaders().get(HttpHeaders.FORWARDED);
        if (forwarded != null) {
            for (String pair : firstValue(forwarded).split(";")) {
                int equals = pair.indexOf('=');
                if (equals > 0 && pair.substring(0, equals).trim().equalsIgnoreCase("proto")) {
                    String proto = pair.substring(equals + 1).trim().replace("\"", "");
                    return isSecureScheme(proto);
                }
            }
        }
        return false;
    }

    private static boolean isSecureScheme(String scheme) {
        return "https".equalsIgnoreCase(scheme) || "wss".equalsIgnoreCase(scheme);
    }

    private static String firstValue(String header) {
        int comma = header.indexOf(',');
        return (comma < 0 ? header : header.substring(0, comma)).trim();
    }

    /**
     * Whether an origin is that of the server: its host and port are those of the {@code Host}
     * header, and its scheme is secure, unless its host is a loopback one, such as
     * {@code localhost}, and the request is not known to have been sent over TLS. A {@code Host}
     * header without a port names the default port of the origin's scheme, as a request through a
     * proxy that ends TLS does.
     *
     * @param origin the {@code Origin} header
     * @param host   the {@code Host} header
     * @param secure whether the request is known to have been sent over TLS
     * @return whether the origin is that of the server
     */
    static boolean sameOrigin(String origin, @Nullable String host, boolean secure) {
        if (host == null || host.isBlank()) {
            return false;
        }
        try {
            URI originUri = new URI(origin.trim());
            String scheme = originUri.getScheme();
            if (scheme == null || !isOrigin(originUri)) {
                return false;
            }
            int defaultPort = switch (scheme.toLowerCase(Locale.ROOT)) {
                case "http", "ws" -> HTTP_PORT;
                case "https", "wss" -> HTTPS_PORT;
                default -> -1;
            };
            // a proxy that ends TLS need not say so, so the scheme of the server is not known for
            // sure: a page that was not sent over TLS is taken for one of the server only in
            // development, on this machine. Any other such origin has to be allowed by name
            if (defaultPort < 0 || defaultPort != HTTPS_PORT && (secure || !isLoopback(originUri.getHost()))) {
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

    /**
     * @return whether a URI has a host, and nothing that an origin does not have
     */
    private static boolean isOrigin(URI uri) {
        return uri.getHost() != null && uri.getRawUserInfo() == null
                && (uri.getRawPath() == null || uri.getRawPath().isEmpty())
                && uri.getRawQuery() == null && uri.getRawFragment() == null;
    }

    private static boolean isLoopback(String host) {
        String name = host.toLowerCase(Locale.ROOT);
        return name.equals("localhost") || name.endsWith(".localhost") || name.equals("[::1]")
                || LOOPBACK_IPV4.matcher(name).matches();
    }

    private static boolean isWebSocketUpgrade(@Nullable String upgrade) {
        if (upgrade == null) {
            return false;
        }
        for (String token : upgrade.split(",")) {
            if ("websocket".equalsIgnoreCase(token.trim())) {
                return true;
            }
        }
        return false;
    }

    private static String normalize(String origin) {
        String trimmed = origin.trim();
        if (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("https://") && lower.endsWith(":443") || lower.startsWith("wss://") && lower.endsWith(":443")) {
            return lower.substring(0, lower.length() - 4);
        }
        if (lower.startsWith("http://") && lower.endsWith(":80") || lower.startsWith("ws://") && lower.endsWith(":80")) {
            return lower.substring(0, lower.length() - 3);
        }
        return lower;
    }
}
