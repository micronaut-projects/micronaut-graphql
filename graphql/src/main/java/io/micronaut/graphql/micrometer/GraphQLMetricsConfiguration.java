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
package io.micronaut.graphql.micrometer;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.util.Toggleable;
import io.micronaut.graphql.GraphQLConfiguration;

/**
 * The configuration of the Micrometer meters of GraphQL operations, data fetchers and data
 * loaders.
 *
 * @since 6.0.0
 */
@ConfigurationProperties(GraphQLMetricsConfiguration.PREFIX)
public class GraphQLMetricsConfiguration implements Toggleable {

    /**
     * The prefix of the metrics configuration properties.
     */
    public static final String PREFIX = GraphQLConfiguration.PREFIX + ".metrics";

    /**
     * Whether meters are recorded by default.
     */
    public static final boolean DEFAULT_ENABLED = true;

    private boolean enabled = DEFAULT_ENABLED;

    /**
     * @return whether meters are recorded
     */
    public boolean isEnabled() {
        return enabled;
    }

    /**
     * Sets whether the meters of operations, data fetchers and data loaders are recorded, when
     * the application has a {@code MeterRegistry} bean. Default {@value #DEFAULT_ENABLED}.
     *
     * @param enabled whether meters are recorded
     */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }
}
