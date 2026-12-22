/*
 * Copyright 2017-2023 original authors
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

import io.micronaut.graphql.GraphQLConfiguration;
import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.util.Toggleable;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.List;

/**
 * Configuration of the graphql-ws protocol support.
 *
 * @author Jeremy Grelle
 * @since 4.0
 */
@ConfigurationProperties(GraphQLConfiguration.PREFIX + "." + GraphQLWsConfiguration.PREFIX)
public class GraphQLWsConfiguration implements Toggleable {

    /**
     * The prefix to use for all GraphQL websocket configuration properties.
     */
    public static final String PREFIX = "graphql-ws";

    /**
     * The configuration name whether the GraphQL websocket is enabled.
     */
    public static final String ENABLED_CONFIG = GraphQLConfiguration.PREFIX + "." + PREFIX + ".enabled";

    /**
     * The default enabled value.
     */
    public static final boolean DEFAULT_ENABLED = false;

    /**
     * The configuration name of the GraphQL websocket path.
     */
    public static final String PATH_CONFIG = PREFIX + ".path";

    /**
     * The default GraphQL websocket path.
     */
    public static final String DEFAULT_PATH = "/graphql-ws";

    /**
     * The default connection initialisation wait timeout.
     */
    public static final Duration DEFAULT_CONNECTION_TIMEOUT = Duration.ofSeconds(15L);

    /**
     * The default interval at which the server pings an acknowledged connection.
     *
     * @since 6.0.0
     */
    public static final Duration DEFAULT_KEEP_ALIVE = Duration.ofSeconds(30L);

    /**
     * The default maximum number of operations a connection may run at once.
     *
     * @since 6.0.0
     */
    public static final int DEFAULT_MAX_OPERATIONS = 100;

    /**
     * The entry of {@link #getAllowedOrigins()} that allows every origin.
     *
     * @since 6.0.0
     */
    public static final String ANY_ORIGIN = "*";

    /**
     * Whether mutations may be executed over graphql-ws by default.
     *
     * @since 6.0.0
     */
    public static final boolean DEFAULT_MUTATIONS_ENABLED = true;

    protected boolean enabled = DEFAULT_ENABLED;

    protected String path = DEFAULT_PATH;

    protected Duration connectionInitWaitTimeout = DEFAULT_CONNECTION_TIMEOUT;

    private @Nullable Duration keepAlive = DEFAULT_KEEP_ALIVE;

    private int maxOperations = DEFAULT_MAX_OPERATIONS;

    private @Nullable Duration idleTimeout;

    private List<String> allowedOrigins = List.of();

    private boolean mutationsEnabled = DEFAULT_MUTATIONS_ENABLED;

    /**
     * Returns whether GraphQL websocket is enabled.
     *
     * @return whether GraphQL websocket is enabled
     */
    @Override
    public boolean isEnabled() {
        return enabled;
    }

    /**
     * Sets whether GraphQL websocket is enabled. Default false.
     *
     * @param enabled whether GraphQL websocket is enabled
     */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /**
     * Returns the GraphQL websocket path.
     *
     * @return the GraphQL websocket path
     */
    public String getPath() {
        return path;
    }

    /**
     * Sets the GraphQL websocket path. Default /graphql-ws.
     *
     * @param path the GraphQL websocket path
     */
    public void setPath(String path) {
        this.path = path;
    }

    /**
     * Returns the connection initialisation wait timeout.
     *
     * @return the connection initialisation wait timeout
     */
    public Duration getConnectionInitWaitTimeout() {
        return connectionInitWaitTimeout;
    }

    /**
     * Sets the connection initialisation wait timeout: how long a connection may take, once it is
     * open, until it is acknowledged. It must be positive. Default 15s.
     *
     * @param connectionInitWaitTimeout the connection initialisation wait timeout
     */
    public void setConnectionInitWaitTimeout(Duration connectionInitWaitTimeout) {
        if (connectionInitWaitTimeout == null || connectionInitWaitTimeout.isZero() || connectionInitWaitTimeout.isNegative()) {
            throw new IllegalArgumentException("graphql.graphql-ws.connection-init-wait-timeout must be positive");
        }
        this.connectionInitWaitTimeout = connectionInitWaitTimeout;
    }

