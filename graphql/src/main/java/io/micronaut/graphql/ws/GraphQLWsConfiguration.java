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
     * The default maximum number of operations a connection may run at once.
     *
     * @since 6.0.0
     */
    public static final int DEFAULT_MAX_OPERATIONS = 100;

    protected boolean enabled = DEFAULT_ENABLED;

    protected String path = DEFAULT_PATH;

    protected Duration connectionInitWaitTimeout = DEFAULT_CONNECTION_TIMEOUT;

    private @Nullable Duration keepAlive;

    private int maxOperations = DEFAULT_MAX_OPERATIONS;

    private @Nullable Duration idleTimeout;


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
     * Sets whether GraphQL websocket is enabled.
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
     * Sets the GraphQL websocket path.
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
     * Sets the connection initialisation wait timeout.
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
     * Returns the interval at which the server pings an acknowledged connection, or {@code null}
     * to send no pings.
     *
     * @return the keep-alive interval
     * @since 6.0.0
     */
    public @Nullable Duration getKeepAlive() {
        return keepAlive;
    }

    /**
     * Sets the interval at which the server pings an acknowledged connection, so that proxies
     * keep it open. Default none.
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
}
