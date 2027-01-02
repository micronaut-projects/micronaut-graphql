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
package io.micronaut.graphql.tracing;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.util.Toggleable;
import io.micronaut.graphql.GraphQLConfiguration;

/**
 * The configuration of the OpenTelemetry spans of GraphQL operations and data fetchers.
 *
 * @since 6.0.0
 */
@ConfigurationProperties(GraphQLTracingConfiguration.PREFIX)
public class GraphQLTracingConfiguration implements Toggleable {

    /**
     * The prefix of the tracing configuration properties.
     */
    public static final String PREFIX = GraphQLConfiguration.PREFIX + ".tracing";

    /**
     * The property that turns tracing off.
     */
    public static final String ENABLED_CONFIG = PREFIX + ".enabled";

    /**
     * Whether spans are recorded by default.
     */
    public static final boolean DEFAULT_ENABLED = true;

    /**
     * Whether data fetchers get spans by default.
     */
    public static final boolean DEFAULT_DATA_FETCHERS = true;

    private boolean enabled = DEFAULT_ENABLED;
    private boolean dataFetchers = DEFAULT_DATA_FETCHERS;

    /**
     * @return whether spans are recorded
     */
    public boolean isEnabled() {
        return enabled;
    }

    /**
     * Sets whether spans of operations and data fetchers are recorded, when the application has
     * an {@code OpenTelemetry} bean. Default {@value #DEFAULT_ENABLED}.
     *
     * @param enabled whether spans are recorded
     */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /**
     * @return whether data fetchers and the batches of data loaders get spans
     */
    public boolean isDataFetchers() {
        return dataFetchers;
    }

    /**
     * Sets whether each data fetcher that is not a trivial property fetcher, and each batch of a
     * data loader, gets a span, as a child of the span of its operation. Default true.
     *
     * @param dataFetchers whether data fetchers and the batches of data loaders get spans
     */
    public void setDataFetchers(boolean dataFetchers) {
        this.dataFetchers = dataFetchers;
    }
}