    /**
     * Returns the interval at which the server pings an acknowledged connection, or {@code null},
     * or zero, to send no pings.
     *
     * @return the keep-alive interval
     * @since 6.0.0
     */
    public @Nullable Duration getKeepAlive() {
        return keepAlive;
    }

    /**
     * Sets the interval at which the server pings an acknowledged connection, so that proxies,
     * and the idle timeouts of the server itself, keep it open. Zero sends no pings. Default 30s.
     *
     * @param keepAlive the keep-alive interval
     * @since 6.0.0
     */
    public void setKeepAlive(@Nullable Duration keepAlive) {
        this.keepAlive = keepAlive;
    }

    /**
     * Returns the maximum number of operations a connection may run at once.
     *
     * @return the maximum number of operations, or zero for no limit
     * @since 6.0.0
     */
    public int getMaxOperations() {
        return maxOperations;
    }

    /**
     * Sets the maximum number of operations a connection may run at once. A {@code subscribe}
     * message beyond it is answered with an {@code error} message. Zero or less sets no limit.
     * Default {@value #DEFAULT_MAX_OPERATIONS}.
     *
     * @param maxOperations the maximum number of operations
     * @since 6.0.0
     */
    public void setMaxOperations(int maxOperations) {
        this.maxOperations = maxOperations;
    }

    /**
     * Returns how long an acknowledged connection may run no operation before it is closed, or
     * {@code null} to keep it open.
     *
     * @return the idle timeout
     * @since 6.0.0
     */
    public @Nullable Duration getIdleTimeout() {
        return idleTimeout;
    }

    /**
     * Sets how long an acknowledged connection may run no operation before it is closed. Pings do
     * not count as activity. Default none.
     *
     * @param idleTimeout the idle timeout
     * @since 6.0.0
     */
    public void setIdleTimeout(@Nullable Duration idleTimeout) {
        this.idleTimeout = idleTimeout;
    }

    /**
     * Returns the origins, besides that of the server, from which a browser may open a graphql-ws
     * connection.
     *
     * @return the allowed origins
     * @since 6.0.0
     */
    public List<String> getAllowedOrigins() {
        return allowedOrigins;
    }

    /**
     * Sets the origins, such as https://app.example.com, besides that of the server, from which a
     * browser may open a graphql-ws connection. A WebSocket upgrade request whose Origin header
     * names another origin is refused with 403 Forbidden, so that a page of another site cannot
     * open a connection with the cookies of the user (cross-site WebSocket hijacking). The origin
     * of the server is the one whose host and port are those of the Host header of the request,
     * and whose scheme is https. A loopback host, such as localhost, may use http, unless the
     * request is known to have been sent over TLS. A request without an Origin header, which is
     * not sent by a browser, is not refused. {@value #ANY_ORIGIN} allows every origin. Default none.
     *
     * @param allowedOrigins the allowed origins
     * @since 6.0.0
     */
    public void setAllowedOrigins(@Nullable List<String> allowedOrigins) {
        this.allowedOrigins = allowedOrigins == null ? List.of() : List.copyOf(allowedOrigins);
    }

    /**
     * Returns whether mutations may be executed over graphql-ws.
     *
     * @return whether mutations may be executed
     * @since 6.0.0
     */
    public boolean isMutationsEnabled() {
        return mutationsEnabled;
    }

    /**
     * Sets whether mutations may be executed over graphql-ws. A mutation sent when they may not is
     * answered with an {@code error} message, and is not executed. Disable them when clients
     * send mutations over HTTP and use graphql-ws for subscriptions only, so that a connection
     * that is hijacked cannot change anything. Default {@value #DEFAULT_MUTATIONS_ENABLED}.
     *
     * @param mutationsEnabled whether mutations may be executed
     * @since 6.0.0
     */
    public void setMutationsEnabled(boolean mutationsEnabled) {
        this.mutationsEnabled = mutationsEnabled;
    }
}
